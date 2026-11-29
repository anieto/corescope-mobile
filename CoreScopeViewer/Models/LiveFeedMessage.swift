import Foundation

/// WebSocket message envelope: { "type": "packet" | "message" | "heartbeat", "data": {...} }
/// "packet" and "message" share the same `data` shape. "heartbeat" carries
/// no `data` field at all — the server writes `{"type":"heartbeat"}` on
/// every ping tick (websocket.go's `wsHeartbeat`, added upstream so
/// public/app.js can detect a silent connection and reconnect) — so `data`
/// must stay Optional. LiveFeedService skips inserting heartbeat envelopes
/// into the feed; `id` falls back to -1 for that case since it's never
/// actually used for a heartbeat.
///
/// The published docs/api-spec.md documents this field as `observer`
/// (described as "observer_id"), but the server actually sends the key
/// literally named `observer_id` — decoding `observer` against real traffic
/// silently produced nil every time. Verified directly against the live
/// feed's raw JSON rather than trusting the docs a second time.
struct LiveEnvelope: Codable, Sendable, Identifiable {
    let type: String
    let data: LivePacketData?
    let receivedAt: Date

    var id: Int { data?.id ?? -1 }

    init(type: String, data: LivePacketData?, receivedAt: Date = .now) {
        self.type = type
        self.data = data
        self.receivedAt = receivedAt
    }

    enum CodingKeys: String, CodingKey {
        case type, data
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        type = try container.decode(String.self, forKey: .type)
        data = try container.decodeIfPresent(LivePacketData.self, forKey: .data)
        receivedAt = .now
    }

    func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(type, forKey: .type)
        try container.encodeIfPresent(data, forKey: .data)
    }
}

struct LivePacketData: Codable, Sendable {
    let id: Int
    let raw: String?
    let decoded: LiveDecoded?
    let snr: Double?
    let rssi: Double?
    let hash: String?
    let observerId: String?
    let observerName: String?
    let pathJson: String?
    let observationCount: Int?
    /// Full lowercase pubkeys aligned 1:1 with `decoded.path.hops`, already
    /// disambiguated server-side — undocumented in api-spec.md but present
    /// on every live packet with a non-empty hop path (confirmed against
    /// raw WS traffic). A `nil` entry means the server itself couldn't
    /// resolve that hop. This is what CoreScope's own frontend prefers
    /// (`hop-resolver.js`'s `resolveFromServer`) over re-deriving it from
    /// hex prefixes, which collide unpredictably once there are more than a
    /// couple hundred nodes.
    let resolvedPath: [String?]?
    /// CoreScope sends the route type at the top level of the frame, not in `decoded.header`:
    /// 0 and 1 are flood, 2 and 3 direct (how a zero-hop advert travels).
    var routeType: Int? = nil
    var payloadType: Int? = nil
    var decodedJSON: String? = nil
    var rawHex: String? = nil

    var channelPayloadType: Int? { payloadType ?? decoded?.header?.payloadType }

    var channelPayload: LivePayload? {
        if let payload = decoded?.payload { return payload }
        return decodedJSON.flatMap { try? JSONDecoder().decode(LivePayload.self, from: Data($0.utf8)) }
    }

    var isIdentifiableChannelPacket: Bool {
        [hash, raw, rawHex, observerId, observerName].contains { $0?.isEmpty == false }
    }

    enum CodingKeys: String, CodingKey {
        case id, raw, decoded, snr, rssi, hash
        case payloadType = "payload_type"
        case decodedJSON = "decoded_json"
        case rawHex = "raw_hex"
        case routeType = "route_type"
        case observerId = "observer_id"
        case observerName = "observer_name"
        case pathJson = "path_json"
        case observationCount = "observation_count"
        case resolvedPath = "resolved_path"
    }
}

struct LiveDecoded: Codable, Sendable {
    let header: LiveHeader?
    let path: LivePath?
    let payload: LivePayload?
}

struct LivePayload: Codable, Sendable {
    let text: String?
    let name: String?
    let channel: String?
    let publicKey: String?
    let channelHash: Int?

    enum CodingKeys: String, CodingKey {
        case text, name, channel, channelHash
        case publicKey = "pubKey"
    }

    init(from decoder: Decoder) throws {
        let fields = try decoder.container(keyedBy: CodingKeys.self)
        text = try fields.decodeIfPresent(String.self, forKey: .text)
        name = try fields.decodeIfPresent(String.self, forKey: .name)
        channel = try fields.decodeIfPresent(String.self, forKey: .channel)
        publicKey = try fields.decodeIfPresent(String.self, forKey: .publicKey)
        let hash = (try? fields.decode(Int.self, forKey: .channelHash))
            ?? (try? fields.decode(String.self, forKey: .channelHash)).flatMap { Int($0) ?? Int($0, radix: 16) }
        channelHash = hash.flatMap { (0...255).contains($0) ? $0 : nil }
    }
}

struct LiveHeader: Codable, Sendable {
    let routeType: Int?
    let payloadType: Int?
    let payloadVersion: Int?
    private let rawPayloadTypeName: String?

    var payloadTypeName: String {
        if let rawPayloadTypeName { return rawPayloadTypeName }
        if let payloadType { return PayloadType.name(for: payloadType) }
        return "UNKNOWN"
    }

    enum CodingKeys: String, CodingKey {
        case routeType, payloadType, payloadVersion
        case rawPayloadTypeName = "payloadTypeName"
    }

    init(routeType: Int? = nil, payloadType: Int? = nil, payloadVersion: Int? = nil, payloadTypeName: String? = nil) {
        self.routeType = routeType
        self.payloadType = payloadType
        self.payloadVersion = payloadVersion
        self.rawPayloadTypeName = payloadTypeName
    }
}

struct LivePath: Codable, Sendable {
    let hops: [String]?
}

/// A channel screen's local visibility and packet deduplication state.
struct ChannelConversationLiveRefresh {
    private(set) var isVisible = false
    private var history = ChannelPacketHistory()

    mutating func setVisible(_ visible: Bool) {
        isVisible = visible
    }

    mutating func resetHistory(covering hash: String?) {
        history = ChannelPacketHistory()
        _ = history.insert(hash)
    }

    mutating func receive(hash: String?, deduplicate: Bool = true) -> Bool {
        isVisible && (!deduplicate || history.insert(hash))
    }
}

extension LiveEnvelope {
    func matchesCoreScopeChannel(name: String, channelHash: Int?, earlier: ArraySlice<LiveEnvelope> = []) -> Bool {
        guard let data else { return false }
        var type = data.channelPayloadType
        var payload = data.channelPayload
        if type == nil || (type == PayloadType.grpTxt.rawValue && payload == nil),
           let hash = data.hash, !hash.isEmpty,
           let prior = earlier.lazy.compactMap(\.data).first(where: {
               $0.hash == hash && $0.channelPayloadType != nil &&
                   ($0.channelPayloadType != PayloadType.grpTxt.rawValue || $0.channelPayload != nil)
           }) {
            type = type ?? prior.channelPayloadType
            payload = payload ?? prior.channelPayload
        }
        guard let type else { return !data.isIdentifiableChannelPacket }
        guard type == PayloadType.grpTxt.rawValue else { return false }
        guard payload != nil || !data.isIdentifiableChannelPacket else { return false }
        if let channel = payload?.channel, !channel.isEmpty { return channel == name }
        return channelHash.map { $0 == payload?.channelHash } ?? true
    }

    static func latestCoreScopeChannelEvent(in events: [LiveEnvelope], name: String, channelHash: Int?) -> LiveEnvelope? {
        // The feed stores newest first. Only consult earlier frames for an observation's hash.
        for index in events.indices {
            let event = events[index]
            if event.matchesCoreScopeChannel(name: name, channelHash: channelHash, earlier: events[(index + 1)...]) {
                return event
            }
        }
        return nil
    }
}
