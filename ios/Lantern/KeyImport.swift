import Foundation

/// Import text by content, regardless of filename. The SSH engine checks the
/// actual key and passphrase when connecting.
enum KeyImport {
    private static let limit = 128 * 1024
    private static let oversized = LanternDataError("私钥文件不能超过 128 KB")

    static func read(_ url: URL) throws -> Data {
        guard url.isFileURL else { throw LanternDataError("请选择本机可读取的私钥文件") }
        do {
            let manager = FileManager.default
            let attributes = try manager.attributesOfItem(atPath: url.path)
            guard attributes[.type] as? FileAttributeType == .typeRegular else {
                throw LanternDataError("请选择普通文件，不能使用文件夹或符号链接")
            }
            guard manager.isReadableFile(atPath: url.path) else {
                throw LanternDataError("没有读取私钥的权限，请将文件下载到本机后重试")
            }
            let file = try FileHandle(forReadingFrom: url)
            defer { try? file.close() }
            var bytes = Data()
            while let chunk = try file.read(upToCount: limit + 1 - bytes.count), !chunk.isEmpty {
                bytes.append(chunk)
                if bytes.count > limit { throw oversized }
            }
            guard let text = String(data: bytes, encoding: .utf8) else {
                throw LanternDataError("私钥文件需要使用 UTF-8 文本编码")
            }
            return try parse(text)
        } catch let error as LanternDataError {
            throw error
        } catch {
            throw LanternDataError("无法读取私钥，请先在“文件”中下载到本机并检查访问权限")
        }
    }

    static func parse(_ text: String) throws -> Data {
        guard text.utf8.count <= limit else { throw oversized }
        let padding = CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: "\u{FEFF}"))
        let normalized = text.replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .trimmingCharacters(in: padding)
        guard !normalized.isEmpty else { throw LanternDataError("私钥内容为空") }

        let lines = normalized.components(separatedBy: "\n")
        let first = lines[0]
        if first.hasPrefix("PuTTY-User-Key-File-") {
            throw LanternDataError("暂不支持 PuTTY PPK，请先导出为 OpenSSH 私钥")
        }
        if ["ssh-", "ecdsa-", "sk-", "rsa-sha2-"].contains(where: { first.hasPrefix($0) })
            || (first.hasPrefix("----") && first.contains("PUBLIC KEY")) {
            throw LanternDataError("这是公钥（.pub），请选择对应的 SSH 私钥")
        }
        if first == "-----BEGIN ENCRYPTED PRIVATE KEY-----" {
            throw LanternDataError("暂不支持加密的 PKCS#8，请改用 OpenSSH 格式的私钥")
        }
        let kinds = ["OPENSSH PRIVATE KEY", "RSA PRIVATE KEY", "EC PRIVATE KEY", "PRIVATE KEY"]
        guard let kind = kinds.first(where: { first == "-----BEGIN \($0)-----" }) else {
            throw LanternDataError("无法识别私钥，请使用 OpenSSH、RSA、EC 或未加密的 PKCS#8 私钥")
        }
        guard lines.count >= 3, lines.last == "-----END \(kind)-----" else {
            throw LanternDataError("私钥不完整，开头和结尾标记须完整且匹配")
        }

        var body = lines.dropFirst().dropLast()
        // Traditional encrypted RSA/EC PEM files include two headers before the payload.
        if (kind == "RSA PRIVATE KEY" || kind == "EC PRIVATE KEY"),
           body.first?.hasPrefix("Proc-Type:") == true {
            guard body.count >= 4, body.dropFirst().first?.hasPrefix("DEK-Info:") == true,
                  body.dropFirst(2).first == "" else {
                throw LanternDataError("加密 PEM 私钥的文件头不完整")
            }
            body = body.dropFirst(3)
        }
        let payload = body.joined()
        guard !payload.isEmpty, Data(base64Encoded: payload) != nil else {
            throw LanternDataError("私钥正文为空或格式有误，请确认已包含完整的 Base64 内容")
        }
        var data = Data(normalized.utf8)
        if data.count < limit { data.append(0x0A) }
        return data
    }
}
