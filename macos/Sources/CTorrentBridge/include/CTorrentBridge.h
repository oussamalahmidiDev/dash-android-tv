#ifndef CTORRENT_BRIDGE_H
#define CTORRENT_BRIDGE_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct DashTorrentHandle DashTorrentHandle;

typedef struct {
    int32_t peers;
    int32_t seeds;
    int64_t download_rate;
    int64_t upload_rate;
    int64_t total_done;
    int32_t has_metadata;
    int32_t error_code;
} DashTorrentStats;

/// Pre-warms the shared libtorrent session and DHT routing table in the background.
void dash_torrent_warmup(void);

DashTorrentHandle* dash_torrent_create(
    const char* magnet_uri,
    const char* save_dir,
    const char* meta_cache_dir,
    const char* piece_cache_dir,
    int32_t preferred_file_index,
    char* err_buf,
    size_t err_len
);

int64_t dash_torrent_cache_size_bytes(const char* cache_root_dir);
void dash_torrent_cache_clear(const char* cache_root_dir);

int32_t dash_torrent_wait_metadata(
    DashTorrentHandle* handle,
    int32_t timeout_ms,
    char* file_path_buf,
    size_t file_path_len,
    int64_t* out_file_size,
    char* video_name_buf,
    size_t video_name_len,
    char* err_buf,
    size_t err_len
);

void dash_torrent_get_stats(DashTorrentHandle* handle, DashTorrentStats* out_stats);

int64_t dash_torrent_prioritize_and_read(
    DashTorrentHandle* handle,
    int64_t file_offset,
    uint8_t* buffer,
    size_t length,
    int32_t is_seek,
    int32_t timeout_ms
);

void dash_torrent_retain(DashTorrentHandle* handle);
void dash_torrent_cancel(DashTorrentHandle* handle);
void dash_torrent_destroy(DashTorrentHandle* handle);

// MARK: - Full-file background download API

typedef struct DashTorrentDownloadHandle DashTorrentDownloadHandle;

typedef struct {
    double progress;          // 0.0 ... 1.0
    int64_t bytes_done;
    int64_t total_bytes;
    int64_t download_rate;
    int32_t peers;
    int32_t seeds;
    int32_t state;            // 0 = metadata, 1 = downloading, 2 = finished, -1 = error
} DashTorrentDownloadStatus;

DashTorrentDownloadHandle* dash_torrent_download_start(
    const char* magnet_uri,
    const char* dest_dir,
    const char* meta_cache_dir,
    int32_t preferred_file_index,
    char* err_buf,
    size_t err_len
);

void dash_torrent_download_poll(
    DashTorrentDownloadHandle* handle,
    DashTorrentDownloadStatus* out_status,
    char* file_path_buf,
    size_t file_path_len,
    char* err_buf,
    size_t err_len
);

void dash_torrent_download_stop(DashTorrentDownloadHandle* handle, int32_t delete_files);

#ifdef __cplusplus
}
#endif

#endif // CTORRENT_BRIDGE_H
