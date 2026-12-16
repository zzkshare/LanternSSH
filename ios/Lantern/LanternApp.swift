import SwiftUI

@main
struct LanternApp: App {
    var body: some Scene {
        WindowGroup {
            Dashboard()
                .tint(Color(red: 0.08, green: 0.59, blue: 0.48))
        }
    }
}

private enum ManagementAction: Identifiable {
    case clear, remove, fingerprint(String)
    var id: String { title }
    var title: String {
        switch self {
        case .clear: return "清除登录凭据？"
        case .remove: return "删除此连接？"
        case .fingerprint: return "主机指纹"
        }
    }
    var details: String {
        switch self {
        case .clear: return "下次连接需要重新输入密码或选择私钥。站点和主机指纹将保留。"
        case .remove: return "此连接的站点和登录凭据将从本机删除。"
        case .fingerprint(let value):
            return "\(value)\n\n重置信任会清除该主机和端口下所有连接的登录凭据。请先与管理员核实。"
        }
    }
}

@MainActor
private struct Dashboard: View {
    @StateObject private var model = Connections()
    @State private var editor: Profile?
    @State private var action: ManagementAction?

    var body: some View {
        NavigationStack {
            Group {
                if let profile = model.current {
                    connections(profile)
                } else {
                    ContentUnavailableView {
                        Label("内网灯塔", systemImage: "network")
                    } description: {
                        Text("添加一台 SSH 服务器，在这里打开你的内网页面。")
                    } actions: {
                        Button("新建连接") { editor = Profile() }
                            .buttonStyle(.borderedProminent)
                            .controlSize(.large)
                    }
                }
            }
            .navigationTitle("内网灯塔")
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { editor = Profile() } label: { Image(systemName: "plus") }
                        .accessibilityLabel("新建连接")
                        .disabled(model.session != nil || model.busy)
                }
            }
        }
        .task { await model.monitor() }
        .sheet(item: $editor) { profile in
            ProfileEditor(profile: profile, onSave: model.select)
        }
        .sheet(item: $model.loginFor, onDismiss: model.loginDismissed) { profile in
            LoginView(profile: profile, onLogin: model.submit)
        }
        .fullScreenCover(isPresented: $model.browser) { ActiveBrowser(model: model) }
        .alert("核对 SSH 主机指纹", isPresented: showing($model.approval), presenting: model.approval) { request in
            Button("取消", role: .cancel) {}
            Button("信任并连接") { model.confirm(request) }
        } message: { request in
            Text("\(model.current?.host ?? "")  ·  \(String(model.current?.port ?? 22))\n\(request.fingerprint)\n\n请通过可信渠道核对指纹后再继续。")
        }
        .alert(action?.title ?? "", isPresented: showing($action), presenting: action) { task in
            Button("取消", role: .cancel) {}
            if let profile = model.current {
                switch task {
                case .clear:
                    Button("清除", role: .destructive) { perform { try model.forget(profile) } }
                case .remove:
                    Button("删除", role: .destructive) { perform { try model.remove(profile) } }
                case .fingerprint:
                    Button("重置信任", role: .destructive) { perform { try model.resetTrust(profile) } }
                }
            }
        } message: { task in
            Text(task.details)
        }
        .alert("连接提示", isPresented: showing($model.notice), presenting: model.notice) { _ in
            Button("好", role: .cancel) {}
        } message: { text in Text(text) }
    }

    private func showing<T>(_ binding: Binding<T?>) -> Binding<Bool> {
        Binding(get: { binding.wrappedValue != nil }, set: { if !$0 { binding.wrappedValue = nil } })
    }

    private func perform(_ work: () throws -> Void) {
        do { try work() }
        catch { model.notice = error.localizedDescription }
    }

    private func connections(_ profile: Profile) -> some View {
        List {
            Section {
                card(profile)
                    .listRowInsets(EdgeInsets())
                    .listRowBackground(Color.clear)
            }
            Section {
                ForEach(profile.sites) { site in
                    Button { model.open(site) } label: {
                        siteRow(site, profile: profile)
                    }
                    .buttonStyle(.plain)
                    .disabled(model.busy)
                }
            } header: {
                HStack {
                    Text("内网站点 · \(profile.sites.count)")
                    Spacer()
                    if model.session == nil {
                        Button("管理站点") { editor = profile }.disabled(model.busy)
                    }
                }
            } footer: {
                Text(model.session == nil ? "轻点站点即可连接并打开内置浏览器。" : "所有站点共用一条 SSH 连接。关闭网页后，连接仍会保留。")
            }
            if model.session != nil {
                Section {
                    Button("断开连接", role: .destructive, action: model.disconnect)
                        .frame(maxWidth: .infinity)
                        .disabled(model.busy)
                }
            }
        }
    }

    private func card(_ profile: Profile) -> some View {
        VStack(alignment: .leading, spacing: 18) {
            HStack {
                Circle().fill(model.session == nil ? Color.white.opacity(0.55) : .mint)
                    .frame(width: 8, height: 8)
                Text(model.busy ? "处理中" : model.session == nil ? "未连接" : "已连接")
                    .font(.subheadline.weight(.medium))
                Spacer()
                if model.busy { ProgressView().tint(.white) }
                else if model.session == nil { options(profile) }
                else { Image(systemName: "lock.shield.fill") }
            }
            VStack(alignment: .leading, spacing: 6) {
                Text(profile.name).font(.title2.bold())
                Text("\(profile.username)@\(profile.host) · \(String(profile.port))")
                    .font(.subheadline.monospaced())
                    .opacity(0.82)
                    .lineLimit(1)
                    .truncationMode(.middle)
            }
            if let first = profile.sites.first {
                Button { model.open(first) } label: {
                    Label("打开浏览器", systemImage: "safari")
                        .font(.headline)
                        .foregroundStyle(Color(red: 0.04, green: 0.27, blue: 0.25))
                        .frame(maxWidth: .infinity, minHeight: 46)
                        .background(Color(red: 0.65, green: 0.97, blue: 0.78), in: RoundedRectangle(cornerRadius: 14))
                }
                .buttonStyle(.plain)
                .disabled(model.busy)
            }
        }
        .padding(20)
        .foregroundStyle(.white)
        .background {
            LinearGradient(colors: [Color(red: 0.04, green: 0.23, blue: 0.25),
                                    Color(red: 0.06, green: 0.42, blue: 0.35)],
                           startPoint: .topLeading, endPoint: .bottomTrailing)
        }
        .clipShape(RoundedRectangle(cornerRadius: 20))
    }

    private func options(_ profile: Profile) -> some View {
        Menu {
            if model.profiles.count > 1 {
                Section("切换连接") {
                    ForEach(model.profiles) { entry in
                        Button {
                            perform { try model.select(entry) }
                        } label: {
                            Label(entry.name, systemImage: entry.id == profile.id ? "checkmark" : "server.rack")
                        }
                    }
                }
            }
            Button("编辑连接", systemImage: "pencil") { editor = profile }
            Button("清除登录凭据", systemImage: "key") { action = .clear }
            Button("查看主机指纹", systemImage: "checkmark.shield") {
                perform {
                    if let value = try model.knownKey(profile) { action = .fingerprint(value) }
                    else { model.notice = "这台主机尚未保存指纹。" }
                }
            }
            Button("删除连接", systemImage: "trash", role: .destructive) { action = .remove }
        } label: {
            Label("连接菜单", systemImage: "ellipsis.circle").labelStyle(.iconOnly)
                .font(.title2).frame(width: 44, height: 32)
        }
        .tint(.white)
    }

    private func siteRow(_ site: Site, profile: Profile) -> some View {
        HStack(spacing: 14) {
            Image(systemName: site.https ? "lock.fill" : "globe")
                .foregroundStyle(.tint)
                .frame(width: 42, height: 42)
                .background(.mint.opacity(0.14), in: RoundedRectangle(cornerRadius: 13))
            VStack(alignment: .leading, spacing: 4) {
                Text(site.displayName).font(.headline).lineLimit(1)
                Text("\(site.https ? "https" : "http")://\(site.host):\(String(site.port))")
                    .font(.caption.monospaced())
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                if let i = profile.sites.firstIndex(where: { $0.id == site.id }),
                   let ports = model.session?.ports, ports.indices.contains(i) {
                    Text("本地端口 \(String(ports[i]))").font(.caption).foregroundStyle(.secondary)
                }
            }
            Spacer()
            Image(systemName: "chevron.right").font(.footnote).foregroundStyle(.tertiary)
        }
        .padding(.vertical, 6)
        .contentShape(Rectangle())
    }
}

@MainActor
private struct ActiveBrowser: View {
    @ObservedObject var model: Connections

    var body: some View {
        if let profile = model.current, let port = model.session?.proxyPort, let ports = model.session?.ports {
            BrowserView(profile: profile, initialIndex: model.index, proxyPort: port,
                        localPorts: ports, onClose: { model.browser = false }, onAdd: model.add,
                        onTitle: model.title, onDiagnostic: model.diagnose)
        }
    }
}
