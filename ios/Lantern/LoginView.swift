import Foundation
import SwiftUI
import UniformTypeIdentifiers

@MainActor
struct LoginView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var useKey = false
    @State private var secret = ""
    @State private var key: Data?
    @State private var keyName = ""
    @State private var remember = true
    @State private var importing = false
    @State private var readTask: Task<Void, Never>?
    @State private var failure: String?
    private let profile: Profile
    private let onLogin: (Login, Bool) -> Void

    init(profile: Profile, onLogin: @escaping (Login, Bool) -> Void) {
        self.profile = profile
        self.onLogin = onLogin
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    LabeledContent("主机", value: "\(profile.host) · \(profile.port)")
                    LabeledContent("用户名", value: profile.username)
                } header: {
                    Label(profile.name, systemImage: "server.rack")
                        .textCase(nil)
                }
                Section {
                    Picker("登录方式", selection: $useKey) {
                        Text("密码").tag(false)
                        Text("私钥").tag(true)
                    }
                    .pickerStyle(.segmented)
                    .disabled(readTask != nil)
                    .onChange(of: useKey) { _, _ in clearInput() }
                    if useKey {
                        keyPicker
                        SecureField("私钥口令（可选）", text: $secret)
                            .submitLabel(.go)
                            .onSubmit(connect)
                    } else {
                        SecureField("SSH 密码", text: $secret)
                            .textContentType(.password)
                            .submitLabel(.go)
                            .onSubmit(connect)
                    }
                } header: {
                    Text("登录方式")
                } footer: {
                    if useKey {
                        Text("请选择不超过 128 KB 的 SSH 私钥文件。没有口令时可直接连接。")
                    }
                }
                Section {
                    Toggle(isOn: $remember) {
                        Label("记住登录凭据", systemImage: "lock.shield")
                    }
                } footer: {
                    Text("开启后，登录凭据将保存在本机钥匙串中。下次打开站点可直接连接。")
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("连接 SSH")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("连接", action: connect).disabled(!canConnect)
                }
            }
            .fileImporter(isPresented: $importing, allowedContentTypes: [.data],
                          allowsMultipleSelection: false, onCompletion: importKey)
            .alert("请检查登录凭据", isPresented: Binding(
                get: { failure != nil }, set: { if !$0 { failure = nil } }
            )) {
                Button("知道了", role: .cancel) {}
            } message: {
                Text(failure ?? "")
            }
            .onDisappear {
                readTask?.cancel()
                clearInput()
            }
        }
        .tint(.teal)
    }

    private var keyPicker: some View {
        Button {
            importing = true
        } label: {
            HStack {
                Label(key == nil ? "选择私钥文件" : "更换私钥", systemImage: "key.fill")
                Spacer()
                if readTask != nil {
                    ProgressView()
                } else if key != nil {
                    Text(keyName)
                        .lineLimit(1)
                        .truncationMode(.middle)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .disabled(readTask != nil)
    }

    private var canConnect: Bool {
        readTask == nil && (useKey ? key != nil : !secret.isEmpty)
    }

    private func connect() {
        guard canConnect else { return }
        guard secret.utf8.count <= 64 * 1024 else {
            failure = "密码或私钥口令不能超过 64 KB"
            return
        }
        onLogin(Login(secret: secret, key: useKey ? key : nil), remember)
        dismiss()
    }

    private func clearInput() {
        secret = ""
        key = nil
        keyName = ""
    }

    private func importKey(_ result: Result<[URL], Error>) {
        if case .failure(let error) = result, (error as? CocoaError)?.code == .userCancelled { return }
        guard let url = try? result.get().first else {
            failure = "无法打开所选文件，请重新选择私钥"
            return
        }
        key = nil
        keyName = ""
        readTask = Task { @MainActor in
            defer { readTask = nil }
            do {
                let bytes = try await Task.detached(priority: .userInitiated) {
                    try Self.readKey(url)
                }.value
                guard !Task.isCancelled else { return }
                key = bytes
                keyName = url.lastPathComponent
            } catch {
                guard !Task.isCancelled else { return }
                failure = (error as? LanternDataError)?.message ?? "无法读取私钥文件，请检查文件访问权限"
            }
        }
    }

    nonisolated private static func readKey(_ url: URL) throws -> Data {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        let limit = 128 * 1024
        var bytes = Data()
        while let chunk = try file.read(upToCount: limit + 1 - bytes.count), !chunk.isEmpty {
            bytes.append(chunk)
            if bytes.count > limit { throw LanternDataError("私钥文件不能超过 128 KB") }
        }
        guard !bytes.isEmpty else { throw LanternDataError("所选私钥文件为空") }
        return bytes
    }
}
