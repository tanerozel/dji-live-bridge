import SwiftUI

/**
 * The stream key screen for one platform. The key stays masked unless the user shows it, and the
 * screen is covered in the app switcher. Screen recording is allowed (needed for store review videos).
 */
struct ProfileEditorView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var palette
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.openURL) private var openURL
    let request: ProfileEditorRequest
    /// For Instagram, YouTube and Facebook: switch to the connection the app prepares itself.
    var onAutomatic: (() -> Void)?

    @State private var serverUrl: String
    @State private var streamKey = ""
    @State private var keyVisible = false
    /// The address stays folded away while it is the platform's published default.
    @State private var serverExpanded: Bool
    @State private var serverTouched = false
    @State private var keyTouched = false
    @State private var editorError: UiText?
    @State private var showDiscard = false
    @State private var showDelete = false
    /// Waiting for the user to approve on Twitch's page.
    @State private var twitchTask: Task<Void, Never>?
    /// The code Twitch handed out, for entering on twitch.tv/activate anywhere.
    @State private var twitchCode: TwitchDeviceCode?
    @FocusState private var focus: Field?

    private enum Field { case server, key }

    init(request: ProfileEditorRequest, onAutomatic: (() -> Void)? = nil) {
        self.request = request
        self.onAutomatic = onAutomatic
        let initial = request.profile?.serverUrl ?? request.kind.defaultServerUrl ?? ""
        _serverUrl = State(initialValue: initial)
        _serverExpanded = State(initialValue: request.kind.defaultServerUrl.map { !sameServerUrl(initial, $0) } ?? true)
    }

    private var initialServerUrl: String { request.profile?.serverUrl ?? request.kind.defaultServerUrl ?? "" }

    private var serverError: String? {
        do {
            _ = try validateServerUrl(serverUrl)
            return nil
        } catch {
            return (error as? DestinationProfileError)?.text.resolve()
        }
    }

    private var keyError: String? {
        if streamKey.isEmpty { return request.profile == nil ? tr("key_paste_prompt") : nil }
        do {
            try validateStreamKey(streamKey)
            return nil
        } catch {
            return (error as? DestinationProfileError)?.text.resolve()
        }
    }

    private var hasChanges: Bool { !streamKey.isEmpty || !sameServerUrl(serverUrl, initialServerUrl) }

    var body: some View {
        let kind = request.kind
        VStack(spacing: 0) {
            HStack {
                Button(action: requestDismiss) {
                    Image(systemName: "xmark").font(.body.weight(.semibold)).foregroundStyle(palette.muted).frame(width: 44, height: 44)
                }
                .accessibilityLabel(tr("close"))
                Spacer()
            }
            .padding(.horizontal, 4)
            ScrollView {
                VStack(spacing: 16) {
                    PlatformTile(kind: kind, size: 64)
                    VStack(spacing: 6) {
                        Text(kind.displayName).font(.title2.weight(.semibold)).accessibilityAddTraits(.isHeader)
                        Text(tr(kind.keyHelpKey)).font(.subheadline).foregroundStyle(palette.muted).multilineTextAlignment(.center)
                    }
                    if kind == .twitch && twitchConfigured, let account = request.profile?.twitch, twitchTask == nil {
                        twitchAccountCard(account)
                    } else if kind == .twitch && twitchConfigured {
                        // Twitch hands the app the key itself once the user approves; pasting stays possible.
                        BridgeCard(spacing: 12) {
                            Text(tr(twitchTask == nil ? "twitch_connection_help" : "twitch_connect_waiting"))
                                .font(.subheadline).foregroundStyle(palette.muted)
                            if twitchTask != nil {
                                if let twitchCode, !twitchCode.userCode.isEmpty {
                                    Text(tr("twitch_code_hint")).font(.footnote).foregroundStyle(palette.muted)
                                    Text(twitchCode.userCode)
                                        .font(.title.monospaced().weight(.semibold))
                                        .textSelection(.enabled)
                                        .frame(maxWidth: .infinity)
                                        .environment(\.layoutDirection, .leftToRight)
                                    Button(tr("twitch_open_browser")) { openURL(twitchCode.verificationUri) }
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(palette.link)
                                }
                                HStack {
                                    ProgressView()
                                    Spacer()
                                    Button(tr("cancel")) { twitchTask?.cancel() }
                                }
                            } else {
                                ConnectButton(kind: .twitch, title: tr("twitch_connect")) { connectTwitchAccount() }
                            }
                        }
                    }
                    if serverExpanded {
                        FieldBox(label: tr("server_address"), error: serverTouched ? serverError : nil) {
                            TextField(kind.serverPlaceholder, text: $serverUrl)
                                .keyboardType(.URL)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .focused($focus, equals: .server)
                                .submitLabel(.next)
                                .onSubmit { focus = .key }
                                .onChange(of: serverUrl) { serverTouched = true; editorError = nil }
                        }
                    }
                    FieldBox(
                        label: tr(request.profile == nil ? "stream_key" : "stream_key_new"),
                        error: keyTouched ? keyError : nil,
                        supporting: tr(request.profile == nil ? "stream_key_stored_encrypted" : "stream_key_kept")
                    ) {
                        HStack {
                            Group {
                                let placeholder = tr(request.profile == nil ? "stream_key_paste_here" : "stream_key_keep_hint")
                                if keyVisible {
                                    TextField(placeholder, text: $streamKey)
                                } else {
                                    SecureField(placeholder, text: $streamKey)
                                }
                            }
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .textContentType(.password)
                            .focused($focus, equals: .key)
                            .submitLabel(.done)
                            .onSubmit(save)
                            .onChange(of: streamKey) { keyTouched = true; editorError = nil }
                            Button { keyVisible.toggle() } label: {
                                Image(systemName: keyVisible ? "eye.slash" : "eye").foregroundStyle(palette.muted)
                            }
                            .accessibilityLabel(tr(keyVisible ? "key_hide" : "key_show"))
                        }
                    }
                    if !serverExpanded {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(tr("server_address")).font(.caption).foregroundStyle(palette.muted)
                                Text(serverUrl).font(.caption.monospaced()).foregroundStyle(palette.muted)
                                    .environment(\.layoutDirection, .leftToRight)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            Button(tr("change")) { serverExpanded = true; focus = .server }
                        }
                    }
                    if let editorError { AlertBanner(title: tr("save_failed"), message: editorError.resolve()) }
                    if let onAutomatic {
                        Button(tr(connectKey(kind))) { clearAndKeepOpen(); onAutomatic() }
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(palette.link)
                    }
                    if request.profile != nil {
                        Button(role: .destructive) { showDelete = true } label: {
                            Label(tr("delete_platform"), systemImage: "trash").foregroundStyle(palette.dangerText)
                        }
                    }
                }
                .frame(maxWidth: 560)
                .padding(.horizontal, 20)
                .frame(maxWidth: .infinity)
            }
            .scrollDismissesKeyboard(.interactively)
            PrimaryButton(title: tr("save"), enabled: request.profile == nil || hasChanges, action: save)
                .frame(maxWidth: 560)
                .padding(.horizontal, 20)
                .padding(.vertical, 12)
        }
        .foregroundStyle(palette.text)
        .background(palette.background.ignoresSafeArea())
        .overlay { if scenePhase != .active { privacyCover } }
        .interactiveDismissDisabled(hasChanges)
        .onAppear {
            // Most visits are only for a key, so the keyboard opens straight on it. Platforms
            // without a published address start on the address instead. Twitch starts on its
            // Connect button.
            if kind == .twitch && twitchConfigured { return }
            focus = kind.defaultServerUrl == nil && serverUrl.isEmpty ? .server : .key
        }
        .onDisappear { twitchTask?.cancel() }
        .alert(tr("discard_title"), isPresented: $showDiscard) {
            Button(tr("delete"), role: .destructive) { clearAndClose() }
            Button(tr("go_back"), role: .cancel) {}
        } message: {
            Text(tr("discard_message"))
        }
        .alert(tr("delete_platform_title", kind.displayName), isPresented: $showDelete) {
            Button(tr("delete"), role: .destructive) {
                if let profile = request.profile { editorError = model.deleteProfile(profile) }
            }
            Button(tr("cancel"), role: .cancel) {}
        } message: {
            Text(tr("delete_platform_message"))
        }
    }

    private var privacyCover: some View {
        palette.background.ignoresSafeArea().overlay(PlatformTile(kind: request.kind, size: 64))
    }

    private func requestDismiss() {
        focus = nil
        if hasChanges { showDiscard = true } else { clearAndClose() }
    }

    private func connectKey(_ kind: DestinationKind) -> String {
        switch kind {
        case .youtube: "youtube_connect"
        case .facebook: "facebook_connect"
        default: "instagram_connect"
        }
    }

    /// The connected Twitch channel, with a way to connect another one.
    private func twitchAccountCard(_ account: TwitchConnection) -> some View {
        BridgeCard(padding: EdgeInsets(top: 12, leading: 16, bottom: 12, trailing: 8)) {
            HStack(spacing: 12) {
                Text(account.displayName.first.map { String($0).uppercased() } ?? "")
                    .font(.headline)
                    .foregroundStyle(palette.onAccentSoft)
                    .frame(width: 40, height: 40)
                    .background(palette.accentSoft, in: Circle())
                VStack(alignment: .leading, spacing: 2) {
                    Text(account.displayName).font(.subheadline.weight(.semibold)).lineLimit(1)
                    Text("twitch.tv/\(account.login)").font(.footnote).foregroundStyle(palette.muted).lineLimit(1)
                        .environment(\.layoutDirection, .leftToRight)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Button { connectTwitchAccount() } label: { Image(systemName: "arrow.left.arrow.right") }
                    .font(.body.weight(.semibold)).foregroundStyle(palette.text)
                    .frame(width: 44, height: 44).overlay(Circle().strokeBorder(palette.border, lineWidth: 1))
                    .accessibilityLabel(tr("change"))
            }
        }
    }

    private func connectTwitchAccount() {
        focus = nil
        editorError = nil
        twitchTask?.cancel()
        twitchTask = Task {
            defer {
                twitchTask = nil
                twitchCode = nil
            }
            do {
                let result = try await TwitchActivation().run { twitchCode = $0 }
                editorError = model.saveProfile(request, serverUrl: serverUrl, streamKey: result.key, twitch: result.connection)
            } catch is CancellationError {
            } catch let error as TwitchError {
                editorError = error.text
            } catch {
                editorError = TwitchError().text
            }
        }
    }

    private func clearAndKeepOpen() {
        streamKey = ""
        keyVisible = false
        focus = nil
    }

    private func clearAndClose() {
        streamKey = ""
        keyVisible = false
        model.editor = nil
    }

    private func save() {
        focus = nil
        serverTouched = true
        keyTouched = true
        if serverError != nil { serverExpanded = true }
        guard serverError == nil, keyError == nil else { return }
        // A key pasted by hand may belong to another channel; keeping the key keeps the channel.
        editorError = model.saveProfile(request, serverUrl: serverUrl, streamKey: streamKey,
                                        twitch: streamKey.isEmpty ? request.profile?.twitch : nil)
        if editorError == nil {
            streamKey = ""
            keyVisible = false
        }
    }
}

/// A labeled text field in the theme's colors, with its error or a note under it.
struct FieldBox<Field: View>: View {
    let label: String
    var error: String?
    var supporting: String?
    @ViewBuilder let field: Field
    @Environment(\.palette) private var palette

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(label).font(.caption.weight(.semibold)).foregroundStyle(error == nil ? palette.muted : palette.dangerText)
            field
                .environment(\.layoutDirection, .leftToRight)
                .padding(.horizontal, 12)
                .frame(minHeight: 50)
                .background(palette.field, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .strokeBorder(error == nil ? palette.border : palette.dangerText, lineWidth: 1))
            if let note = error ?? supporting {
                Text(note).font(.caption).foregroundStyle(error == nil ? palette.muted : palette.dangerText)
            }
        }
    }
}
