import Foundation
import Network

final class NetworkMonitor: @unchecked Sendable {
    private let monitor = NWPathMonitor()
    private let queue = DispatchQueue(label: "tv.afterglow.network-monitor")
    private let onChange: @Sendable (Bool) -> Void

    init(onChange: @escaping @Sendable (Bool) -> Void) {
        self.onChange = onChange
        monitor.pathUpdateHandler = { [weak self] path in
            let offline = path.status != .satisfied
            self?.onChange(offline)
        }
        monitor.start(queue: queue)
    }

    deinit {
        monitor.cancel()
    }
}
