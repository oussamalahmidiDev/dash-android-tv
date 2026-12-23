import AppKit
import DashCore
import SwiftUI

final class ImageCache: @unchecked Sendable {
    static let shared = ImageCache()

    private let memory = NSCache<NSString, NSImage>()
    private let session: URLSession

    private init() {
        memory.countLimit = 400
        memory.totalCostLimit = 180 * 1024 * 1024

        let config = URLSessionConfiguration.default
        config.urlCache = URLCache(
            memoryCapacity: 40 * 1024 * 1024,
            diskCapacity: 160 * 1024 * 1024,
            diskPath: "dash-image-cache"
        )
        config.requestCachePolicy = .returnCacheDataElseLoad
        config.timeoutIntervalForRequest = 15
        self.session = URLSession(configuration: config)
    }

    func cachedImage(for key: String) -> NSImage? {
        memory.object(forKey: key as NSString)
    }

    func load(urlString: String, allowHttp: Bool) async -> NSImage? {
        guard let url = parseHTTPURL(urlString) else { return nil }
        if url.scheme?.lowercased() != "https" && !allowHttp { return nil }
        let key = url.absoluteString
        if let existing = memory.object(forKey: key as NSString) {
            return existing
        }
        var request = URLRequest(url: url)
        request.cachePolicy = .returnCacheDataElseLoad
        guard let (data, response) = try? await session.data(for: request),
              let http = response as? HTTPURLResponse,
              (200...299).contains(http.statusCode),
              let image = NSImage(data: data) else {
            return nil
        }
        memory.setObject(image, forKey: key as NSString, cost: data.count)
        return image
    }
}

struct DashArtwork: View {
    let url: String
    let allowHttp: Bool
    var contentMode: ContentMode = .fill
    var alignment: Alignment = .center

    @State private var image: NSImage?
    @State private var loadedURL: String = ""

    var body: some View {
        ZStack(alignment: alignment) {
            if let image {
                Image(nsImage: image)
                    .resizable()
                    .aspectRatio(contentMode: contentMode)
                    .transition(.opacity.animation(.easeInOut(duration: 0.18)))
            } else {
                Color.clear
            }
        }
        .task(id: "\(url)|\(allowHttp)") {
            guard !url.isEmpty else {
                image = nil
                loadedURL = ""
                return
            }
            if loadedURL == url, image != nil { return }
            if let cached = ImageCache.shared.cachedImage(for: url) {
                image = cached
                loadedURL = url
                return
            }
            let fetched = await ImageCache.shared.load(urlString: url, allowHttp: allowHttp)
            if !Task.isCancelled {
                image = fetched
                loadedURL = url
            }
        }
    }
}

/// Exact macOS SwiftUI vector rendering of DASH's 4-stripe prism brand mark.
struct DashBrandMark: View {
    var size: CGFloat = 24

    var body: some View {
        Canvas { context, canvasSize in
            let scaleX = canvasSize.width / 64.0
            let scaleY = canvasSize.height / 56.0
            let bars: [(x1: CGFloat, x2: CGFloat, x3: CGFloat, x4: CGFloat, color: Color)] = [
                (3, 17, 25, 11, Color(red: 0.961, green: 0.835, blue: 0.361)),  // #F5D55C
                (15, 29, 37, 23, Color(red: 0.353, green: 0.843, blue: 0.910)), // #5AD7E8
                (27, 41, 49, 35, Color(red: 0.494, green: 0.851, blue: 0.467)), // #7ED977
                (39, 53, 61, 47, Color(red: 0.918, green: 0.447, blue: 0.753))  // #EA72C0
            ]
            for bar in bars {
                var path = Path()
                path.move(to: CGPoint(x: bar.x1 * scaleX, y: 45 * scaleY))
                path.addLine(to: CGPoint(x: bar.x2 * scaleX, y: 11 * scaleY))
                path.addLine(to: CGPoint(x: bar.x3 * scaleX, y: 11 * scaleY))
                path.addLine(to: CGPoint(x: bar.x4 * scaleX, y: 45 * scaleY))
                path.closeSubpath()
                context.fill(path, with: .color(bar.color))
            }
        }
        .frame(width: size * (64.0 / 56.0), height: size)
        .accessibilityHidden(true)
    }
}

/// Signature subtle geometric prism backdrop used as artwork fallback.
struct DashPrismBackground: View {
    var accent: Color = Color(red: 0.725, green: 0.922, blue: 1.0)

    var body: some View {
        Canvas { context, size in
            let w = size.width
            let h = size.height
            let bg = Gradient(colors: [
                Color(red: 0.04, green: 0.05, blue: 0.07),
                Color(red: 0.07, green: 0.09, blue: 0.12),
                Color(red: 0.10, green: 0.14, blue: 0.20)
            ])
            context.fill(
                Path(CGRect(origin: .zero, size: size)),
                with: .linearGradient(bg, startPoint: .zero, endPoint: CGPoint(x: w * 0.92, y: h * 0.76))
            )
            for idx in 0..<4 {
                let x = w * (0.39 + CGFloat(idx) * 0.155)
                let tip = x + w * 0.32
                var path = Path()
                path.move(to: CGPoint(x: x - w * 0.11, y: h))
                path.addLine(to: CGPoint(x: x + w * 0.03, y: 0))
                path.addLine(to: CGPoint(x: tip, y: 0))
                path.addLine(to: CGPoint(x: tip - w * 0.22, y: h))
                path.closeSubpath()
                let bandGrad = Gradient(colors: [
                    accent.opacity(0.03),
                    accent.opacity(0.22 - Double(idx) * 0.03),
                    Color.black.opacity(0.22)
                ])
                context.fill(
                    path,
                    with: .linearGradient(bandGrad, startPoint: CGPoint(x: x, y: h * 0.89), endPoint: CGPoint(x: tip, y: h * 0.19))
                )
                var edge = Path()
                edge.move(to: CGPoint(x: x - w * 0.11, y: h))
                edge.addLine(to: CGPoint(x: x + w * 0.03, y: 0))
                context.stroke(edge, with: .color(accent.opacity(0.20)), lineWidth: 1)
            }
        }
    }
}
