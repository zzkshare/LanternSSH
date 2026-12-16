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
}
