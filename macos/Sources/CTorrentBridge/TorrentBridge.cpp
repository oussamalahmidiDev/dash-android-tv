#include "CTorrentBridge.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstring>
#include <fcntl.h>
#include <filesystem>
#include <fstream>
#include <map>
#include <memory>
#include <mutex>
#include <sstream>
#include <string>
#include <thread>
#include <unistd.h>
#include <vector>

#include <libtorrent/add_torrent_params.hpp>
#include <libtorrent/bencode.hpp>
#include <libtorrent/create_torrent.hpp>
#include <libtorrent/download_priority.hpp>
#include <libtorrent/magnet_uri.hpp>
#include <libtorrent/session.hpp>
#include <libtorrent/session_params.hpp>
#include <libtorrent/settings_pack.hpp>
#include <libtorrent/torrent_flags.hpp>
#include <libtorrent/torrent_handle.hpp>
#include <libtorrent/torrent_info.hpp>
#include <libtorrent/torrent_status.hpp>

namespace fs = std::filesystem;

namespace {

void copy_cstr(const std::string& src, char* dst, size_t dst_len) {
    if (!dst || dst_len == 0) return;
    size_t n = std::min(src.size(), dst_len - 1);
    std::memcpy(dst, src.data(), n);
    dst[n] = '\0';
}

bool is_supported_video_ext(const std::string& filename) {
    auto dot = filename.find_last_of('.');
    if (dot == std::string::npos) return false;
    std::string ext = filename.substr(dot + 1);
    std::transform(ext.begin(), ext.end(), ext.begin(), [](unsigned char c) {
        return static_cast<char>(std::tolower(c));
    });
    static const char* kExts[] = {
        "mp4", "m4v", "mkv", "webm", "mov", "avi", "ts", "m2ts", "mts", "mpg", "mpeg", "flv", "wmv"
    };
    for (const char* e : kExts) {
        if (ext == e) return true;
    }
    return false;
}

std::string info_hash_hex(const lt::info_hash_t& hashes) {
    std::ostringstream oss;
    if (hashes.has_v1()) {
        oss << hashes.v1;
    } else if (hashes.has_v2()) {
        oss << hashes.v2;
    }
    return oss.str();
}

// Persistent 400 MiB LRU piece cache (mirrors Android DASH TorrentCache.kt)
constexpr int64_t kPieceCacheMaxBytes = 400LL * 1024 * 1024;
std::mutex g_piece_cache_mu;

std::string piece_cache_file_path(const std::string& cache_dir, const std::string& key) {
    return (fs::path(cache_dir) / key).string();
}

bool piece_cache_has(const std::string& cache_dir, const std::string& key, int64_t expected_len) {
    if (cache_dir.empty() || key.empty() || expected_len <= 0) return false;
    std::lock_guard<std::mutex> lock(g_piece_cache_mu);
    std::error_code ec;
    fs::path p = fs::path(cache_dir) / key;
    if (!fs::is_regular_file(p, ec)) return false;
    auto sz = static_cast<int64_t>(fs::file_size(p, ec));
    return !ec && sz == expected_len;
}

bool piece_cache_read(
    const std::string& cache_dir,
    const std::string& key,
    int64_t expected_len,
    int64_t offset_in_piece,
    uint8_t* buffer,
    size_t length,
    int64_t* out_read
) {
    if (cache_dir.empty() || key.empty() || expected_len <= 0) return false;
    fs::path p = fs::path(cache_dir) / key;
    {
        std::lock_guard<std::mutex> lock(g_piece_cache_mu);
        std::error_code ec;
        if (!fs::is_regular_file(p, ec)) return false;
        auto sz = static_cast<int64_t>(fs::file_size(p, ec));
        if (ec || sz != expected_len) return false;
        // Touch mtime for LRU ordering
        fs::last_write_time(p, fs::file_time_type::clock::now(), ec);
    }
    int fd = ::open(p.c_str(), O_RDONLY);
    if (fd < 0) return false;
    ssize_t n = ::pread(fd, buffer, length, offset_in_piece);
    ::close(fd);
    if (n <= 0) return false;
    if (out_read) *out_read = static_cast<int64_t>(n);
    return true;
}

void piece_cache_put_from_file(
    const std::string& cache_dir,
    const std::string& key,
    const std::string& source_file,
    int64_t source_offset,
    int64_t piece_bytes
) {
    if (cache_dir.empty() || key.empty() || piece_bytes <= 0 || piece_bytes > kPieceCacheMaxBytes) return;
    if (piece_cache_has(cache_dir, key, piece_bytes)) return;

    int src_fd = ::open(source_file.c_str(), O_RDONLY);
    if (src_fd < 0) return;
    std::vector<uint8_t> data(static_cast<size_t>(piece_bytes));
    int64_t total_read = 0;
    while (total_read < piece_bytes) {
        ssize_t n = ::pread(src_fd, data.data() + total_read, static_cast<size_t>(piece_bytes - total_read), source_offset + total_read);
        if (n <= 0) {
            ::close(src_fd);
            return;
        }
        total_read += n;
    }
    ::close(src_fd);

    std::lock_guard<std::mutex> lock(g_piece_cache_mu);
    std::error_code ec;
    fs::create_directories(cache_dir, ec);
    fs::path dest = fs::path(cache_dir) / key;
    if (fs::is_regular_file(dest, ec) && static_cast<int64_t>(fs::file_size(dest, ec)) == piece_bytes) {
        return;
    }

    // Evict oldest files if adding this piece exceeds 400 MiB
    struct Entry { fs::path path; int64_t size; fs::file_time_type mtime; };
    std::vector<Entry> entries;
    int64_t used = 0;
    for (const auto& dir_entry : fs::directory_iterator(cache_dir, ec)) {
        if (!dir_entry.is_regular_file(ec)) continue;
        std::string fname = dir_entry.path().filename().string();
        if (fname.size() > 4 && fname.substr(fname.size() - 4) == ".tmp") continue;
        int64_t sz = static_cast<int64_t>(dir_entry.file_size(ec));
        if (ec) continue;
        auto mt = dir_entry.last_write_time(ec);
        entries.push_back({dir_entry.path(), sz, mt});
        used += sz;
    }
    if (used + piece_bytes > kPieceCacheMaxBytes) {
        std::sort(entries.begin(), entries.end(), [](const Entry& a, const Entry& b) {
            return a.mtime < b.mtime;
        });
        for (const auto& e : entries) {
            if (used + piece_bytes <= kPieceCacheMaxBytes) break;
            if (fs::remove(e.path, ec)) {
                used -= e.size;
            }
        }
    }

    fs::path tmp = fs::path(cache_dir) / (key + ".tmp");
    {
        std::ofstream ofs(tmp, std::ios::binary | std::ios::trunc);
        if (!ofs) return;
        ofs.write(reinterpret_cast<const char*>(data.data()), static_cast<std::streamsize>(data.size()));
        ofs.flush();
        if (!ofs.good()) {
            fs::remove(tmp, ec);
            return;
        }
    }
    fs::rename(tmp, dest, ec);
    if (ec) {
        fs::remove(tmp, ec);
    }
}

struct SharedDownloadGroup {
    std::string save_dir;
    std::map<int32_t, int32_t> file_refs;
    int32_t total_refs = 0;
};

// Persistent shared libtorrent sessions: separate streaming and background download sessions
// so downloading a torrent NEVER collides with or invalidates an active stream of the same info_hash!
std::mutex g_session_mu;
std::unique_ptr<lt::session> g_shared_session;
std::mutex g_download_session_mu;
std::unique_ptr<lt::session> g_download_session;
std::map<std::string, SharedDownloadGroup> g_download_groups;

lt::settings_pack make_fast_settings_pack() {
    lt::settings_pack pack;
    pack.set_bool(lt::settings_pack::enable_dht, true);
    pack.set_bool(lt::settings_pack::enable_lsd, true);
    pack.set_bool(lt::settings_pack::enable_upnp, true);
    pack.set_bool(lt::settings_pack::enable_natpmp, true);
    pack.set_bool(lt::settings_pack::enable_incoming_utp, true);
    pack.set_bool(lt::settings_pack::enable_outgoing_utp, true);
    pack.set_bool(lt::settings_pack::enable_incoming_tcp, true);
    pack.set_bool(lt::settings_pack::enable_outgoing_tcp, true);
    pack.set_bool(lt::settings_pack::announce_to_all_trackers, true);
    pack.set_bool(lt::settings_pack::announce_to_all_tiers, true);
    pack.set_bool(lt::settings_pack::allow_multiple_connections_per_ip, true);
    pack.set_bool(lt::settings_pack::close_redundant_connections, false);
    pack.set_bool(lt::settings_pack::strict_end_game_mode, false);
    pack.set_bool(lt::settings_pack::smooth_connects, false);
    pack.set_int(lt::settings_pack::mixed_mode_algorithm, lt::settings_pack::prefer_tcp);
    pack.set_int(lt::settings_pack::max_metadata_size, 4 * 1024 * 1024);
    pack.set_int(lt::settings_pack::upload_rate_limit, 256 * 1024);
    pack.set_int(lt::settings_pack::connections_limit, 300);
    pack.set_int(lt::settings_pack::connection_speed, 80);
    pack.set_int(lt::settings_pack::peer_connect_timeout, 5);
    pack.set_int(lt::settings_pack::request_timeout, 10);
    pack.set_int(lt::settings_pack::max_out_request_queue, 2000);
    pack.set_int(lt::settings_pack::request_queue_time, 2);
    pack.set_int(lt::settings_pack::active_downloads, -1);
    pack.set_int(lt::settings_pack::active_limit, -1);
    pack.set_int(lt::settings_pack::unchoke_slots_limit, 12);
    pack.set_str(lt::settings_pack::listen_interfaces, "0.0.0.0:0,[::]:0");
    pack.set_str(
        lt::settings_pack::dht_bootstrap_nodes,
        "router.bittorrent.com:6881,router.utorrent.com:6881,dht.transmissionbt.com:6881,dht.aelitis.com:6881"
    );
    return pack;
}

lt::settings_pack make_high_speed_download_pack() {
    lt::settings_pack pack = make_fast_settings_pack();
    unsigned int hw = std::thread::hardware_concurrency();
    int aio = static_cast<int>(std::clamp<unsigned int>(hw > 0 ? hw : 8, 8, 16));
    // Multi-threaded disk I/O + piece hashing + high-throughput peer pipelining (qBittorrent/libtorrent high-perf tuning)
    pack.set_int(lt::settings_pack::aio_threads, aio);
    pack.set_int(lt::settings_pack::hashing_threads, std::min(4, aio));
    pack.set_bool(lt::settings_pack::allow_multiple_connections_per_ip, true);
    pack.set_bool(lt::settings_pack::strict_end_game_mode, true);
    pack.set_int(lt::settings_pack::connections_limit, 800);
    pack.set_int(lt::settings_pack::connection_speed, 200);
    pack.set_int(lt::settings_pack::max_out_request_queue, 5000);
    pack.set_int(lt::settings_pack::max_allowed_in_request_queue, 2000);
    pack.set_int(lt::settings_pack::whole_pieces_threshold, 20);
    pack.set_int(lt::settings_pack::send_buffer_watermark, 4 * 1024 * 1024);
    pack.set_int(lt::settings_pack::send_buffer_watermark_factor, 150);
    pack.set_int(lt::settings_pack::upload_rate_limit, 0); // Unlimited reciprocation for faster peer unchoking
    pack.set_int(lt::settings_pack::active_downloads, 16);
    pack.set_int(lt::settings_pack::active_limit, 32);
    pack.set_int(lt::settings_pack::unchoke_slots_limit, 30);
    return pack;
}

lt::session* get_shared_session() {
    std::lock_guard<std::mutex> lock(g_session_mu);
    if (!g_shared_session) {
        g_shared_session = std::make_unique<lt::session>(lt::session_params(make_fast_settings_pack()));
    }
    return g_shared_session.get();
}

lt::session* get_download_session() {
    std::lock_guard<std::mutex> lock(g_download_session_mu);
    if (!g_download_session) {
        g_download_session = std::make_unique<lt::session>(lt::session_params(make_high_speed_download_pack()));
    }
    return g_download_session.get();
}

} // namespace

struct DashTorrentHandle {
    std::atomic<int32_t> refcount{1};
    lt::session* session = nullptr;
    lt::torrent_handle handle;
    std::string save_dir;
    std::string meta_cache_path;
    std::string piece_cache_dir;
    std::string info_hash_str;
    std::string active_video_cache_prefix;
    int32_t preferred_file_index = -1;

    std::atomic<bool> canceled{false};
    std::mutex mu;

    bool metadata_ready = false;
    int32_t selected_file_index = -1;
    std::string active_file_path;
    std::string active_video_name;
    int64_t active_file_offset = 0;
    int64_t active_file_size = 0;
    int32_t piece_length = 0;
    int32_t num_pieces = 0;
    int32_t first_piece = 0;
    int32_t last_piece = 0;
    int32_t urgent_window = 6;
    int32_t prefetch_window = 20;
    int32_t priority_piece = -1;
    int32_t window_end = -1;

    void piece_file_bounds(int32_t piece, int64_t& out_file_start, int64_t& out_len) const {
        int64_t piece_start_in_file = std::max<int64_t>(0, static_cast<int64_t>(piece) * piece_length - active_file_offset);
        int64_t piece_end_in_file = std::min<int64_t>(active_file_size, static_cast<int64_t>(piece + 1) * piece_length - active_file_offset);
        out_file_start = piece_start_in_file;
        out_len = std::max<int64_t>(0, piece_end_in_file - piece_start_in_file);
    }

    std::string piece_cache_key(int32_t piece) const {
        if (active_video_cache_prefix.empty()) return "";
        return active_video_cache_prefix + "." + std::to_string(piece);
    }

    bool is_piece_cached_locked(int32_t piece) const {
        int64_t fstart = 0, flen = 0;
        piece_file_bounds(piece, fstart, flen);
        return piece_cache_has(piece_cache_dir, piece_cache_key(piece), flen);
    }

    void flush_window_to_cache_locked() {
        if (!metadata_ready || piece_cache_dir.empty() || active_file_path.empty() || priority_piece < 0) return;
        int32_t end = std::min(window_end, last_piece);
        for (int32_t p = priority_piece; p <= end; ++p) {
            if (!handle.is_valid() || !handle.have_piece(lt::piece_index_t(p))) continue;
            int64_t fstart = 0, flen = 0;
            piece_file_bounds(p, fstart, flen);
            piece_cache_put_from_file(piece_cache_dir, piece_cache_key(p), active_file_path, fstart, flen);
        }
        for (int32_t p = std::max(first_piece, last_piece - 1); p <= last_piece; ++p) {
            if (!handle.is_valid() || !handle.have_piece(lt::piece_index_t(p))) continue;
            int64_t fstart = 0, flen = 0;
            piece_file_bounds(p, fstart, flen);
            piece_cache_put_from_file(piece_cache_dir, piece_cache_key(p), active_file_path, fstart, flen);
        }
    }

    void prioritize_piece_immediately_locked(int32_t piece) {
        if (is_piece_cached_locked(piece)) return;
        lt::piece_index_t pidx(piece);
        if (!handle.have_piece(pidx)) {
            handle.piece_priority(pidx, lt::top_priority);
            handle.set_piece_deadline(pidx, 0);
        }
    }

    void update_window_locked(int32_t piece, bool is_seek) {
        if (canceled.load() || !handle.is_valid() || piece_length <= 0) return;
        piece = std::clamp(piece, first_piece, last_piece);

        // Always satisfy container footer/header probes (e.g. MKV Cues at EOF) WITHOUT trashing the active forward window!
        bool is_footer_probe = (piece >= last_piece - 1) && (priority_piece >= 0) && (priority_piece < last_piece - 4);
        if (is_footer_probe) {
            prioritize_piece_immediately_locked(piece);
            if (piece + 1 <= last_piece) {
                prioritize_piece_immediately_locked(piece + 1);
            }
            return;
        }

        bool first_request = (priority_piece < 0);
        bool jumped = !first_request && (piece < priority_piece || piece > priority_piece + 3);
        bool reset = first_request || jumped || (is_seek && piece != priority_piece);

        int32_t end = std::min(piece + prefetch_window - 1, last_piece);
        int32_t urgent_end = std::min(piece + urgent_window - 1, end);

        if (reset) {
            handle.clear_piece_deadlines();
        }

        // Priority tier 1 (urgent playback window): top_priority + tight progressive deadlines (skip already cached!)
        for (int32_t p = piece; p <= urgent_end; ++p) {
            if (is_piece_cached_locked(p)) continue;
            lt::piece_index_t pidx(p);
            if (!handle.have_piece(pidx)) {
                handle.piece_priority(pidx, lt::top_priority);
                handle.set_piece_deadline(pidx, (p - piece) * 100);
            }
        }

        // Priority tier 2 (read-ahead window): default_priority so fast peers saturate full download bandwidth
        for (int32_t p = urgent_end + 1; p <= end; ++p) {
            if (is_piece_cached_locked(p)) continue;
            lt::piece_index_t pidx(p);
            if (!handle.have_piece(pidx)) {
                handle.piece_priority(pidx, lt::default_priority);
            }
        }

        // Keep tail pieces prioritized until downloaded so seeking works immediately
        for (int32_t p = std::max(first_piece, last_piece - 1); p <= last_piece; ++p) {
            if (is_piece_cached_locked(p)) continue;
            lt::piece_index_t pidx(p);
            if (!handle.have_piece(pidx)) {
                handle.piece_priority(pidx, lt::top_priority);
            }
        }

        if (!first_request) {
            for (int32_t old = priority_piece; old <= window_end; ++old) {
                if (old < piece || old > end) {
                    bool is_header_or_footer = (old <= first_piece + 1) || (old >= last_piece - 1);
                    if (!is_header_or_footer) {
                        lt::piece_index_t pidx(old);
                        if (!handle.have_piece(pidx)) {
                            handle.piece_priority(pidx, lt::dont_download);
                        }
                    }
                }
            }
        } else {
            handle.unset_flags(lt::torrent_flags::upload_mode);
        }

        priority_piece = piece;
        window_end = end;
    }
};

extern "C" {

void dash_torrent_warmup(void) {
    (void)get_shared_session();
}

DashTorrentHandle* dash_torrent_create(
    const char* magnet_uri,
    const char* save_dir,
    const char* meta_cache_dir,
    const char* piece_cache_dir,
    int32_t preferred_file_index,
    char* err_buf,
    size_t err_len
) {
    if (!magnet_uri || !save_dir) {
        copy_cstr("Invalid torrent arguments.", err_buf, err_len);
        return nullptr;
    }

    try {
        std::error_code ec;
        fs::create_directories(save_dir, ec);
        if (ec) {
            copy_cstr("Couldn’t create temporary torrent cache directory.", err_buf, err_len);
            return nullptr;
        }
        if (meta_cache_dir && meta_cache_dir[0] != '\0') {
            fs::create_directories(meta_cache_dir, ec);
        }
        if (piece_cache_dir && piece_cache_dir[0] != '\0') {
            fs::create_directories(piece_cache_dir, ec);
        }

        lt::error_code parse_ec;
        lt::add_torrent_params atp = lt::parse_magnet_uri(magnet_uri, parse_ec);
        if (parse_ec) {
            copy_cstr("Invalid magnet link: " + parse_ec.message(), err_buf, err_len);
            return nullptr;
        }

        // Ensure reliable public trackers are always included alongside magnet trackers
        static const char* kFallbackTrackers[] = {
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://open.stealth.si:80/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "udp://tracker.openbittorrent.com:6969/announce",
            "udp://open.tracker.cl:1337/announce",
            "udp://explodie.org:6969/announce",
            "udp://tracker.bittor.pw:1337/announce",
            "http://tracker.openbittorrent.com:80/announce"
        };
        for (const char* tr : kFallbackTrackers) {
            if (std::find(atp.trackers.begin(), atp.trackers.end(), tr) == atp.trackers.end()) {
                atp.trackers.emplace_back(tr);
            }
        }

        std::string hash_str = info_hash_hex(atp.info_hashes);
        std::string meta_path;
        if (meta_cache_dir && meta_cache_dir[0] != '\0' && !hash_str.empty()) {
            meta_path = (fs::path(meta_cache_dir) / (hash_str + ".torrent")).string();
            if (fs::exists(meta_path)) {
                lt::error_code ti_ec;
                auto cached_ti = std::make_shared<lt::torrent_info>(meta_path, ti_ec);
                if (!ti_ec && cached_ti && cached_ti->is_valid()) {
                    atp.ti = cached_ti;
                }
            }
        }

        atp.save_path = save_dir;
        atp.flags &= ~lt::torrent_flags::auto_managed;
        atp.flags &= ~lt::torrent_flags::paused;
        atp.flags |= lt::torrent_flags::upload_mode;
        atp.flags |= lt::torrent_flags::duplicate_is_error;

        lt::session* sess = get_shared_session();
        // Remove any prior handle with the same info_hash cleanly before re-adding
        {
            std::lock_guard<std::mutex> lock(g_session_mu);
            lt::torrent_handle existing = sess->find_torrent(atp.info_hashes.get_best());
            if (existing.is_valid()) {
                sess->remove_torrent(existing, lt::session::delete_files);
            }
        }

        auto ctx = std::make_unique<DashTorrentHandle>();
        ctx->session = sess;
        ctx->save_dir = save_dir;
        ctx->meta_cache_path = meta_path;
        ctx->piece_cache_dir = (piece_cache_dir && piece_cache_dir[0] != '\0') ? std::string(piece_cache_dir) : "";
        ctx->info_hash_str = hash_str;
        ctx->preferred_file_index = preferred_file_index;
        {
            std::lock_guard<std::mutex> lock(g_session_mu);
            ctx->handle = sess->add_torrent(std::move(atp));
        }
        if (ctx->handle.is_valid()) {
            ctx->handle.force_reannounce(0, -1, lt::torrent_handle::ignore_min_interval);
            ctx->handle.force_dht_announce();
        }
        return ctx.release();
    } catch (const std::exception& ex) {
        copy_cstr(std::string("Torrent session error: ") + ex.what(), err_buf, err_len);
        return nullptr;
    }
}

int32_t dash_torrent_wait_metadata(
    DashTorrentHandle* ctx,
    int32_t timeout_ms,
    char* file_path_buf,
    size_t file_path_len,
    int64_t* out_file_size,
    char* video_name_buf,
    size_t video_name_len,
    char* err_buf,
    size_t err_len
) {
    if (!ctx) {
        copy_cstr("Torrent handle is invalid.", err_buf, err_len);
        return -1;
    }

    try {
    auto start = std::chrono::steady_clock::now();
    auto deadline = start + std::chrono::milliseconds(timeout_ms);
    bool found_peer = false;

    while (!ctx->canceled.load() && std::chrono::steady_clock::now() < deadline) {
        if (!ctx->handle.is_valid()) {
            copy_cstr("Torrent playback canceled.", err_buf, err_len);
            return -2;
        }
        lt::torrent_status st = ctx->handle.status();
        if (st.num_peers > 0 && !found_peer) {
            found_peer = true;
            auto extended = start + std::chrono::milliseconds(std::max(timeout_ms, 75000));
            if (extended > deadline) deadline = extended;
        }

        if (st.has_metadata) {
            std::shared_ptr<const lt::torrent_info> ti = ctx->handle.torrent_file();
            if (!ti || ti->num_files() <= 0 || ti->piece_length() <= 0) {
                copy_cstr("This torrent’s file list is unsupported.", err_buf, err_len);
                return -1;
            }

            // Cache metadata .torrent on disk for instant 0ms startup next time!
            if (!ctx->meta_cache_path.empty() && !fs::exists(ctx->meta_cache_path)) {
                try {
                    lt::create_torrent ct(*ti);
                    std::vector<char> encoded;
                    lt::bencode(std::back_inserter(encoded), ct.generate());
                    std::ofstream ofs(ctx->meta_cache_path, std::ios::binary);
                    if (ofs) {
                        ofs.write(encoded.data(), static_cast<std::streamsize>(encoded.size()));
                    }
                } catch (...) {
                    // Best-effort metadata cache
                }
            }

            const lt::file_storage& files = ti->layout();
            int32_t chosen = -1;
            int64_t largest_size = -1;

            if (ctx->preferred_file_index >= 0 && ctx->preferred_file_index < files.num_files()) {
                lt::file_index_t fidx(ctx->preferred_file_index);
                std::string name = std::string(files.file_name(fidx));
                if (!files.pad_file_at(fidx) && files.file_size(fidx) > 0 && is_supported_video_ext(name)) {
                    chosen = ctx->preferred_file_index;
                }
            }

            if (chosen < 0) {
                for (int32_t i = 0; i < files.num_files(); ++i) {
                    lt::file_index_t fidx(i);
                    if (files.pad_file_at(fidx)) continue;
                    std::string name = std::string(files.file_name(fidx));
                    int64_t sz = files.file_size(fidx);
                    if (sz > largest_size && is_supported_video_ext(name)) {
                        largest_size = sz;
                        chosen = i;
                    }
                }
            }

            if (chosen < 0) {
                copy_cstr("This torrent contains no supported video files.", err_buf, err_len);
                return -1;
            }

            lt::file_index_t fidx(chosen);
            std::string rel_path = files.file_path(fidx);
            std::string file_name = std::string(files.file_name(fidx));
            int64_t file_offset = files.file_offset(fidx);
            int64_t file_size = files.file_size(fidx);
            int32_t piece_len = ti->piece_length();
            int32_t total_pieces = ti->num_pieces();

            fs::path full_path = fs::path(ctx->save_dir) / fs::path(rel_path);
            int32_t first_p = static_cast<int32_t>(std::clamp<int64_t>(file_offset / piece_len, 0, total_pieces - 1));
            int32_t last_p = static_cast<int32_t>(std::clamp<int64_t>((file_offset + file_size - 1) / piece_len, 0, total_pieces - 1));

            {
                std::lock_guard<std::mutex> lock(ctx->mu);
                ctx->selected_file_index = chosen;
                ctx->active_video_cache_prefix = ctx->info_hash_str.empty() ? "" : (ctx->info_hash_str + "." + std::to_string(chosen));
                ctx->active_file_path = full_path.string();
                ctx->active_video_name = file_name;
                ctx->active_file_offset = file_offset;
                ctx->active_file_size = file_size;
                ctx->piece_length = piece_len;
                ctx->num_pieces = total_pieces;
                ctx->first_piece = first_p;
                ctx->last_piece = last_p;
                ctx->urgent_window = static_cast<int32_t>(std::clamp<int64_t>((12LL * 1024 * 1024) / piece_len, 3, 12));
                ctx->prefetch_window = static_cast<int32_t>(std::clamp<int64_t>((36LL * 1024 * 1024) / piece_len, 8, 36));
                ctx->metadata_ready = true;

                // Prioritize selected file's start window + tail pieces immediately (skipping already-cached pieces!)
                std::vector<lt::download_priority_t> prios(static_cast<size_t>(total_pieces), lt::dont_download);
                int32_t initial_urgent_end = std::min(first_p + ctx->urgent_window - 1, last_p);
                int32_t initial_prefetch_end = std::min(first_p + ctx->prefetch_window - 1, last_p);
                for (int32_t p = first_p; p <= initial_urgent_end; ++p) {
                    if (!ctx->is_piece_cached_locked(p)) {
                        prios[static_cast<size_t>(p)] = lt::top_priority;
                    }
                }
                for (int32_t p = initial_urgent_end + 1; p <= initial_prefetch_end; ++p) {
                    if (!ctx->is_piece_cached_locked(p)) {
                        prios[static_cast<size_t>(p)] = lt::default_priority;
                    }
                }
                for (int32_t p = std::max(first_p, last_p - 1); p <= last_p; ++p) {
                    if (!ctx->is_piece_cached_locked(p)) {
                        prios[static_cast<size_t>(p)] = lt::top_priority;
                    }
                }
                ctx->handle.prioritize_pieces(prios);
                ctx->handle.unset_flags(lt::torrent_flags::upload_mode);

                for (int32_t p = first_p; p <= initial_urgent_end; ++p) {
                    if (!ctx->is_piece_cached_locked(p)) {
                        ctx->handle.set_piece_deadline(lt::piece_index_t(p), (p - first_p) * 100);
                    }
                }
                for (int32_t p = std::max(first_p, last_p - 1); p <= last_p; ++p) {
                    if (!ctx->is_piece_cached_locked(p)) {
                        ctx->handle.set_piece_deadline(lt::piece_index_t(p), 50);
                    }
                }
                ctx->priority_piece = first_p;
                ctx->window_end = initial_prefetch_end;
            }

            copy_cstr(full_path.string(), file_path_buf, file_path_len);
            copy_cstr(file_name, video_name_buf, video_name_len);
            if (out_file_size) *out_file_size = file_size;
            return 0;
        }

        std::this_thread::sleep_for(std::chrono::milliseconds(60));
    }

    if (ctx->canceled.load()) {
        copy_cstr("Torrent playback canceled.", err_buf, err_len);
        return -2;
    }
    if (found_peer) {
        copy_cstr("This torrent timed out while downloading metadata. Try another source.", err_buf, err_len);
    } else {
        copy_cstr("Nobody is sharing this torrent right now (0 peers). Try another source.", err_buf, err_len);
    }
    return -1;
    } catch (const std::exception& ex) {
        copy_cstr(std::string("Torrent metadata error: ") + ex.what(), err_buf, err_len);
        return -1;
    } catch (...) {
        copy_cstr("Torrent metadata error.", err_buf, err_len);
        return -1;
    }
}

void dash_torrent_get_stats(DashTorrentHandle* ctx, DashTorrentStats* out_stats) {
    if (!out_stats) return;
    std::memset(out_stats, 0, sizeof(*out_stats));
    if (!ctx || ctx->canceled.load()) return;
    try {
        std::lock_guard<std::mutex> lock(ctx->mu);
        if (ctx->canceled.load() || !ctx->handle.is_valid()) return;
        lt::torrent_status st = ctx->handle.status();
        out_stats->peers = st.num_peers;
        out_stats->seeds = st.num_seeds;
        out_stats->download_rate = st.download_rate;
        out_stats->upload_rate = st.upload_rate;
        out_stats->total_done = st.total_done;
        out_stats->has_metadata = st.has_metadata ? 1 : 0;
        out_stats->error_code = st.errc ? st.errc.value() : 0;
    } catch (...) {
        // Handle invalidated concurrently; ignore safely
    }
}

int64_t dash_torrent_prioritize_and_read(
    DashTorrentHandle* ctx,
    int64_t file_offset,
    uint8_t* buffer,
    size_t length,
    int32_t is_seek,
    int32_t timeout_ms
) {
    if (!ctx || !buffer || length == 0) return -1;

    try {
        int64_t file_size = 0;
        int64_t global_offset = 0;
        int32_t piece_len = 0;
        int32_t start_piece = 0;
        size_t read_len = length;
        std::string path;
        std::string cache_dir;
        std::string cache_key;
        int64_t piece_file_start = 0;
        int64_t piece_file_len = 0;

        {
            std::lock_guard<std::mutex> lock(ctx->mu);
            if (!ctx->metadata_ready || ctx->canceled.load() || !ctx->handle.is_valid()) return -1;
            file_size = ctx->active_file_size;
            if (file_offset < 0 || file_offset >= file_size) return 0;
            if (file_offset + static_cast<int64_t>(read_len) > file_size) {
                read_len = static_cast<size_t>(file_size - file_offset);
            }
            global_offset = ctx->active_file_offset;
            piece_len = ctx->piece_length;
            path = ctx->active_file_path;
            cache_dir = ctx->piece_cache_dir;

            int64_t abs_pos = global_offset + file_offset;
            start_piece = static_cast<int32_t>(std::clamp<int64_t>(abs_pos / piece_len, ctx->first_piece, ctx->last_piece));
            ctx->piece_file_bounds(start_piece, piece_file_start, piece_file_len);
            cache_key = ctx->piece_cache_key(start_piece);

            // Clamp read to the current piece boundary so we NEVER stall waiting on 2 pieces simultaneously!
            int64_t piece_end_abs = static_cast<int64_t>(start_piece + 1) * piece_len;
            int64_t remaining_in_piece = piece_end_abs - abs_pos;
            if (remaining_in_piece > 0 && static_cast<int64_t>(read_len) > remaining_in_piece) {
                read_len = static_cast<size_t>(remaining_in_piece);
            }

            // Advance prefetch window ahead regardless of cache hit so upcoming uncached pieces keep downloading!
            ctx->update_window_locked(start_piece, is_seek != 0);
        }

        // 1. Check persistent 400 MiB LRU piece cache FIRST -> instant 0ms read!
        if (!cache_dir.empty() && !cache_key.empty() && piece_file_len > 0) {
            int64_t offset_in_piece = file_offset - piece_file_start;
            if (offset_in_piece >= 0 && offset_in_piece + static_cast<int64_t>(read_len) <= piece_file_len) {
                int64_t cached_read = 0;
                if (piece_cache_read(cache_dir, cache_key, piece_file_len, offset_in_piece, buffer, read_len, &cached_read)) {
                    return cached_read;
                }
            }
        }

        // 2. Cache miss -> wait for libtorrent to finish downloading this piece
        auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(timeout_ms);
        lt::piece_index_t pidx(start_piece);
        while (!ctx->canceled.load()) {
            bool ready = false;
            {
                std::lock_guard<std::mutex> lock(ctx->mu);
                if (ctx->canceled.load() || !ctx->handle.is_valid()) return -1;
                ready = ctx->handle.have_piece(pidx);
            }
            if (ready) break;
            if (std::chrono::steady_clock::now() >= deadline) return -1;
            std::this_thread::sleep_for(std::chrono::milliseconds(20));
        }
        if (ctx->canceled.load()) return -1;

        int fd = -1;
        for (int attempt = 0; attempt < 25 && !ctx->canceled.load(); ++attempt) {
            fd = ::open(path.c_str(), O_RDONLY);
            if (fd >= 0) break;
            std::this_thread::sleep_for(std::chrono::milliseconds(20));
        }
        if (fd < 0) return -1;

        ssize_t total_read = 0;
        while (static_cast<size_t>(total_read) < read_len && !ctx->canceled.load()) {
            ssize_t n = ::pread(fd, buffer + total_read, read_len - static_cast<size_t>(total_read), file_offset + total_read);
            if (n < 0) {
                ::close(fd);
                return -1;
            }
            if (n == 0) {
                std::this_thread::sleep_for(std::chrono::milliseconds(15));
                if (std::chrono::steady_clock::now() >= deadline) break;
                continue;
            }
            total_read += n;
        }
        ::close(fd);

        // 3. Persist verified piece into the 400 MiB LRU cache so reopening or seeking later is instantaneous!
        if (total_read > 0 && !cache_dir.empty() && !cache_key.empty() && piece_file_len > 0) {
            piece_cache_put_from_file(cache_dir, cache_key, path, piece_file_start, piece_file_len);
        }

        return static_cast<int64_t>(total_read);
    } catch (...) {
        return -1;
    }
}

void dash_torrent_retain(DashTorrentHandle* ctx) {
    if (!ctx) return;
    ctx->refcount.fetch_add(1, std::memory_order_relaxed);
}

void dash_torrent_cancel(DashTorrentHandle* ctx) {
    if (!ctx) return;
    ctx->canceled.store(true);
}

void dash_torrent_destroy(DashTorrentHandle* ctx) {
    if (!ctx) return;
    if (ctx->refcount.fetch_sub(1, std::memory_order_acq_rel) > 1) {
        return;
    }
    ctx->canceled.store(true);
    std::string dir = ctx->save_dir;
    try {
        std::lock_guard<std::mutex> lock(ctx->mu);
        ctx->flush_window_to_cache_locked();
        if (ctx->session && ctx->handle.is_valid()) {
            std::lock_guard<std::mutex> slock(g_session_mu);
            ctx->session->remove_torrent(ctx->handle, lt::session::delete_files);
        }
    } catch (...) {
        // Best-effort cleanup
    }
    delete ctx;
    if (!dir.empty()) {
        std::error_code ec;
        fs::remove_all(dir, ec);
    }
}

int64_t dash_torrent_cache_size_bytes(const char* cache_root_dir) {
    if (!cache_root_dir || cache_root_dir[0] == '\0') return 0;
    std::lock_guard<std::mutex> lock(g_piece_cache_mu);
    std::error_code ec;
    int64_t total = 0;
    if (!fs::exists(cache_root_dir, ec)) return 0;
    for (const auto& entry : fs::recursive_directory_iterator(cache_root_dir, ec)) {
        if (entry.is_regular_file(ec)) {
            total += static_cast<int64_t>(entry.file_size(ec));
        }
    }
    return total;
}

void dash_torrent_cache_clear(const char* cache_root_dir) {
    if (!cache_root_dir || cache_root_dir[0] == '\0') return;
    std::lock_guard<std::mutex> lock(g_piece_cache_mu);
    std::error_code ec;
    if (!fs::exists(cache_root_dir, ec)) return;
    for (const auto& entry : fs::directory_iterator(cache_root_dir, ec)) {
        fs::remove_all(entry.path(), ec);
    }
}

} // extern "C"

struct DashTorrentDownloadHandle {
    lt::session* session = nullptr;
    lt::torrent_handle handle;
    std::string info_hash_str;
    std::string dest_dir;
    std::string meta_cache_path;
    int32_t preferred_file_index = -1;
    bool file_selected = false;
    int32_t selected_file_index = -1;
    std::string file_path;
    int64_t file_size = 0;
    std::string error_message;
    std::mutex mu;
};

extern "C" {

DashTorrentDownloadHandle* dash_torrent_download_start(
    const char* magnet_uri,
    const char* dest_dir,
    const char* meta_cache_dir,
    int32_t preferred_file_index,
    char* err_buf,
    size_t err_len
) {
    if (!magnet_uri || !dest_dir) {
        copy_cstr("Invalid download arguments.", err_buf, err_len);
        return nullptr;
    }
    try {
        std::error_code ec;
        fs::create_directories(dest_dir, ec);
        if (ec) {
            copy_cstr("Couldn’t create downloads folder.", err_buf, err_len);
            return nullptr;
        }
        if (meta_cache_dir && meta_cache_dir[0] != '\0') {
            fs::create_directories(meta_cache_dir, ec);
        }

        lt::error_code parse_ec;
        lt::add_torrent_params atp = lt::parse_magnet_uri(magnet_uri, parse_ec);
        if (parse_ec) {
            copy_cstr("Invalid magnet link: " + parse_ec.message(), err_buf, err_len);
            return nullptr;
        }

        static const char* kFallbackTrackers[] = {
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://open.stealth.si:80/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "udp://tracker.openbittorrent.com:6969/announce",
            "udp://open.tracker.cl:1337/announce",
            "udp://explodie.org:6969/announce",
            "http://tracker.openbittorrent.com:80/announce"
        };
        for (const char* tr : kFallbackTrackers) {
            if (std::find(atp.trackers.begin(), atp.trackers.end(), tr) == atp.trackers.end()) {
                atp.trackers.emplace_back(tr);
            }
        }

        std::string hash_str = info_hash_hex(atp.info_hashes);
        std::string meta_path;
        if (meta_cache_dir && meta_cache_dir[0] != '\0' && !hash_str.empty()) {
            meta_path = (fs::path(meta_cache_dir) / (hash_str + ".torrent")).string();
            if (fs::exists(meta_path)) {
                lt::error_code ti_ec;
                auto cached_ti = std::make_shared<lt::torrent_info>(meta_path, ti_ec);
                if (!ti_ec && cached_ti && cached_ti->is_valid()) {
                    atp.ti = cached_ti;
                }
            }
        }

        atp.save_path = dest_dir;
        atp.flags &= ~lt::torrent_flags::auto_managed;
        atp.flags &= ~lt::torrent_flags::paused;
        atp.flags |= lt::torrent_flags::upload_mode;

        lt::session* sess = get_download_session();
        auto ctx = std::make_unique<DashTorrentDownloadHandle>();
        ctx->session = sess;
        ctx->info_hash_str = hash_str;
        ctx->meta_cache_path = meta_path;
        ctx->preferred_file_index = preferred_file_index;
        {
            std::lock_guard<std::mutex> slock(g_download_session_mu);
            lt::torrent_handle existing = sess->find_torrent(atp.info_hashes.get_best());
            auto group_it = g_download_groups.find(hash_str);
            if (existing.is_valid() && group_it != g_download_groups.end()) {
                // Season pack already active in g_download_session -> REUSE the handle & swarm so
                // multiple episodes from the same season pack download concurrently at full speed!
                ctx->handle = existing;
                ctx->dest_dir = group_it->second.save_dir;
                group_it->second.total_refs += 1;
            } else {
                if (existing.is_valid()) {
                    sess->remove_torrent(existing);
                }
                ctx->dest_dir = dest_dir;
                ctx->handle = sess->add_torrent(std::move(atp));
                SharedDownloadGroup grp;
                grp.save_dir = dest_dir;
                grp.total_refs = 1;
                g_download_groups[hash_str] = std::move(grp);
            }
        }
        if (ctx->handle.is_valid()) {
            ctx->handle.force_reannounce(0, -1, lt::torrent_handle::ignore_min_interval);
            ctx->handle.force_dht_announce();
        }
        return ctx.release();
    } catch (const std::exception& ex) {
        copy_cstr(std::string("Download start error: ") + ex.what(), err_buf, err_len);
        return nullptr;
    }
}

void dash_torrent_download_poll(
    DashTorrentDownloadHandle* ctx,
    DashTorrentDownloadStatus* out_status,
    char* file_path_buf,
    size_t file_path_len,
    char* err_buf,
    size_t err_len
) {
    if (!out_status) return;
    std::memset(out_status, 0, sizeof(*out_status));
    if (!ctx) {
        out_status->state = -1;
        copy_cstr("Invalid download handle.", err_buf, err_len);
        return;
    }

    std::lock_guard<std::mutex> lock(ctx->mu);
    try {
    if (!ctx->error_message.empty()) {
        out_status->state = -1;
        copy_cstr(ctx->error_message, err_buf, err_len);
        return;
    }
    if (!ctx->handle.is_valid()) {
        out_status->state = -1;
        copy_cstr("Torrent download stopped.", err_buf, err_len);
        return;
    }

    lt::torrent_status st = ctx->handle.status();
    out_status->peers = st.num_peers;
    out_status->seeds = st.num_seeds;
    out_status->download_rate = st.download_rate;

    if (st.errc) {
        ctx->error_message = "Torrent error: " + st.errc.message();
        out_status->state = -1;
        copy_cstr(ctx->error_message, err_buf, err_len);
        return;
    }

    if (!st.has_metadata) {
        out_status->state = 0;
        out_status->progress = 0.0;
        return;
    }

    if (!ctx->file_selected) {
        std::shared_ptr<const lt::torrent_info> ti = ctx->handle.torrent_file();
        if (!ti || ti->num_files() <= 0) {
            ctx->error_message = "Unsupported torrent file list.";
            out_status->state = -1;
            copy_cstr(ctx->error_message, err_buf, err_len);
            return;
        }
        const lt::file_storage& files = ti->layout();
        int32_t chosen = -1;
        int64_t largest = -1;

        if (ctx->preferred_file_index >= 0 && ctx->preferred_file_index < files.num_files()) {
            lt::file_index_t fidx(ctx->preferred_file_index);
            if (!files.pad_file_at(fidx) && files.file_size(fidx) > 0 && is_supported_video_ext(std::string(files.file_name(fidx)))) {
                chosen = ctx->preferred_file_index;
            }
        }
        if (chosen < 0) {
            for (int32_t i = 0; i < files.num_files(); ++i) {
                lt::file_index_t fidx(i);
                if (files.pad_file_at(fidx)) continue;
                int64_t sz = files.file_size(fidx);
                if (sz > largest && is_supported_video_ext(std::string(files.file_name(fidx)))) {
                    largest = sz;
                    chosen = i;
                }
            }
        }
        if (chosen < 0) {
            ctx->error_message = "No supported video file found in torrent.";
            out_status->state = -1;
            copy_cstr(ctx->error_message, err_buf, err_len);
            return;
        }

        lt::file_index_t fidx(chosen);
        ctx->selected_file_index = chosen;
        ctx->file_size = files.file_size(fidx);
        ctx->file_path = (fs::path(ctx->dest_dir) / fs::path(files.file_path(fidx))).string();

        // Union file priorities across ALL active downloads sharing this info_hash!
        {
            std::lock_guard<std::mutex> slock(g_download_session_mu);
            auto& grp = g_download_groups[ctx->info_hash_str];
            grp.file_refs[chosen] += 1;

            std::vector<lt::download_priority_t> file_prios(static_cast<size_t>(files.num_files()), lt::dont_download);
            for (const auto& kv : grp.file_refs) {
                if (kv.second > 0 && kv.first >= 0 && kv.first < files.num_files()) {
                    file_prios[static_cast<size_t>(kv.first)] = lt::default_priority;
                }
            }
            ctx->handle.prioritize_files(file_prios);
            ctx->handle.unset_flags(lt::torrent_flags::upload_mode);

            // Immediately boost the newly selected episode's first pieces so parallel episodes
            // begin downloading simultaneously instead of waiting behind an earlier file's queue.
            int32_t piece_len = ti->piece_length();
            if (piece_len > 0) {
                int64_t f_off = files.file_offset(fidx);
                int64_t f_sz = files.file_size(fidx);
                int32_t fp = static_cast<int32_t>(std::clamp<int64_t>(f_off / piece_len, 0, ti->num_pieces() - 1));
                int32_t lp = static_cast<int32_t>(std::clamp<int64_t>((f_off + f_sz - 1) / piece_len, 0, ti->num_pieces() - 1));
                for (int32_t p = fp; p <= std::min(fp + 7, lp); ++p) {
                    lt::piece_index_t pidx(p);
                    if (!ctx->handle.have_piece(pidx)) {
                        ctx->handle.piece_priority(pidx, lt::top_priority);
                        ctx->handle.set_piece_deadline(pidx, (p - fp) * 250);
                    }
                }
            }
        }
        ctx->file_selected = true;
    }

    std::vector<int64_t> file_prog;
    ctx->handle.file_progress(file_prog, lt::torrent_handle::piece_granularity);
    int64_t done = (ctx->selected_file_index >= 0 && static_cast<size_t>(ctx->selected_file_index) < file_prog.size())
        ? file_prog[static_cast<size_t>(ctx->selected_file_index)]
        : st.total_wanted_done;
    int64_t total = ctx->file_size > 0 ? ctx->file_size : st.total_wanted;

    out_status->bytes_done = done;
    out_status->total_bytes = total;
    out_status->progress = (total > 0) ? std::clamp(static_cast<double>(done) / static_cast<double>(total), 0.0, 1.0) : 0.0;
    copy_cstr(ctx->file_path, file_path_buf, file_path_len);

    if (total > 0 && done >= total && fs::exists(ctx->file_path)) {
        out_status->progress = 1.0;
        out_status->state = 2; // Finished!
    } else {
        out_status->state = 1; // Downloading
    }
    } catch (const std::exception& ex) {
        ctx->error_message = ex.what();
        out_status->state = -1;
        copy_cstr(ctx->error_message, err_buf, err_len);
    } catch (...) {
        ctx->error_message = "Torrent download error.";
        out_status->state = -1;
        copy_cstr(ctx->error_message, err_buf, err_len);
    }
}

void dash_torrent_download_stop(DashTorrentDownloadHandle* ctx, int32_t delete_files) {
    if (!ctx) return;
    std::string target_file = ctx->file_path;
    try {
        std::lock_guard<std::mutex> lock(ctx->mu);
        std::lock_guard<std::mutex> slock(g_download_session_mu);
        auto it = g_download_groups.find(ctx->info_hash_str);
        bool keep_handle_alive = false;

        if (it != g_download_groups.end()) {
            it->second.total_refs = std::max(0, it->second.total_refs - 1);
            if (ctx->file_selected && ctx->selected_file_index >= 0) {
                auto fit = it->second.file_refs.find(ctx->selected_file_index);
                if (fit != it->second.file_refs.end()) {
                    fit->second = std::max(0, fit->second - 1);
                    if (fit->second == 0) {
                        it->second.file_refs.erase(fit);
                        if (ctx->handle.is_valid()) {
                            ctx->handle.file_priority(lt::file_index_t(ctx->selected_file_index), lt::dont_download);
                        }
                    }
                }
            }
            if (it->second.total_refs > 0) {
                keep_handle_alive = true;
            } else {
                g_download_groups.erase(it);
            }
        }

        if (!keep_handle_alive && ctx->session && ctx->handle.is_valid()) {
            // Never delete sibling completed episodes in the same season-pack folder; remove only handle.
            ctx->session->remove_torrent(ctx->handle);
        }
    } catch (...) {
        // Best-effort cleanup
    }
    delete ctx;
    if (delete_files && !target_file.empty()) {
        std::error_code ec;
        fs::remove(target_file, ec);
    }
}

} // extern "C"
