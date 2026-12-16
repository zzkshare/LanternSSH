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
        print("Profile and site checks passed")
    }
}
