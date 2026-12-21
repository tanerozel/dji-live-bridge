import SwiftUI

/// Where YouTube and Instagram keep profile pictures; nothing else is ever loaded.
private let avatarHosts = ["ggpht.com", "googleusercontent.com", "cdninstagram.com", "fbcdn.net"]
private let avatarMaxBytes = 512 * 1024
private let avatarColors: [Color] = [0xE4572E, 0x2E86AB, 0x8E44AD, 0x1E8E5A, 0xC2185B, 0xB7791F, 0x3F51B5, 0x00838F].map { Color(hex: $0) }

/// A viewer's picture address, or nil when it is not an https address of a platform's own servers.
func commentAvatarURL(_ value: String?) -> URL? {
    guard let value, value.count <= 2_000, let url = URL(string: value), url.scheme == "https", url.user == nil,
          let host = url.host()?.lowercased(), avatarHosts.contains(where: { host == $0 || host.hasSuffix(".\($0)") }) else { return nil }
    return url
}

/// The letter on a viewer's circle when there is no picture; "@name" gives N.
func commentInitial(_ name: String?) -> String? {
    name?.first { $0.isLetter || $0.isNumber }?.uppercased()
}

/// Pictures of recent commenters, in memory only: AsyncImage would write them to the disk cache.
@MainActor
private enum AvatarLoader {
    static let cache: NSCache<NSURL, UIImage> = {
        let cache = NSCache<NSURL, UIImage>()
        cache.countLimit = 60
        return cache
    }()

    static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.httpCookieStorage = nil
        config.timeoutIntervalForRequest = 10
        return URLSession(configuration: config)
    }()

    static func load(_ url: URL) async -> UIImage? {
        if let cached = cache.object(forKey: url as NSURL) { return cached }
        guard let (data, response) = try? await session.data(from: url), (response as? HTTPURLResponse)?.statusCode == 200,
              data.count <= avatarMaxBytes,
              let image = await UIImage(data: data)?.byPreparingThumbnail(ofSize: CGSize(width: 128, height: 128)) else { return nil }
        cache.setObject(image, forKey: url as NSURL)
        return image
    }
}

/// The viewer's picture, or a coloured circle with their initial until it loads or if there is none.
struct CommentAvatar: View {
    let comment: LiveComment
    @State private var picture: UIImage?

    var body: some View {
        // The same viewer always gets the same colour.
        let sum = (comment.name ?? "").unicodeScalars.reduce(0) { $0 + Int($1.value) }
        ZStack {
            avatarColors[sum % avatarColors.count]
            if let picture {
                Image(uiImage: picture).resizable().scaledToFill()
            } else if let initial = commentInitial(comment.name) {
                Text(initial).font(.system(size: 15, weight: .bold)).foregroundStyle(.white)
            } else {
                Image(systemName: "person.fill").font(.system(size: 15)).foregroundStyle(.white)
            }
        }
        .frame(width: 34, height: 34)
        .clipShape(Circle())
        .accessibilityHidden(true)
        .task(id: comment.avatar) {
            guard let url = comment.avatar else { return }
            picture = await AvatarLoader.load(url)
        }
    }
}
