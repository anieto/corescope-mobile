import SwiftUI
import UIKit

/// A community source's logo from the registry. Only `icons/<name>.png`
/// paths inside the registry folder are accepted, so a registry entry can
/// never make the app contact another server. Icons bundled as
/// `SourceIcon-<name>` show offline; others load from the registry through
/// the shared URL cache. Without a usable icon, the generic symbol shows.
struct AnalyzerSourceLogo: View {
    let source: AnalyzerSource

    static let registryBaseURL = URL(string: "https://raw.githubusercontent.com/anieto/corescope-mobile/main/CommunitySources/")!

    /// Same rule as Android `sourceIconPath`.
    static func iconPath(_ icon: String?) -> String? {
        guard let path = icon?.trimmingCharacters(in: .whitespaces),
              path.wholeMatch(of: /icons\/[a-z0-9][a-z0-9-]*\.png/) != nil else {
            return nil
        }
        return path
    }

    var body: some View {
        Group {
            if let path = Self.iconPath(source.icon) {
                let name = String(path.dropFirst("icons/".count).dropLast(".png".count))
                if let bundled = UIImage(named: "SourceIcon-\(name)") {
                    logo(Image(uiImage: bundled))
                } else {
                    let url = Self.registryBaseURL.appending(path: path)
                    RegistrySourceImage(url: url) { image in
                        if let image {
                            logo(Image(uiImage: image))
                        } else {
                            symbol
                        }
                    }
                    .id(url)
                }
            } else {
                symbol
            }
        }
        .frame(width: 36, height: 36)
        .accessibilityHidden(true)
    }

    private func logo(_ image: Image) -> some View {
        image
            .resizable()
            .scaledToFill()
            .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
    }

    private var symbol: some View {
        Image(systemName: source.isDefault ? "star.circle.fill" : "antenna.radiowaves.left.and.right.circle.fill")
            .font(.monaspace(.title3))
            .foregroundStyle(source.isDefault ? .yellow : Color.accentColor)
    }
}

private struct RegistrySourceImage<Content: View>: View {
    let url: URL
    @ViewBuilder let content: (UIImage?) -> Content
    @State private var image: UIImage?

    var body: some View {
        content(image)
            .task {
                var request = URLRequest(url: url)
                NodeScopeUserAgent.apply(to: &request)
                guard let (data, response) = try? await URLSession.shared.data(for: request),
                      let status = (response as? HTTPURLResponse)?.statusCode,
                      (200..<300).contains(status), !Task.isCancelled else { return }
                image = UIImage(data: data)
            }
    }
}
