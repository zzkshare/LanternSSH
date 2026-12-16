import Foundation

/// WebKit may connect directly to 127.0.0.1. Translate just that literal to a
/// bound forward, keeping the configured origin for display and site matching.
struct LoopbackRoutes {
    private struct Route {
        let https: Bool
        let remote: Int
        let local: Int
    }

    private var routes: [Route] = []

    init() {}

    init(sites: [Site], ports: [Int]) throws {
        guard sites.count == ports.count else {
            throw LanternDataError("站点与本地端口数量不一致，请重新连接")
        }
        for (site, port) in zip(sites, ports) {
            try add(site, port: port)
        }
    }

    mutating func add(_ site: Site, port: Int) throws {
        guard (1...65535).contains(site.port), (1...65535).contains(port) else {
            throw LanternDataError("站点及已绑定的本地端口应为 1 至 65535")
        }
        guard site.host == "127.0.0.1" else { return }
        for existing in routes where existing.https == site.https {
            if existing.remote == site.port {
                if existing.local == port { return }
                continue
            }
            guard existing.local != port, existing.local != site.port, existing.remote != port else {
                throw LanternDataError("127.0.0.1 的站点端口与其他映射冲突，请更换本地端口后重试")
            }
        }
        routes.append(Route(https: site.https, remote: site.port, local: port))
    }

    func transport(_ original: URL) -> URL {
        translated(original, reverse: false)
    }

    func original(_ transport: URL) -> URL {
        translated(transport, reverse: true)
    }

    private func translated(_ url: URL, reverse: Bool) -> URL {
        guard var parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
              parts.percentEncodedHost == "127.0.0.1", parts.user == nil, parts.password == nil,
              let scheme = parts.scheme?.lowercased(), scheme == "http" || scheme == "https" else {
            return url
        }
        let https = scheme == "https"
        let port = parts.port ?? (https ? 443 : 80)
        // Multiple paths may share an origin. Always navigate via its first forward,
        // but recognize the actual local endpoint of each alias on the way back.
        guard let route = routes.first(where: {
            $0.https == https && (reverse ? $0.local : $0.remote) == port
        }) else { return url }
        let destination = reverse ? route.remote : route.local
        if destination == port { return url }
        parts.port = destination
        return parts.url ?? url
    }

    var encodedRules: String {
        get throws {
            typealias Rule = [String: [String: String]]
            func rule(_ pattern: String, _ action: String) -> Rule {
                ["trigger": ["url-filter": pattern], "action": ["type": action]]
            }
            let host = "127[.]0[.]0[.]1"
            // WebKit matches canonical URLs, including the slash after the authority.
            // Match optional userinfo only when blocking, never when granting access.
            let authority = "([!$%&'()*+,-.0-9:;=A-Za-z_~]*@)?" + host + "(:[0-9]+)?/"
            var rules = [
                rule("^https?://" + authority, "block"),
                rule("^wss?://" + authority, "block")
            ]
            for route in routes {
                let schemes = route.https ? ["https", "wss"] : ["http", "ws"]
                for scheme in schemes {
                    let prefix = "^\(scheme)://\(host)"
                    rules.append(rule("\(prefix):\(route.local)/", "ignore-previous-rules"))
                    if route.local == (route.https ? 443 : 80) {
                        rules.append(rule(prefix + "/", "ignore-previous-rules"))
                    }
                }
            }
            let data = try JSONSerialization.data(withJSONObject: rules, options: [.sortedKeys])
            return String(decoding: data, as: UTF8.self)
        }
    }
}
