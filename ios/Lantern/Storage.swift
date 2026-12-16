import CryptoKit
import Foundation
import Security

/// Short synchronous operations. Use a background queue for Keychain and disk I/O.
final class Storage {
    private static let lock = NSLock()
    private let service = (Bundle.main.bundleIdentifier ?? "dev.lantern.browser") + ".ssh-login"

    init() {}

    private func serialized<T>(_ operation: () throws -> T) rethrows -> T {
        Self.lock.lock()
        defer { Self.lock.unlock() }
        return try operation()
    }

    // Credentials never enter either file. Use a marked parent directory so replacing
    // a file atomically cannot accidentally remove its backup exclusion.
    private struct Record<Value: Codable>: Codable {
        let version: Int
        let value: Value
    }

    private func file(_ name: String) throws -> URL {
        let manager = FileManager.default
        do {
            let support = try manager.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                          appropriateFor: nil, create: true)
            var directory = support.appendingPathComponent("Lantern", isDirectory: true)
            try manager.createDirectory(at: directory, withIntermediateDirectories: true,
                                        attributes: [.protectionKey: FileProtectionType.complete])
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try directory.setResourceValues(values)
            return directory.appendingPathComponent(name)
        } catch {
            throw LanternDataError("无法访问本机配置目录，请解锁设备并检查存储空间")
        }
    }

    private func read<Value: Codable>(_ name: String, empty: Value) throws -> Value {
        let url = try file(name)
        do {
            let data = try Data(contentsOf: url)
            let record = try JSONDecoder().decode(Record<Value>.self, from: data)
            guard record.version == 1 else { throw LanternDataError("不支持此配置版本") }
            return record.value
        } catch let error as CocoaError where error.code == .fileReadNoSuchFile {
            return empty
        } catch {
            throw LanternDataError("无法读取本机配置，已保留原文件")
        }
    }

    private func write<Value: Codable>(_ value: Value, to name: String) throws {
        let url = try file(name)
        do {
            let data = try JSONEncoder().encode(Record(version: 1, value: value))
            try data.write(to: url, options: [.atomic, .completeFileProtection])
        } catch {
            throw LanternDataError("无法保存本机配置，请解锁设备并检查存储空间")
        }
    }

    private func validate(_ profiles: [Profile]) throws {
        var ids = Set<UUID>()
        for profile in profiles {
            guard ids.insert(profile.id).inserted else { throw LanternDataError("连接标识重复") }
            try profile.validate()
        }
    }

    private func readProfiles() throws -> [Profile] {
        let profiles = try read("profiles.json", empty: [Profile]())
        try validate(profiles)
        return profiles
    }

    func load() throws -> [Profile] {
        try serialized { try readProfiles() }
    }

    func save(_ profiles: [Profile]) throws {
        try serialized {
            try validate(profiles)
            _ = try readProfiles() // Refuse to replace an unreadable or incompatible profile list.
            try write(profiles, to: "profiles.json")
        }
    }

    private func endpoint(_ p: Profile) throws -> String {
        guard let host = LanternHost.canonical(p.host), (1...65535).contains(p.port) else {
            throw LanternDataError("请检查 SSH 主机和端口")
        }
        return "[\(host)]:\(p.port)"
    }

    private func fingerprintValue(_ value: String) throws -> String {
        guard value.hasPrefix("SHA256:") else { throw LanternDataError("主机指纹格式有误") }
        let suffix = String(value.dropFirst(7))
        let base64 = suffix.hasSuffix("=") ? suffix : suffix + "="
        guard base64.utf8.count == 44, let digest = Data(base64Encoded: base64),
              digest.count == 32, digest.base64EncodedString() == base64 else {
            throw LanternDataError("主机指纹格式有误")
        }
        return "SHA256:" + String(base64.dropLast())
    }

    private func readPins() throws -> [String: String] {
        let pins = try read("known-hosts.json", empty: [String: String]())
        return try pins.mapValues { try fingerprintValue($0) }
    }

    func fingerprint(_ p: Profile) throws -> String? {
        try serialized { try readPins()[endpoint(p)] }
    }

    func trust(_ p: Profile, pin: String) throws {
        try serialized {
            let host = try endpoint(p)
            let value = try fingerprintValue(pin)
            var pins = try readPins()
            if let previous = pins[host] {
                guard previous == value else {
                    throw LanternDataError("SSH 主机指纹已更改，请核实后再重置信任")
                }
                return
            }
            pins[host] = value
            try write(pins, to: "known-hosts.json")
        }
    }

    func resetTrust(_ p: Profile) throws {
        try serialized {
            var pins = try readPins()
            if try pins.removeValue(forKey: endpoint(p)) != nil {
                try write(pins, to: "known-hosts.json")
            }
        }
    }

    // Each login belongs to one profile and SSH identity, independent of display name and sites.
    private func query(_ p: Profile) throws -> [String: Any] {
        let identity = [p.id.uuidString, try endpoint(p), p.username]
        let digest = SHA256.hash(data: try JSONEncoder().encode(identity))
        return [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: Data(digest).base64EncodedString(),
            kSecAttrSynchronizable as String: false
        ]
    }

    private func validate(_ login: Login) throws {
        guard login.secret.utf8.count <= 64 * 1024 else {
            throw LanternDataError("密码或私钥口令不能超过 64 KB")
        }
        if let key = login.key, key.isEmpty || key.count > 128 * 1024 {
            throw LanternDataError("私钥文件不能为空或超过 128 KB")
        }
    }

    func credentials(_ p: Profile) throws -> Login? {
        try serialized {
            var request = try query(p)
            request[kSecMatchLimit as String] = kSecMatchLimitOne
            request[kSecReturnData as String] = true
            var result: CFTypeRef?
            let status = SecItemCopyMatching(request as CFDictionary, &result)
            if status == errSecItemNotFound { return nil }
            guard status == errSecSuccess, let data = result as? Data else {
                throw LanternDataError("无法访问钥匙串，请解锁设备后重试")
            }
            guard let login = try? PropertyListDecoder().decode(Login.self, from: data) else {
                throw LanternDataError("已保存的凭据无法读取，请清除后重新登录")
            }
            try validate(login)
            return login
        }
    }

    func remember(_ login: Login, for p: Profile) throws {
        try serialized {
            try validate(login)
            let request = try query(p)
            let encoder = PropertyListEncoder()
            encoder.outputFormat = .binary
            let changes: [String: Any] = [
                kSecValueData as String: try encoder.encode(login),
                kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly
            ]
            var status = SecItemUpdate(request as CFDictionary, changes as CFDictionary)
            if status == errSecItemNotFound {
                let item = request.merging(changes) { _, new in new }
                status = SecItemAdd(item as CFDictionary, nil)
            }
            guard status == errSecSuccess else {
                throw LanternDataError("无法将登录凭据保存到本机钥匙串，请解锁设备后重试")
            }
        }
    }

    func forget(_ p: Profile) throws {
        try serialized {
            let request = try query(p)
            let status = SecItemDelete(request as CFDictionary)
            guard status == errSecSuccess || status == errSecItemNotFound else {
                throw LanternDataError("未能从钥匙串中清除登录凭据，请解锁设备后重试")
            }
        }
    }
}
