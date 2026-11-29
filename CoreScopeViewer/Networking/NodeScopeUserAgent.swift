import Foundation

enum NodeScopeUserAgent {
    static let value: String = {
        let product = "NodeScope-iOS"
        guard let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String,
              !version.isEmpty else { return product }
        return "\(product)/\(version)"
    }()

    private static let field = "User-Agent"

    static func apply(to configuration: URLSessionConfiguration) {
        var headers = configuration.httpAdditionalHeaders ?? [:]
        for key in headers.keys {
            if let name = key as? String, name.caseInsensitiveCompare(field) == .orderedSame {
                headers.removeValue(forKey: key)
            }
        }
        headers[field] = value
        configuration.httpAdditionalHeaders = headers
    }

    static func apply(to request: inout URLRequest) {
        request.setValue(value, forHTTPHeaderField: field)
    }
}
