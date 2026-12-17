import Darwin
import Foundation

struct LanternDataError: LocalizedError {
    let message: String

    init(_ message: String) { self.message = message }

    var errorDescription: String? { message }
}

/// Literal and DNS-name comparison only. Intranet names are resolved by the SSH server.
enum LanternHost {
    static func canonical(_ input: String) -> String? {
        guard !input.isEmpty, input.utf8.allSatisfy({ $0 > 32 && $0 < 127 }) else { return nil }
        let host = input.lowercased()
        if host.contains(":") {
            let literal = host.hasPrefix("[") && host.hasSuffix("]")
                ? String(host.dropFirst().dropLast()) : host
            var address = in6_addr()
            guard literal.withCString({ inet_pton(AF_INET6, $0, &address) }) == 1 else { return nil }
            var buffer = [CChar](repeating: 0, count: Int(INET6_ADDRSTRLEN))
            guard inet_ntop(AF_INET6, &address, &buffer, socklen_t(INET6_ADDRSTRLEN)) != nil else {
                return nil
            }
            return String(cString: buffer)
        }
        if host.allSatisfy({ $0.isNumber || $0 == "." }) {
            var address = in_addr()
            return host.withCString({ inet_pton(AF_INET, $0, &address) }) == 1 ? host : nil
        }
        let dns = host.hasSuffix(".") ? String(host.dropLast()) : host
        guard !dns.isEmpty, dns.utf8.count <= 253 else { return nil }
        for label in dns.split(separator: ".", omittingEmptySubsequences: false) {
            guard (1...63).contains(label.utf8.count), !label.hasPrefix("-"), !label.hasSuffix("-"),
                  label.allSatisfy({ $0.isLetter || $0.isNumber || $0 == "-" }) else { return nil }
        }
        return host
    }
}

struct Site: Identifiable, Codable, Equatable {
    var id: UUID = UUID()
    var name: String = ""
    var host: String = "127.0.0.1"
    var port: Int = 80
    var https: Bool = false
    var path: String = "/"
    var localPort: Int = 0

    private var label: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var scheme: String { https ? "https" : "http" }
    var displayName: String { label.isEmpty ? "Web · \(port)" : label }

    var url: URL? {
        guard let canonical = LanternHost.canonical(host), (1...65535).contains(port) else { return nil }
        let authority = canonical.contains(":") ? "[\(canonical)]" : canonical
        let route = path.isEmpty ? "/" : path
        guard route.hasPrefix("/"), !route.hasPrefix("//"), !route.contains("\\"),
              route.rangeOfCharacter(from: .controlCharacters) == nil,
              route.rangeOfCharacter(from: .whitespacesAndNewlines) == nil,
              route.range(of: "%(?![0-9a-fA-F]{2})", options: .regularExpression) == nil else {
            return nil
        }
        return URL(string: "\(scheme)://\(authority):\(port)\(route)")
    }

    func validate() throws {
        guard name.rangeOfCharacter(from: .controlCharacters) == nil else {
            throw LanternDataError("站点名称不能包含换行或控制字符")
        }
        guard LanternHost.canonical(host) != nil else {
            throw LanternDataError("目标主机请填写主机名或 IP 地址，不含协议、端口和路径")
        }
        guard (1...65535).contains(port) else { throw LanternDataError("目标端口应为 1 至 65535") }
        guard localPort == 0 || (1024...65535).contains(localPort) else {
            throw LanternDataError("本地端口应为 1024 至 65535，填 0 自动分配")
        }
        guard url != nil else { throw LanternDataError("网页路径须以单个 / 开头，空格请写为 %20") }
    }

    func matches(_ url: URL) -> Bool {
        guard url.user == nil, url.password == nil, url.scheme?.lowercased() == scheme,
              let raw = url.host, let remote = LanternHost.canonical(raw),
              let configured = LanternHost.canonical(host) else { return false }
        return remote == configured && (url.port ?? (https ? 443 : 80)) == port
    }

    /// Only the first usable title of a successfully loaded page can name a blank site.
    mutating func nameFromTitle(_ title: String) {
        guard label.isEmpty else { return }
        var candidate = ""
        var gap = false
        var count = 0
        for scalar in title.unicodeScalars {
            if count == 64 { break }
            if scalar.properties.generalCategory == .format { continue }
            if CharacterSet.whitespacesAndNewlines.contains(scalar) {
                gap = count > 0
                continue
            }
            guard !CharacterSet.controlCharacters.contains(scalar) else { return }
            if gap {
                if count == 63 { break }
                candidate.append(" ")
                count += 1
                gap = false
            }
            candidate.unicodeScalars.append(scalar)
            count += 1
        }
        let address = #"^(?:[a-z][a-z0-9+.-]*://|(?:https?|about|data|blob|file|javascript|mailto):|/|www\.|(?:\[[0-9a-f:.]+\]|[a-z0-9.-]+):[0-9]+(?:[/?#]|$)|[a-z0-9.-]+\.[a-z0-9-]+[/?#])"#
        guard !candidate.isEmpty,
              candidate.range(of: address, options: [.regularExpression, .caseInsensitive]) == nil else { return }
        let first = candidate.prefix { !"/?#".contains($0) }
        if let address = LanternHost.canonical(String(first)), address == LanternHost.canonical(host) { return }
        name = candidate
    }
}

struct Profile: Identifiable, Codable, Equatable {
    var id: UUID = UUID()
    var name: String = ""
    var host: String = ""
    var port: Int = 22
    var username: String = ""
    var sites: [Site] = [Site()]
    // Profiles written before 0.3.3 have no browser preference.
    var chromeCompatibility: Bool? = nil

    var usesChromeCompatibility: Bool {
        get { chromeCompatibility ?? true }
        set { chromeCompatibility = newValue }
    }

    func validate() throws {
        guard !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              name.rangeOfCharacter(from: .controlCharacters) == nil else {
            throw LanternDataError("请填写有效的连接名称")
        }
        guard LanternHost.canonical(host) != nil else {
            throw LanternDataError("SSH 主机请填写主机名或 IP 地址，不含协议、端口和路径")
        }
        guard (1...65535).contains(port) else { throw LanternDataError("SSH 端口应为 1 至 65535") }
        guard !username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              username.rangeOfCharacter(from: .controlCharacters) == nil else {
            throw LanternDataError("请填写有效的 SSH 用户名")
        }
        guard !sites.isEmpty else { throw LanternDataError("请至少添加一个内网站点") }
        var ids = Set<UUID>()
        var ports = Set<Int>()
        for (index, site) in sites.enumerated() {
            guard ids.insert(site.id).inserted else { throw LanternDataError("站点标识重复") }
            do {
                try site.validate()
            } catch {
                throw LanternDataError("站点 \(index + 1) · \(error.localizedDescription)")
            }
            if site.localPort != 0 && !ports.insert(site.localPort).inserted {
                throw LanternDataError("本地端口 \(site.localPort) 重复，请更换或使用自动分配")
            }
        }
    }
}

struct Login: Codable {
    var secret: String = ""
    var key: Data? = nil
}
