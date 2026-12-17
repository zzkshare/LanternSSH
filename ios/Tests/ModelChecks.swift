import Foundation

// macOS-hosted checks against the same Foundation-only models as the iOS app.
@main
struct ModelChecks {
    static func main() throws {
        var site = Site(host: "127.0.0.1", port: 1688)
        let sibling = Site(host: "Portal.internal", port: 443, https: true, localPort: 18081)
        let profile = Profile(name: "Lab", host: "ssh.example", port: 2222, username: "demo",
                              sites: [site, sibling])
        try profile.validate()
        let data = try JSONEncoder().encode(profile)
        var restored = try JSONDecoder().decode(Profile.self, from: data)
        precondition(restored == profile && restored.usesChromeCompatibility)
        precondition(!String(decoding: data, as: UTF8.self).contains("chromeCompatibility"))
        restored.usesChromeCompatibility = false
        let saved = try JSONEncoder().encode(restored)
        let optedOut = try JSONDecoder().decode(Profile.self, from: saved)
        precondition(!optedOut.usesChromeCompatibility && optedOut.id == profile.id)
        precondition(site.matches(URL(string: "http://127.0.0.1:1688/admin")!))
        precondition(!site.matches(URL(string: "http://127.0.0.1:8080/")!))
        precondition(sibling.matches(URL(string: "https://portal.internal/dashboard")!))
        precondition(!sibling.matches(URL(string: "http://portal.internal:443/")!))
        precondition(!sibling.matches(URL(string: "https://demo@portal.internal/")!))
        precondition(Site(host: "::1", port: 8080).matches(URL(string: "http://[::1]:8080/")!))

        site.nameFromTitle("https://portal.internal/?private")
        precondition(site.name.isEmpty)
        site.nameFromTitle("  设备\n  控制台  ")
        site.nameFromTitle("不覆盖")
        precondition(site.name == "设备 控制台")

        var invalid = profile
        invalid.sites[0].localPort = sibling.localPort
        precondition((try? invalid.validate()) == nil)
        precondition(Site(path: "//other.example").url == nil)
        precondition(Site(host: "127.0.0.1:80").url == nil)
        precondition(Site(port: 65536).url == nil)
        try keyImportChecks()
        try loopbackChecks()
        print("Profile, site, key import and loopback checks passed")
    }

    private static func keyImportChecks() throws {
        // Only synthetic envelope syntax is checked. No key generation or SSH calls.
        let mock = Data("synthetic example".utf8).base64EncodedString()
        func envelope(_ kind: String, _ body: String) -> String {
            "-----BEGIN \(kind)-----\n\(body)\n-----END \(kind)-----\n"
        }
        func rejected(_ reason: String, _ action: () throws -> Data) {
            do {
                _ = try action()
                preconditionFailure("Invalid import accepted")
            } catch let error as LanternDataError {
                precondition(error.message.contains(reason))
            } catch {
                preconditionFailure("Unexpected import error type")
            }
        }
        let source = envelope("OPENSSH PRIVATE KEY", mock)
        let expected = Data(source.utf8)
        let windows = "\u{FEFF}" + source.replacingOccurrences(of: "\n", with: "\r\n")
        let mac = source.replacingOccurrences(of: "\n", with: "\r")
        for input in [source, windows, mac, " \n" + source + " "] {
            let result = try KeyImport.parse(input)
            precondition(result == expected)
        }
        for kind in ["RSA PRIVATE KEY", "EC PRIVATE KEY", "PRIVATE KEY"] {
            let input = envelope(kind, mock)
            let result = try KeyImport.parse(input)
            precondition(result == Data(input.utf8))
        }
        _ = try KeyImport.parse(envelope("RSA PRIVATE KEY", "Proc-Type: 4,ENCRYPTED\nDEK-Info: TEST\n\n" + mock))
        rejected("为空") { try KeyImport.parse("\u{FEFF}\n  ") }
        rejected("公钥") { try KeyImport.parse("ssh-ed25519 \(mock) test") }
        rejected("公钥") { try KeyImport.parse(envelope("PUBLIC KEY", mock)) }
        rejected("PPK") { try KeyImport.parse("PuTTY-User-Key-File-3: test") }
        rejected("PKCS#8") { try KeyImport.parse(envelope("ENCRYPTED PRIVATE KEY", mock)) }
        rejected("无法识别") { try KeyImport.parse("not a key") }
        rejected("不完整") { try KeyImport.parse(String(source.dropLast(12))) }
        rejected("匹配") { try KeyImport.parse(source.replacingOccurrences(of: "END OPENSSH", with: "END RSA")) }
        rejected("正文") { try KeyImport.parse(envelope("EC PRIVATE KEY", "not-base64!")) }

        let manager = FileManager.default
        let temp = manager.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try manager.createDirectory(at: temp, withIntermediateDirectories: false)
        defer { try? manager.removeItem(at: temp) }
        for name in ["synthetic.txt", "synthetic"] {
            let url = temp.appendingPathComponent(name)
            try Data(windows.utf8).write(to: url)
            let result = try KeyImport.read(url)
            precondition(result == expected)
        }
        let file = temp.appendingPathComponent("synthetic")
        let link = temp.appendingPathComponent("link")
        try manager.createSymbolicLink(at: link, withDestinationURL: file)
        rejected("普通文件") { try KeyImport.read(link) }
        rejected("普通文件") { try KeyImport.read(temp) }
        try Data([0xff, 0xfe]).write(to: file)
        rejected("UTF-8") { try KeyImport.read(file) }
        let max = 128 * 1024
        let boundary = source + String(repeating: " ", count: max - expected.count)
        try Data(boundary.utf8).write(to: file)
        let result = try KeyImport.read(file)
        precondition(result == expected)
        try Data((boundary + " ").utf8).write(to: file)
        rejected("128 KB") { try KeyImport.read(file) }
        rejected("128 KB") { try KeyImport.parse(boundary + " ") }
    }

    private static func loopbackChecks() throws {
        let web = Site(port: 1688)
        let tls = Site(port: 443, https: true)
        var routes = try LoopbackRoutes(sites: [web, tls, Site(host: "localhost", port: 1688)],
                                        ports: [1688, 18443, 3333])
        let same = URL(string: "http://127.0.0.1:1688/app")!
        precondition(routes.transport(same) == same && routes.original(same) == same)
        let source = URL(string: "https://127.0.0.1:443/a%2Fb?x=%2B&x=%26#tab")!
        let translated = URL(string: "https://127.0.0.1:18443/a%2Fb?x=%2B&x=%26#tab")!
        precondition(routes.transport(source) == translated && routes.original(translated) == source)
        precondition(routes.transport(URL(string: "https://127.0.0.1/")!).port == 18443)
        for text in ["http://localhost:1688/", "http://127.0.0.2:1688/", "http://[::1]:1688/",
                     "http://127.0.0.1.example:1688/", "http://127.0.0.1:443/", "https://127.0.0.1:1688/",
                     "ftp://127.0.0.1:1688/", "http://user@127.0.0.1:1688/", "https://example.org:18443/"] {
            let url = URL(string: text)!
            precondition(routes.transport(url) == url && routes.original(url) == url)
        }
        try routes.add(Site(port: 8080), port: 18080)
        try routes.add(Site(port: 8080, path: "/status"), port: 28080)
        let status = URL(string: "http://127.0.0.1:8080/status")!
        precondition(routes.transport(status).port == 18080)
        precondition(routes.original(URL(string: "http://127.0.0.1:28080/status")!) == status)
        precondition((try? routes.add(Site(port: 18080), port: 30000)) == nil)
        precondition((try? routes.add(Site(port: 30000), port: 8080)) == nil)
        precondition((try? routes.add(Site(port: 30000), port: 18080)) == nil)
        precondition((try? LoopbackRoutes(sites: [web], ports: [])) == nil)
        precondition((try? LoopbackRoutes(sites: [web], ports: [0])) == nil)
        precondition((try? LoopbackRoutes(sites: [Site(port: 65536)], ports: [1234])) == nil)
        try routes.add(Site(port: 18080, https: true), port: 19090)
        try routes.add(Site(port: 8000), port: 80)

        let filters = try compiledFilters(routes)
        precondition(filters.prefix(2).allSatisfy { $0.1 == "block" })
        precondition(filters.dropFirst(2).allSatisfy { $0.1 == "ignore-previous-rules" })
        for text in ["http://127.0.0.1:8080/", "http://127.0.0.1:180800/", "https://127.0.0.1:1688/",
                     "https://127.0.0.1/", "wss://127.0.0.1:18080/", "ws://127.0.0.1:18443/",
                     "http://127.0.0.1:3333/", "http://user:pass@127.0.0.1:1688/"] {
            precondition(blocks(text, filters))
        }
        for text in ["http://127.0.0.1:1688/", "http://127.0.0.1:18080/status", "ws://127.0.0.1:18080/ws",
                     "https://127.0.0.1:18443/", "wss://127.0.0.1:18443/socket", "http://127.0.0.1/",
                     "ws://127.0.0.1:80/ws", "https://localhost:1688/", "http://127.0.0.10:1234/",
                     "http://127.0.0.1.example:8080/", "https://example.org/?q=http://127.0.0.1:9999/"] {
            precondition(!blocks(text, filters))
        }
        let empty = try compiledFilters(LoopbackRoutes())
        precondition(blocks("http://127.0.0.1/", empty) && blocks("wss://127.0.0.1:1234/", empty))
    }

    private static func compiledFilters(_ routes: LoopbackRoutes) throws -> [(NSRegularExpression, String)] {
        let json = try routes.encodedRules
        let rules = try JSONDecoder().decode([[String: [String: String]]].self, from: Data(json.utf8))
        return try rules.map { rule in
            let regex = try NSRegularExpression(pattern: rule["trigger"]!["url-filter"]!, options: .caseInsensitive)
            return (regex, rule["action"]!["type"]!)
        }
    }

    private static func blocks(_ url: String, _ filters: [(NSRegularExpression, String)]) -> Bool {
        let range = NSRange(url.startIndex..<url.endIndex, in: url)
        var blocked = false
        for (filter, action) in filters where filter.firstMatch(in: url, range: range) != nil {
            blocked = action == "block"
        }
        return blocked
    }
}
