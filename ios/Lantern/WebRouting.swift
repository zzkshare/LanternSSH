import Foundation
import Network
import WebKit

@MainActor
enum WebRouting {
    static func rules(for routes: LoopbackRoutes) async throws -> WKContentRuleList {
        let json = try routes.encodedRules
        guard let list = try await WKContentRuleListStore.default().compileContentRuleList(
            forIdentifier: "LanternSSH.localPorts", encodedContentRuleList: json
        ) else { throw LanternDataError("无法设置浏览器允许的本地端口") }
        return list
    }

    static func configuration(proxyPort: Int, rules: WKContentRuleList) throws -> WKWebViewConfiguration {
        guard (1...65535).contains(proxyPort), let port = NWEndpoint.Port(String(proxyPort)) else {
            throw LanternDataError("浏览器代理端口无效，请重新连接")
        }
        let endpoint = NWEndpoint.hostPort(host: "127.0.0.1", port: port)
        var proxy = ProxyConfiguration(socksv5Proxy: endpoint)
        proxy.allowFailover = false
        // Loopback origins point to our own SSH listeners, restricted by the
        // scheme/port rules below. Other hosts keep their original TLS identity.
        proxy.excludedDomains = ["127.0.0.1"]
        let store = WKWebsiteDataStore.nonPersistent()
        store.proxyConfigurations = [proxy]
        let config = WKWebViewConfiguration()
        config.websiteDataStore = store
        config.userContentController.add(rules)
        return config
    }

    static func webView(configuration: WKWebViewConfiguration, chromeCompatibility: Bool,
                        isPad: Bool, frame: CGRect = .zero) -> WKWebView {
        if chromeCompatibility {
            #if os(iOS)
            configuration.defaultWebpagePreferences.preferredContentMode = .mobile
            #endif
            configuration.userContentController.addUserScript(WKUserScript(
                source: loopbackFetch, injectionTime: .atDocumentStart, forMainFrameOnly: true, in: .page
            ))
        }
        let view = WKWebView(frame: frame, configuration: configuration)
        if chromeCompatibility {
            view.customUserAgent = chromeUserAgent(isPad: isPad)
        }
        return view
    }

    // Chrome Stable for iOS, 2026-12-15. Keep version selection offline on device.
    static func chromeUserAgent(isPad: Bool) -> String {
        let os = ProcessInfo.processInfo.operatingSystemVersion
        let platform = isPad ? "iPad; CPU OS" : "iPhone; CPU iPhone OS"
        return "Mozilla/5.0 (\(platform) \(os.majorVersion)_\(os.minorVersion) like Mac OS X) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) CriOS/160.0.8195.43 Mobile/15E148 Safari/604.1"
    }

    // WebKit can serialize Origin as null for no-referrer POSTs. Limit the
    // compatibility policy to credentialless, non-redirectable loopback JSON
    // calls. WebKit still computes Origin and enforces the real document origin.
    private static let loopbackFetch = """
    (() => {
      if (!['http:', 'https:'].includes(location.protocol) ||
          !['127.0.0.1', 'localhost', '[::1]'].includes(location.hostname) ||
          window.origin !== location.origin) return;
      const nativeFetch = window.fetch;
      function matches(input, init) {
        if (typeof input !== 'string' || init?.method !== 'POST' ||
            init.mode !== 'same-origin' || init.redirect !== 'error' ||
            init.credentials !== 'omit' || init.referrerPolicy !== 'no-referrer' ||
            init.referrer !== undefined) return false;
        const headers = init.headers;
        const type = headers instanceof Headers ? headers.get('Content-Type') :
                     headers?.['Content-Type'] ?? headers?.['content-type'];
        return type === 'application/json' && URL.canParse(input, document.baseURI) &&
               new URL(input, document.baseURI).origin === location.origin;
      }
      window.fetch = function fetch(input, init = undefined) {
        if (!matches(input, init)) return nativeFetch.apply(this, arguments);
        // Send at most the origin as Referer, never the path or query.
        return nativeFetch.call(this, input, Object.create(init, {referrerPolicy: {value: 'origin'}}));
      };
    })();
    """
}
