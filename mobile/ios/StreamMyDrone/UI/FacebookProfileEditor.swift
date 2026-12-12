import SwiftUI

struct FacebookProfileEditor: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var palette
    let request: ProfileEditorRequest
    let onManual: () -> Void
    @State private var user: FacebookUser?
    @State private var pages: [FacebookPage]
    @State private var targetId: String
    /// Only a fallback for the first broadcast's title: Go live asks for the title every time.
    private let title: String
    /// Who can watch on the profile; a Page is always public.
    @State private var privacy: FacebookPrivacy?
    @State private var busy = false
    @State private var error: UiText?
    @State private var disconnect = false

    init(request: ProfileEditorRequest, onManual: @escaping () -> Void) {
        self.request = request
        self.onManual = onManual
        let old = request.profile?.facebook
        _user = State(initialValue: old.map { FacebookUser(id: $0.userId, name: $0.userName) })
        _pages = State(initialValue: old.flatMap { $0.page ? [FacebookPage(id: $0.targetId, name: $0.targetName)] : nil } ?? [])
        _targetId = State(initialValue: old?.targetId ?? "")
        title = old?.title ?? "Stream My Drone"
        // A new connection, or one that streamed to a Page, starts public.
        _privacy = State(initialValue: old.flatMap { $0.page ? nil : FacebookPrivacy(rawValue: $0.privacy) } ?? .everyone)
    }

    var body: some View {
        let onPage = user != nil && targetId != user?.id
        VStack(spacing: 0) {
            HStack {
                Button { model.editor = nil } label: {
                    Image(systemName: "xmark").font(.body.weight(.semibold)).foregroundStyle(palette.muted).frame(width: 44, height: 44)
                }.accessibilityLabel(tr("close")).disabled(busy)
                Spacer()
            }.padding(.horizontal, 4)
            // Talking to Facebook can take a moment; the bar says the tap was taken.
            ProgressView().progressViewStyle(.linear).tint(palette.accent).opacity(busy ? 1 : 0)
            ScrollView {
                VStack(spacing: 16) {
                    PlatformHeader(kind: .facebook, name: "Facebook", help: tr("facebook_connection_help"),
                                   subtitle: tr("platform_settings_subtitle"), compact: user != nil)
                    if let user {
                        accountCard(user)
                        SettingsBlock(icon: "person.crop.circle", title: tr("facebook_target")) {
                            OptionCard(label: user.name, hint: tr("facebook_target_profile"), selected: targetId == user.id) { targetId = user.id }
                            ForEach(pages) { page in
                                OptionCard(label: page.name, hint: tr("facebook_target_page"), selected: targetId == page.id) { targetId = page.id }
                            }
                        }
                        SectionDivider()
                        // The line under the title says what the current choice means; a Page is always public.
                        SettingsBlock(icon: "eye", title: tr("facebook_privacy"),
                                      subtitle: onPage ? tr("facebook_page_public_hint") : privacy.map { tr("\($0.labelKey)_hint") }) {
                            if !onPage {
                                SegmentedChoice(options: FacebookPrivacy.allCases, selected: privacy, accent: accent,
                                                label: { tr($0.labelKey) }, icon: { Self.privacyIcon($0) }) { privacy = $0 }
                            }
                        }
                    } else {
                        HowItWorksCard(steps: [tr("facebook_step_account"), tr("facebook_step_prepare"), tr("facebook_auto_hint")])
                    }
                    if let error { AlertBanner(title: tr("save_failed"), message: error.resolve()) }
                    if request.profile?.facebook != nil {
                        SectionDivider()
                        Button(role: .destructive) { disconnect = true } label: {
                            Label(tr("facebook_disconnect"), systemImage: "minus.circle")
                        }
                        .font(.subheadline.weight(.semibold)).foregroundStyle(palette.dangerText).disabled(busy)
                    }
                    Link(tr("privacy_policy"), destination: URL(string: "https://tanerozel.github.io/dji-live-bridge/privacy-policy.html#facebook")!)
                        .font(.caption)
                }
                .padding(.horizontal, 20).frame(maxWidth: 560).frame(maxWidth: .infinity)
                .disabled(busy)
            }.scrollDismissesKeyboard(.interactively)
            Group {
                if user != nil {
                    PrimaryButton(title: tr("save"), systemImage: "dot.radiowaves.left.and.right", enabled: !busy && (onPage || privacy != nil),
                                  fill: accent.fill, onFill: accent.onFill) { save() }
                } else {
                    // Both ways in sit together: connect the account, or paste a key by hand.
                    VStack(spacing: 4) {
                        ConnectButton(kind: .facebook, title: tr("facebook_connect"), enabled: !busy && !model.liveFacebook) { connect() }
                        // Also from a key profile, which came here from its key screen.
                        if request.profile?.facebook == nil {
                            Button(tr("youtube_manual"), action: onManual)
                                .font(.subheadline.weight(.semibold)).foregroundStyle(palette.link)
                                .frame(maxWidth: .infinity, minHeight: 44).disabled(busy)
                        }
                    }
                }
            }
            .frame(maxWidth: 560).padding(.horizontal, 20).padding(.vertical, 12)
        }
        .foregroundStyle(palette.text).background(palette.background.ignoresSafeArea())
        .interactiveDismissDisabled(busy)
        .task { await refreshPages() }
        .alert(tr("facebook_disconnect"), isPresented: $disconnect) {
            Button(tr("facebook_disconnect"), role: .destructive) {
                guard let profile = request.profile else { return }
                busy = true
                Task { error = await model.disconnectFacebook(profile); busy = false }
            }
            Button(tr("cancel"), role: .cancel) {}
        } message: { Text(tr("facebook_disconnect_message")) }
    }

    private var accent: PlatformAccent { .of(.facebook, palette) }

    private static func privacyIcon(_ value: FacebookPrivacy) -> String {
        switch value {
        case .onlyMe: "lock"
        case .friends: "person.2"
        case .everyone: "globe"
        }
    }

    /// The Facebook account in use, with a way to pick another.
    private func accountCard(_ user: FacebookUser) -> some View {
        BridgeCard(padding: EdgeInsets(top: 12, leading: 16, bottom: 12, trailing: 8)) {
            HStack(spacing: 12) {
                Text(user.name.first.map { String($0).uppercased() } ?? "")
                    .font(.headline)
                    .foregroundStyle(palette.onAccentSoft)
                    .frame(width: 40, height: 40)
                    .background(palette.accentSoft, in: Circle())
                Text(user.name).font(.subheadline.weight(.semibold)).lineLimit(1)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Button {
                    // Another account: forget this one first, or Facebook offers it again.
                    FacebookAuthorization.shared.forget()
                    connect()
                } label: { Image(systemName: "arrow.left.arrow.right") }
                    .font(.body.weight(.semibold)).foregroundStyle(palette.text)
                    .frame(width: 44, height: 44).overlay(Circle().strokeBorder(palette.border, lineWidth: 1))
                    .accessibilityLabel(tr("change")).disabled(busy || model.liveFacebook)
            }
        }
    }


    /// Lists the Pages again when the same Facebook user is still logged in.
    private func refreshPages() async {
        guard let user, let login = FacebookAuthorization.shared.current, login.userId == user.id, login.usable() else { return }
        do {
            pages = login.scopes.contains("pages_show_list")
                ? try await FacebookAPI(transport: GraphFacebookTransport()).pages(token: login.token) : []
            error = FacebookPermissions.allow(login.scopes, page: true) ? nil : .tr("facebook_error_auth")
        } catch {
            self.error = facebookErrorText(error)
        }
    }

    private func connect() {
        guard !model.liveFacebook else { error = .tr("facebook_error_edit_live"); return }
        busy = true
        error = nil
        Task {
            do {
                guard let connected = try await FacebookAuthorization.shared.connect() else {
                    // Facebook's window closed without handing back a login.
                    error = .tr("facebook_login_incomplete")
                    busy = false
                    return
                }
                let login = connected.login
                let available = login.scopes.contains("pages_show_list")
                    ? try await FacebookAPI(transport: GraphFacebookTransport()).pages(token: login.token) : []
                user = connected.user
                pages = available
                // A partial Page grant must not silently look like a profile-only account.
                // Saving and publishing still require all Page permissions.
                error = FacebookPermissions.allow(login.scopes, page: true) ? nil : .tr("facebook_error_auth")
                if targetId != connected.user.id && !available.contains(where: { $0.id == targetId }) { targetId = connected.user.id }
            } catch { self.error = facebookErrorText(error) }
            busy = false
        }
    }

    private func save() {
        guard let user else { return }
        let page = pages.first { $0.id == targetId }
        guard page != nil || targetId == user.id else { return }
        guard let login = FacebookAuthorization.shared.current, login.userId == user.id, login.usable(),
              FacebookPermissions.allow(login.scopes, page: page != nil) else {
            error = .tr("facebook_error_auth")
            return
        }
        let privacy = page != nil ? FacebookPrivacy.everyone : self.privacy
        guard let privacy else { return }
        let connection = FacebookConnection(userId: user.id, userName: user.name, targetId: page?.id ?? user.id,
                                            targetName: page?.name ?? user.name, page: page != nil,
                                            title: title.trimmingCharacters(in: .whitespacesAndNewlines), privacy: privacy.rawValue)
        busy = true
        error = nil
        Task {
            error = await model.saveFacebook(request, connection: connection)
            busy = false
        }
    }
}
