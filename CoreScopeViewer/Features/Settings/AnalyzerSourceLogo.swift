import ImageIO
import SwiftUI
import UIKit
import UniformTypeIdentifiers

struct AnalyzerSourceLogo: View {
    let source: AnalyzerSource
    var size: CGFloat = 56
    var standaloneVisibility: Bool? = nil
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @State private var visible = false
    @State private var loaded: (path: String, image: SourceIconImage)?

    static let registryBaseURL = URL(string: "https://raw.githubusercontent.com/anieto/corescope-mobile/main/CommunitySources/")!

    static func iconPath(_ icon: String?, format: String = "png") -> String? {
        guard let path = icon?.trimmingCharacters(in: .whitespaces),
              path.wholeMatch(of: /icons\/[a-z0-9][a-z0-9-]*\.(png|gif|webp)/) != nil,
              path.hasSuffix(".\(format)") else { return nil }
        return path
    }

    static func candidates(for source: AnalyzerSource, dark: Bool, animate: Bool) -> [String] {
        let theme = dark ? "dark" : "light"
        let formats = source.iconAnimation?[theme]
        let animation = animate ? ["webp", "gif"].compactMap { iconPath(formats?[$0], format: $0) } : []
        return animation + [source.iconVariants?[theme], source.icon].compactMap { iconPath($0) }
    }

    var body: some View {
        let paths = Self.candidates(for: source, dark: colorScheme == .dark,
                                    animate: (standaloneVisibility ?? visible) && scenePhase == .active && !reduceMotion)
        Group {
            if let loaded, paths.contains(loaded.path) {
                if loaded.image.frames.count > 1 {
                    TimelineView(.animation(minimumInterval: 1.0 / 30)) { timeline in
                        logo(loaded.image.frame(at: timeline.date.timeIntervalSinceReferenceDate))
                    }
                } else if let frame = loaded.image.frames.first {
                    logo(frame)
                }
            } else {
                Image(systemName: source.isDefault ? "star.circle.fill" : "antenna.radiowaves.left.and.right.circle.fill")
                    .font(.monaspace(.title3))
                    .foregroundStyle(source.isDefault ? .yellow : Color.accentColor)
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: size / 4, style: .continuous))
        .accessibilityHidden(true)
        .onScrollVisibilityChange(threshold: 0.1) { visible = $0 }
        .onDisappear { visible = false; loaded = nil }
        .task(id: paths) {
            // Retain a static presentation while an animation is being prepared.
            for path in paths {
                guard !Task.isCancelled else { return }
                if let image = await SourceIconLoader.shared.load(path), !Task.isCancelled {
                    loaded = (path, image)
                    return
                }
            }
            if !Task.isCancelled { loaded = nil }
        }
    }

    private func logo(_ image: UIImage) -> some View {
        Image(uiImage: image).resizable().scaledToFill().frame(width: size, height: size)
    }
}

final class SourceIconImage: @unchecked Sendable {
    let frames: [UIImage]
    let ends: [Double]
    let cost: Int

    init(frames: [UIImage], ends: [Double] = [], cost: Int = 0) {
        self.frames = frames
        self.ends = ends
        self.cost = cost
    }

    func frame(at time: Double) -> UIImage {
        guard let duration = ends.last, duration > 0 else { return frames[0] }
        let phase = time.truncatingRemainder(dividingBy: duration)
        return frames[ends.firstIndex(where: { phase < $0 }) ?? 0]
    }
}

private final class SourceIconRedirectPolicy: NSObject, URLSessionTaskDelegate, Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

@MainActor
final class SourceIconLoader {
    static let shared = SourceIconLoader()
    nonisolated static let maxBytes = 512 * 1024
    nonisolated static let maxAnimationBytes = 8 * 1024 * 1024
    private let memory = NSCache<NSString, SourceIconImage>()
    private let disk = URLCache(memoryCapacity: 0, diskCapacity: 24 * 1024 * 1024, directory: nil)
    private var inFlight: [String: Task<SourceIconImage?, Never>] = [:]
    private var failed: [String: Date] = [:]
    private let session = URLSession(configuration: .ephemeral, delegate: SourceIconRedirectPolicy(), delegateQueue: nil)

    private init() {
        memory.totalCostLimit = 16 * 1024 * 1024
        memory.countLimit = 64
    }

    func load(_ path: String) async -> SourceIconImage? {
        if let image = memory.object(forKey: path as NSString) { return image }
        if let until = failed[path], until > .now { return nil }
        if let task = inFlight[path] { return await task.value }
        let task = Task { await retrieve(path) }
        inFlight[path] = task
        let image = await task.value
        inFlight[path] = nil
        if let image {
            memory.setObject(image, forKey: path as NSString, cost: image.cost)
        } else {
            if failed.count >= 128 {
                failed = failed.filter { $0.value > .now }
                if failed.count >= 128 { failed.removeAll() }
            }
            failed[path] = Date().addingTimeInterval(60)
        }
        return image
    }

    private func retrieve(_ path: String) async -> SourceIconImage? {
        let filename = String(path.dropFirst("icons/".count))
        let ext = (filename as NSString).pathExtension
        let name = (filename as NSString).deletingPathExtension
        if ext == "png", let image = UIImage(named: "SourceIcon-\(name)") {
            return SourceIconImage(frames: [image], cost: Int(image.size.width * image.size.height * image.scale * image.scale * 4))
        }
        if let url = Bundle.main.url(forResource: name, withExtension: ext, subdirectory: "icons"),
           let image = await Task.detached(priority: .utility, operation: {
               guard let handle = try? FileHandle(forReadingFrom: url) else { return nil as SourceIconImage? }
               defer { try? handle.close() }
               guard let data = try? handle.read(upToCount: Self.maxBytes + 1) else { return nil }
               return Self.decode(data, ext: ext)
           }).value {
            return image
        }
        var request = URLRequest(url: AnalyzerSourceLogo.registryBaseURL.appending(path: path),
                                 cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 15)
        NodeScopeUserAgent.apply(to: &request)
        if let cached = disk.cachedResponse(for: request) {
            if let image = await decodeOffMain(cached.data, ext: ext) { return image }
            disk.removeCachedResponse(for: request)
        }
        guard let (bytes, response) = try? await session.bytes(for: request),
              let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode),
              response.expectedContentLength <= Self.maxBytes else { return nil }
        do {
            var data = Data()
            for try await byte in bytes {
                guard data.count < Self.maxBytes else { return nil }
                data.append(byte)
            }
            guard let image = await decodeOffMain(data, ext: ext) else { return nil }
            disk.storeCachedResponse(CachedURLResponse(response: response, data: data), for: request)
            return image
        } catch { return nil }
    }

    private func decodeOffMain(_ data: Data, ext: String) async -> SourceIconImage? {
        await Task.detached(priority: .utility) { Self.decode(data, ext: ext) }.value
    }

    nonisolated static func decode(_ data: Data, ext: String) -> SourceIconImage? {
        let expected: UTType = ext == "gif" ? .gif : ext == "webp" ? .webP : .png
        guard !data.isEmpty, data.count <= maxBytes,
              let source = CGImageSourceCreateWithData(data as CFData, nil),
              CGImageSourceGetType(source) as String? == expected.identifier else { return nil }
        let count = CGImageSourceGetCount(source)
        let animated = ext != "png"
        guard animated ? (2...120).contains(count) : count == 1 else { return nil }
        let dimension = animated ? 256 : 1024
        let keys: (CFString, CFString, CFString) = ext == "webp"
            ? (kCGImagePropertyWebPDictionary, kCGImagePropertyWebPUnclampedDelayTime, kCGImagePropertyWebPDelayTime)
            : (kCGImagePropertyGIFDictionary, kCGImagePropertyGIFUnclampedDelayTime, kCGImagePropertyGIFDelayTime)
        var frames: [UIImage] = []
        var ends: [Double] = []
        var elapsed = 0.0
        var budget = 0
        var cost = 0
        for index in 0..<count {
            guard let properties = CGImageSourceCopyPropertiesAtIndex(source, index, nil) as? [CFString: Any],
                  let w = properties[kCGImagePropertyPixelWidth] as? Int,
                  let h = properties[kCGImagePropertyPixelHeight] as? Int,
                  (1...dimension).contains(w), (1...dimension).contains(h) else { return nil }
            budget += w * h * 4
            guard !animated || budget <= maxAnimationBytes else { return nil }
            let options = [kCGImageSourceCreateThumbnailFromImageAlways: true,
                           kCGImageSourceThumbnailMaxPixelSize: 132,
                           kCGImageSourceShouldCacheImmediately: true] as CFDictionary
            guard let frame = CGImageSourceCreateThumbnailAtIndex(source, index, options) else { return nil }
            cost += frame.bytesPerRow * frame.height
            guard !animated || cost <= maxAnimationBytes else { return nil }
            frames.append(UIImage(cgImage: frame))
            let animation = properties[keys.0] as? [CFString: Any]
            let delay = animation?[keys.1] as? Double ?? animation?[keys.2] as? Double ?? 0.1
            elapsed += delay.isFinite ? min(max(delay, 1.0 / 30), 5) : 0.1
            ends.append(elapsed)
        }
        return SourceIconImage(frames: frames, ends: ends, cost: cost)
    }
}
