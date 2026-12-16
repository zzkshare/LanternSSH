import Foundation
import Combine

struct Approval: Identifiable {
    let id = UUID()
    let fingerprint: String
    let login: Login
    let remember: Bool
}

@MainActor
final class Connections: ObservableObject {
    @Published private(set) var profiles: [Profile] = []
    @Published private(set) var session: TunnelReply?
    @Published private(set) var busy = false
    @Published var browser = false
    @Published var loginFor: Profile?
    @Published var approval: Approval?
    @Published var notice: String?
    private(set) var index = 0
    private let store = Storage()
    private let tunnel = Tunnel()
    private var pendingLogin: (Login, Bool)?
    private var generation = UUID()

    var current: Profile? { profiles.first }

    init() {
        do { profiles = try store.load() }
        catch { notice = error.localizedDescription }
    }

    private func persist(_ next: [Profile]) throws {
        try store.save(next)
        profiles = next
    }

    func select(_ profile: Profile) throws {
        guard session == nil, !busy else { throw LanternDataError("请先断开当前连接") }
        try profile.validate()
        if let old = profiles.first(where: { $0.id == profile.id }),
           !sameServer(profile, old) || old.username != profile.username {
            try store.forget(old)
        }
        try persist([profile] + profiles.filter { $0.id != profile.id })
    }

    func remove(_ profile: Profile) throws {
        try store.forget(profile)
        try persist(profiles.filter { $0.id != profile.id })
    }

    private func sameServer(_ a: Profile, _ b: Profile) -> Bool {
        LanternHost.canonical(a.host) == LanternHost.canonical(b.host) && a.port == b.port
    }

    func forget(_ profile: Profile) throws {
        try store.forget(profile)
    }

    func knownKey(_ profile: Profile) throws -> String? {
        try store.fingerprint(profile)
    }

    func resetTrust(_ profile: Profile) throws {
        for entry in profiles where sameServer(profile, entry) { try store.forget(entry) }
        try store.resetTrust(profile)
    }

    func open(_ site: Site) {
        guard let profile = current, let target = profile.sites.firstIndex(where: { $0.id == site.id }),
              !busy else { return }
        index = target
        if session != nil {
            browser = true
            return
        }
        busy = true
        Task {
            do {
                let login = try await Task.detached { try Storage().credentials(profile) }.value
                busy = false
                if let login { connect(login, remember: true) }
                else { loginFor = profile }
            } catch {
                busy = false
                notice = error.localizedDescription
            }
        }
    }

    func submit(_ login: Login, _ remember: Bool) {
        pendingLogin = (login, remember)
    }

    func loginDismissed() {
        guard let (login, remember) = pendingLogin else { return }
        pendingLogin = nil
        connect(login, remember: remember)
    }

    func confirm(_ approval: Approval) {
        guard let profile = current else { return }
        do {
            try store.trust(profile, pin: approval.fingerprint)
            connect(approval.login, remember: approval.remember)
        } catch { notice = error.localizedDescription }
    }

    private func connect(_ login: Login, remember: Bool) {
        guard !busy, session == nil, let profile = current else { return }
        busy = true
        Task {
            defer { busy = false }
            do {
                let pin = try store.fingerprint(profile)
                let request = TunnelRequest(op: "connect", profile: profile, pin: pin,
                                            login: pin == nil ? nil : login)
                let result = try await tunnel.send(request)
                if let fingerprint = result.fingerprint {
                    approval = Approval(fingerprint: fingerprint, login: login, remember: remember)
                    return
                }
                try check(result, for: profile)
                try await Task.detached {
                    if remember { try Storage().remember(login, for: profile) }
                    else { try Storage().forget(profile) }
                }.value
                generation = UUID()
                session = result
                browser = true
            } catch {
                _ = try? await tunnel.send(TunnelRequest(op: "close"))
                notice = error.localizedDescription + "\n如需更换密码或私钥，可在连接菜单中清除登录凭据。"
            }
        }
    }

    private func check(_ result: TunnelReply, for profile: Profile) throws {
        guard result.alive, (result.proxyPort ?? 0) > 0, result.ports?.count == profile.sites.count else {
            throw LanternDataError("SSH 隧道已断开，请重新连接")
        }
    }

    func diagnose(_ site: Site) async -> String {
        guard session != nil else { return "SSH 已断开" }
        do {
            let reply = try await tunnel.send(TunnelRequest(op: "diagnose", site: site))
            return reply.diagnostic ?? "隧道尚未收到此站点的连接请求"
        } catch { return "无法读取隧道状态" }
    }

    func add(_ site: Site) async throws -> Int {
        guard session != nil, !busy, let profile = current else { throw LanternDataError("SSH 连接不可用") }
        try site.validate()
        busy = true
        defer { busy = false }
        let result = try await tunnel.send(TunnelRequest(op: "add", site: site))
        do {
            var next = profiles
            guard next.first?.id == profile.id else { throw LanternDataError("连接已切换") }
            next[0].sites.append(site)
            try check(result, for: next[0])
            guard let ports = result.ports, let port = ports.last else {
                throw LanternDataError("没有获得新增站点的本地端口")
            }
            _ = try LoopbackRoutes(sites: next[0].sites, ports: ports)
            try persist(next)
            session = result
            return port
        } catch {
            await close()
            notice = error.localizedDescription
            throw error
        }
    }

    func title(_ id: UUID, _ name: String) {
        guard session != nil, let i = current?.sites.firstIndex(where: { $0.id == id }) else { return }
        var next = profiles
        next[0].sites[i].nameFromTitle(name)
        guard next != profiles else { return }
        do { try persist(next) }
        catch { notice = error.localizedDescription }
    }

    private func close() async {
        generation = UUID()
        browser = false
        session = nil
        _ = try? await tunnel.send(TunnelRequest(op: "close"))
    }

    func disconnect() {
        guard !busy else { return }
        busy = true
        Task {
            await close()
            busy = false
        }
    }

    func monitor() async {
        while !Task.isCancelled {
            do { try await Task.sleep(for: .seconds(4)) }
            catch { return }
            guard session != nil, !busy else { continue }
            let token = generation
            let status = try? await tunnel.send(TunnelRequest(op: "status"))
            if token == generation, !busy, status?.alive != true {
                disconnect()
                notice = "SSH 连接已断开，请检查网络后重新打开站点。"
            }
        }
    }
}
