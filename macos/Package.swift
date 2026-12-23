// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "DashMac",
    platforms: [
        .macOS(.v14)
    ],
    products: [
        .library(name: "DashCore", targets: ["DashCore"]),
        .executable(name: "DASH", targets: ["DashApp"])
    ],
    targets: [
        .target(
            name: "CTorrentBridge",
            path: "Sources/CTorrentBridge",
            publicHeadersPath: "include",
            cxxSettings: [
                .unsafeFlags([
                    "-std=c++20",
                    "-fexceptions",
                    "-DTORRENT_LINKING_SHARED",
                    "-DBOOST_ASIO_NO_DEPRECATED",
                    "-DBOOST_SYSTEM_USE_UTF8",
                    "-DTORRENT_ABI_VERSION=2",
                    "-DTORRENT_USE_OPENSSL",
                    "-DTORRENT_USE_LIBCRYPTO",
                    "-DTORRENT_SSL_PEERS",
                    "-DOPENSSL_NO_SSL2",
                    "-DOPENSSL_NO_SSL3",
                    "-DOPENSSL_NO_TLS1",
                    "-DOPENSSL_NO_TLS1_1",
                    "-DOPENSSL_NO_DTLS1",
                    "-I/opt/homebrew/include",
                    "-I/opt/homebrew/opt/libtorrent-rasterbar/include",
                    "-I/opt/homebrew/opt/boost/include",
                    "-I/opt/homebrew/opt/openssl@3/include",
                    "-I/opt/homebrew/opt/openssl@4/include"
                ])
            ],
            linkerSettings: [
                .unsafeFlags([
                    "-L/opt/homebrew/lib",
                    "-L/opt/homebrew/opt/libtorrent-rasterbar/lib",
                    "-L/opt/homebrew/opt/openssl@3/lib",
                    "-L/opt/homebrew/opt/openssl@4/lib"
                ]),
                .linkedLibrary("torrent-rasterbar"),
                .linkedLibrary("ssl"),
                .linkedLibrary("crypto")
            ]
        ),
        .target(
            name: "CMpv",
            path: "Sources/CMpv",
            publicHeadersPath: "include",
            cSettings: [
                .unsafeFlags([
                    "-I/opt/homebrew/include",
                    "-I/opt/homebrew/opt/mpv/include"
                ])
            ],
            linkerSettings: [
                .unsafeFlags([
                    "-L/opt/homebrew/lib",
                    "-L/opt/homebrew/opt/mpv/lib"
                ]),
                .linkedLibrary("mpv")
            ]
        ),
        .target(
            name: "DashCore",
            path: "Sources/DashCore",
            swiftSettings: [
                .swiftLanguageMode(.v5)
            ]
        ),
        .executableTarget(
            name: "DashApp",
            dependencies: ["DashCore", "CTorrentBridge", "CMpv"],
            path: "Sources/DashApp",
            swiftSettings: [
                .swiftLanguageMode(.v5),
                .unsafeFlags([
                    "-Xcc", "-I/opt/homebrew/include",
                    "-Xcc", "-I/opt/homebrew/opt/mpv/include"
                ])
            ],
            linkerSettings: [
                .linkedFramework("OpenGL"),
                .unsafeFlags([
                    "-Xlinker", "-rpath", "-Xlinker", "/opt/homebrew/lib",
                    "-Xlinker", "-rpath", "-Xlinker", "/opt/homebrew/opt/mpv/lib",
                    "-Xlinker", "-rpath", "-Xlinker", "/opt/homebrew/opt/libtorrent-rasterbar/lib"
                ])
            ]
        ),
        .testTarget(
            name: "DashCoreTests",
            dependencies: ["DashCore"],
            path: "Tests/DashCoreTests",
            swiftSettings: [
                .swiftLanguageMode(.v5)
            ]
        )
    ],
    cxxLanguageStandard: .cxx20
)
