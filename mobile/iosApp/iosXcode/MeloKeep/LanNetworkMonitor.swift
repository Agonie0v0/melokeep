import Foundation
import Network
import UIKit
import ComposeApp

private final class LanProbeNoRedirectDelegate: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}

final class LanNetworkMonitor: NSObject, IosLanProbePlatformDelegate {
    static let shared = LanNetworkMonitor()

    private let stateLock = NSLock()
    private let monitor = NWPathMonitor()
    private let monitorQueue = DispatchQueue(label: "io.github.agonie0v0.melokeep.lan-monitor")
    private let noRedirectDelegate = LanProbeNoRedirectDelegate()

    private var started = false
    private var foregroundObserver: NSObjectProtocol?

    private lazy var probeSession: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.urlCache = nil
        config.httpShouldSetCookies = false
        config.waitsForConnectivity = false
        config.connectionProxyDictionary = [:]
        config.timeoutIntervalForRequest = 1.5
        config.timeoutIntervalForResource = 2.0
        return URLSession(configuration: config, delegate: noRedirectDelegate, delegateQueue: nil)
    }()

    private override init() {
        super.init()
    }

    deinit {
        if let observer = foregroundObserver {
            NotificationCenter.default.removeObserver(observer)
        }
        monitor.cancel()
    }

    func start() {
        stateLock.lock()
        if started {
            stateLock.unlock()
            return
        }
        started = true
        stateLock.unlock()

        IosLanNetworkBridge.shared.registerProbeDelegate(delegate: self)

        monitor.pathUpdateHandler = { path in
            let satisfied = (path.status == .satisfied)
            let isLan = satisfied && (
                path.usesInterfaceType(.wifi) ||
                    path.usesInterfaceType(.wiredEthernet)
            )
            let ifaces = path.availableInterfaces
                .map { "\($0.name):\(String(describing: $0.type))" }
                .sorted()
                .joined(separator: ",")
            let gateways = path.gateways
                .map { String(describing: $0) }
                .sorted()
                .joined(separator: ",")
            let fingerprint = "\(String(describing: path.status))|\(isLan)|\(ifaces)|\(gateways)"
            IosLanNetworkBridge.shared.updateNetworkPath(
                isLanNetwork: isLan,
                pathFingerprint: fingerprint
            )
        }
        monitor.start(queue: monitorQueue)

        foregroundObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.willEnterForegroundNotification,
            object: nil,
            queue: .main
        ) { _ in
            IosLanNetworkBridge.shared.notifyForegroundRefresh()
        }
    }

    func probeGet(url: String, timeoutMs: Int64, callback: IosLanProbeCallback) {
        let callbackLock = NSLock()
        var completed = false

        func finishOnce(_ statusCode: Int32, _ body: String, _ errorMessage: String?) {
            callbackLock.lock()
            let alreadyDone = completed
            if !alreadyDone {
                completed = true
            }
            callbackLock.unlock()
            if !alreadyDone {
                callback.onComplete(
                    statusCode: statusCode,
                    body: body,
                    errorMessage: errorMessage
                )
            }
        }

        guard let targetUrl = URL(string: url) else {
            finishOnce(0, "", "invalid probe url")
            return
        }

        var request = URLRequest(
            url: targetUrl,
            cachePolicy: .reloadIgnoringLocalCacheData,
            timeoutInterval: max(0.3, Double(timeoutMs) / 1000.0)
        )
        request.httpMethod = "GET"
        request.setValue("MeloKeep-iOS", forHTTPHeaderField: "User-Agent")

        let task = probeSession.dataTask(with: request) { data, response, error in
            if let error = error {
                finishOnce(0, "", error.localizedDescription)
                return
            }
            guard let httpResp = response as? HTTPURLResponse else {
                finishOnce(0, "", "non-http response")
                return
            }
            let body: String
            if let data = data, !data.isEmpty {
                let prefixData = Data(data.prefix(65536))
                body = String(data: prefixData, encoding: .utf8)
                    ?? String(decoding: prefixData, as: UTF8.self)
            } else {
                body = ""
            }
            finishOnce(Int32(httpResp.statusCode), body, nil)
        }
        task.resume()
    }
}
