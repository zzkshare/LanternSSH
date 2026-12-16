import Foundation

struct TunnelRequest: Encodable {
    var op: String
    var profile: Profile? = nil
    var pin: String? = nil
    var login: Login? = nil
    var site: Site? = nil
}

struct TunnelReply: Decodable {
    let error: String?
    let diagnostic: String?
    let fingerprint: String?
    let proxyPort: Int?
    let ports: [Int]?
    let alive: Bool
}

// Run blocking SSH work outside SwiftUI's main actor and order all operations
// on the single native session, including disconnect and reconnection.
final class Tunnel {
    private let queue = DispatchQueue(label: "dev.lantern.ssh", qos: .userInitiated)

    func send(_ request: TunnelRequest) async throws -> TunnelReply {
        try await withCheckedThrowingContinuation { continuation in
            queue.async {
                do {
                    let data = try JSONEncoder().encode(request)
                    let json = String(decoding: data, as: UTF8.self)
                    guard let result = json.withCString({ LanternCall($0) }) else {
                        throw LanternDataError("无法获取隧道状态")
                    }
                    defer { free(result) }
                    let reply = try JSONDecoder().decode(TunnelReply.self, from: Data(String(cString: result).utf8))
                    if let error = reply.error { throw LanternDataError(error) }
                    continuation.resume(returning: reply)
                } catch {
                    continuation.resume(throwing: error)
                }
            }
        }
    }
}
