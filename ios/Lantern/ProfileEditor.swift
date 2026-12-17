import SwiftUI
import UIKit

@MainActor
struct ProfileEditor: View {
    @Environment(\.dismiss) private var dismiss
    @State private var profile: Profile
    @State private var sshPort: String
    @State private var sites: [SiteDraft]
    @State private var failure: String?
    private let isNew: Bool
    private let onSave: (Profile) throws -> Void

    init(profile: Profile, onSave: @escaping (Profile) throws -> Void) {
        _profile = State(initialValue: profile)
        _sshPort = State(initialValue: String(profile.port))
        _sites = State(initialValue: profile.sites.map(SiteDraft.init))
        isNew = profile.name.isEmpty && profile.host.isEmpty
        self.onSave = onSave
    }

    // Keep raw port text while editing. Invalid pasted values must not silently
    // fall back to the previous numeric value when the user taps Save.
    private struct SiteDraft: Identifiable {
        var site: Site
        var port: String
        var localPort: String
        var id: UUID { site.id }

        init(_ site: Site) {
            self.site = site
            port = String(site.port)
            localPort = site.localPort == 0 ? "" : String(site.localPort)
        }
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    field("连接名称", $profile.name, hint: "例如 开发环境")
                    field("主机", $profile.host, hint: "IP 地址或域名", keyboard: .URL)
                    field("SSH 端口", $sshPort, hint: "22", keyboard: .numberPad)
                    field("用户名", $profile.username, hint: "SSH 用户名")
                } header: {
                    Label("SSH 服务器", systemImage: "server.rack")
                } footer: {
                    Text("连接时再选择密码或私钥。请填写 SSH 服务器可以访问的内网站点。")
                }

                ForEach($sites) { draft in
                    siteSection(draft)
                }

                Button {
                    withAnimation { sites.append(SiteDraft(Site())) }
                } label: {
                    Label("添加站点", systemImage: "plus.circle.fill")
                        .frame(maxWidth: .infinity)
                }

                Section {
                    Toggle("Chrome 兼容模式", isOn: $profile.usesChromeCompatibility)
                } header: {
                    Label("内置浏览器", systemImage: "safari")
                } footer: {
                    Text("此连接使用 Chrome iOS 标识，并兼容本机管理页的同源请求。关闭后恢复系统 WebKit 默认行为。")
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle(isNew ? "新建连接" : "编辑连接")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存", action: save)
                }
            }
            .alert("无法保存连接", isPresented: Binding(
                get: { failure != nil }, set: { if !$0 { failure = nil } }
            )) {
                Button("知道了", role: .cancel) {}
            } message: {
                Text(failure ?? "")
            }
        }
        .tint(.teal)
    }

    private func field(_ label: String, _ text: Binding<String>, hint: String,
                       keyboard: UIKeyboardType = .default) -> some View {
        LabeledContent {
            TextField(hint, text: text)
                .multilineTextAlignment(.trailing)
                .keyboardType(keyboard)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .accessibilityLabel(Text(label))
        } label: {
            Text(label)
        }
    }

    private func siteSection(_ draft: Binding<SiteDraft>) -> some View {
        let id = draft.wrappedValue.id
        let number = (sites.firstIndex { $0.id == id } ?? 0) + 1
        return Section {
            field("站点名称", draft.site.name, hint: "留空使用网页标题")
            Picker("网页协议", selection: draft.site.https) {
                Text("HTTP").tag(false)
                Text("HTTPS").tag(true)
            }
            .pickerStyle(.segmented)
            .onChange(of: draft.wrappedValue.site.https) { previous, enabled in
                if draft.wrappedValue.port == (previous ? "443" : "80") {
                    draft.wrappedValue.port = enabled ? "443" : "80"
                }
            }
            field("目标主机", draft.site.host, hint: "127.0.0.1", keyboard: .URL)
            field("目标端口", draft.port, hint: draft.wrappedValue.site.https ? "443" : "80",
                  keyboard: .numberPad)
            field("网页路径", draft.site.path, hint: "/", keyboard: .URL)
            field("本地端口", draft.localPort, hint: "自动分配", keyboard: .numberPad)
        } header: {
            HStack {
                Label("站点 \(number)", systemImage: "globe")
                Spacer()
                if sites.count > 1 {
                    Button(role: .destructive) {
                        withAnimation { sites.removeAll { $0.id == id } }
                    } label: {
                        Label("移除", systemImage: "minus.circle")
                    }
                    .accessibilityLabel("移除站点 \(number)")
                }
            }
        } footer: {
            Text("名称留空时，首次打开后使用网页标题。本地端口留空或填 0 自动分配。")
        }
    }

    private func port(_ text: String, label: String, fallback: Int, local: Bool = false) throws -> Int {
        let digits = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if digits.isEmpty { return fallback }
        guard digits.utf8.allSatisfy({ (48...57).contains($0) }), let value = Int(digits),
              (local ? (value == 0 || (1024...65535).contains(value)) : (1...65535).contains(value)) else {
            let range = local ? "1024 至 65535，或填 0 自动分配" : "1 至 65535"
            throw LanternDataError("\(label)应为 \(range)")
        }
        return value
    }

    private func save() {
        func trim(_ text: String) -> String { text.trimmingCharacters(in: .whitespacesAndNewlines) }
        func host(_ text: String) -> String { LanternHost.canonical(trim(text)) ?? trim(text) }

        do {
            var updated = profile
            updated.name = trim(profile.name)
            updated.host = host(profile.host)
            updated.username = trim(profile.username)
            updated.port = try port(sshPort, label: "SSH 端口", fallback: 22)
            updated.sites = try sites.enumerated().map { index, draft in
                var site = draft.site
                site.name = trim(site.name)
                site.host = trim(site.host).isEmpty ? "127.0.0.1" : host(site.host)
                site.path = trim(site.path).isEmpty ? "/" : trim(site.path)
                site.port = try port(draft.port, label: "站点 \(index + 1) 的目标端口",
                                     fallback: site.https ? 443 : 80)
                site.localPort = try port(draft.localPort, label: "站点 \(index + 1) 的本地端口",
                                          fallback: 0, local: true)
                return site
            }
            try updated.validate()
            try onSave(updated)
            dismiss()
        } catch {
            failure = error.localizedDescription
        }
    }
}
