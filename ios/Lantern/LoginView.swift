import Foundation
import SwiftUI
import UIKit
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
    @State private var importError: String?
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
                        HStack {
                            Text("粘贴私钥文本")
                            Spacer()
                            PasteButton(payloadType: String.self) { strings in
                                pasteKey(strings)
                            }
                            .accessibilityLabel("粘贴私钥")
                            .disabled(readTask != nil)
                        }
                        if let importError {
                            Text(importError).font(.footnote).foregroundStyle(.red)
                        }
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
                        Text("可选 .txt、.pem 或无后缀文件，最大 128 KB。若文件变灰，可在本机粘贴完整的 OpenSSH 或 PEM 私钥，含首尾两行。粘贴后请清空剪贴板。")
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
            .sheet(isPresented: $importing) {
                KeyFilePicker { url in
                    importing = false
                    if let url { importKey(url) }
                }
            }
            .alert("请检查登录凭据", isPresented: Binding(
                get: { failure != nil }, set: { if !$0 { failure = nil } }
            )) {
                Button("知道了", role: .cancel) {}
            } message: {
                Text(failure ?? "")
            }
            .onDisappear {
                guard !importing else { return }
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
                    Label(keyName, systemImage: "checkmark.circle.fill")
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
        importError = nil
    }

    private func pasteKey(_ strings: [String]) {
        guard useKey, readTask == nil else { return }
        key = nil
        keyName = ""
        do {
            guard strings.count == 1, let text = strings.first else {
                throw LanternDataError("请一次只粘贴一份完整的 SSH 私钥")
            }
            key = try KeyImport.parse(text)
            keyName = "已粘贴"
            importError = nil
        } catch {
            importError = error.localizedDescription
        }
    }

    private func importKey(_ url: URL) {
        key = nil
        keyName = ""
        importError = nil
        readTask = Task { @MainActor in
            defer { readTask = nil }
            do {
                let bytes = try await Task.detached(priority: .userInitiated) {
                    defer { Self.discardImportCopy(url) }
                    return try KeyImport.read(url)
                }.value
                guard !Task.isCancelled else { return }
                key = bytes
                keyName = url.lastPathComponent
            } catch {
                guard !Task.isCancelled else { return }
                importError = (error as? LanternDataError)?.message ?? "无法读取私钥，请先存到“我的 iPhone”或粘贴完整的私钥文本"
            }
        }
    }

    // Only remove the picker's disposable copy in our sandbox. Never remove
    // an external URL, a symbolic link, or a directory returned by a provider.
    nonisolated private static func discardImportCopy(_ url: URL) {
        let manager = FileManager.default
        guard url.isFileURL,
              let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey]),
              values.isRegularFile == true, values.isSymbolicLink != true else { return }
        var roots = [manager.temporaryDirectory]
        if let documents = manager.urls(for: .documentDirectory, in: .userDomainMask).first {
            roots.append(documents.appendingPathComponent("Inbox", isDirectory: true))
        }
        let path = url.resolvingSymlinksInPath().standardizedFileURL.path
        if roots.contains(where: { path.hasPrefix($0.resolvingSymlinksInPath().standardizedFileURL.path + "/") }) {
            try? manager.removeItem(at: url)
        }
    }
}

/// Import a copy so providers that don't support opening a document in place
/// can still supply a key. Content checks run only after the user picks it.
private struct KeyFilePicker: UIViewControllerRepresentable {
    let completion: (URL?) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(completion) }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker = UIDocumentPickerViewController(
            forOpeningContentTypes: [.item, .data, .text, .plainText], asCopy: true
        )
        picker.allowsMultipleSelection = false
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ controller: UIDocumentPickerViewController, context: Context) {}

    @MainActor
    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        private let completion: (URL?) -> Void

        init(_ completion: @escaping (URL?) -> Void) { self.completion = completion }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            completion(urls.first)
        }

        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
            completion(nil)
        }
    }
}
