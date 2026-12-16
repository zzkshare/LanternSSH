import AppKit
import Darwin
import Foundation
import WebKit

private func fail(_ reason: String) -> Never {
    print("::error::WKWebView loopback check failed: \(reason)")
    exit(1)
}

@main
@MainActor
final class BrowserCheck: NSObject, WKNavigationDelegate {
    private let expected = "http://127.0.0.1:1688/"
    private var web: WKWebView?
    private var status: Int?

    static func main() {
        DispatchQueue.global().asyncAfter(deadline: .now() + 25) { fail("25s timeout") }
        let app = NSApplication.shared
        app.setActivationPolicy(.prohibited)
        let check = BrowserCheck()
        Task { @MainActor in
            do { try await check.start() }
            catch { fail(String(describing: error)) }
        }
        withExtendedLifetime(check) { app.run() }
        fail("application terminated before navigation finished")
    }

    private func start() async throws {
        let site = Site(host: "127.0.0.1", port: 1688)
        let routes = try LoopbackRoutes(sites: [site], ports: [1688])
        guard let url = site.url, routes.transport(url).absoluteString == expected else {
            fail("unexpected transport address")
        }
        let rules = try await WebRouting.rules(for: routes)
        // Nothing listens on 18182. A proxied request must fail this check.
        let config = try WebRouting.configuration(proxyPort: 18182, rules: rules)
        let view = WKWebView(frame: NSRect(x: 0, y: 0, width: 390, height: 844), configuration: config)
        web = view
        view.navigationDelegate = self
        view.load(URLRequest(url: routes.transport(url)))
    }

    func webView(_ webView: WKWebView, decidePolicyFor response: WKNavigationResponse) async -> WKNavigationResponsePolicy {
        if response.isForMainFrame {
            status = (response.response as? HTTPURLResponse)?.statusCode
            guard status == 200, response.response.url?.absoluteString == expected else {
                fail("unexpected main response \(String(describing: response.response))")
            }
        }
        return .allow
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        guard status == 200, webView.url?.absoluteString == expected else { fail("missing main response") }
        webView.evaluateJavaScript("document.title") { result, error in
            guard error == nil, result as? String == "LanternLocal" else {
                fail("unexpected title \(String(describing: result)), error \(String(describing: error))")
            }
            print("WKWebView loopback check passed (HTTP 200, LanternLocal)")
            exit(0)
        }
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        fail(String(describing: error))
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        fail(String(describing: error))
    }
}
