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
        let restored = try JSONDecoder().decode(Profile.self, from: data)
        precondition(restored == profile)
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
        print("Profile, site and key import checks passed")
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
}
