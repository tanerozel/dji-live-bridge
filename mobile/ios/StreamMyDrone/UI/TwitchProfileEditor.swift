import SwiftUI

/**
 * Twitch's own screen, laid out like YouTube's and Facebook's: connect the account, or paste a key
 * by hand. Connecting reads the stream key once and saves it; no Twitch login is kept.
 */
struct TwitchProfileEditor: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var palette
    @Environment(\.openURL) private var openURL
    let request: ProfileEditorRequest
    let onManual: () -> Void
    /// Waiting for the user to approve on Twitch's page.
    @State private var task: Task<Void, Never>?
    /// The code Twitch handed out, for entering on twitch.tv/activate anywhere.
    @State private var code: TwitchDeviceCode?
    @State private var error: UiText?
    @State private var showDelete = false

    private var connecting: Bool { task != nil }
    private var account: TwitchConnection? { request.profile?.twitch }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Button { task?.cancel(); model.editor = nil } label: {
                    Image(systemName: "xmark").font(.body.weight(.semibold)).foregroundStyle(palette.muted).frame(width: 44, height: 44)
                }.accessibilityLabel(tr("close"))
                Spacer()
            }.padding(.horizontal, 4)
            // Waiting for the approval on Twitch; the bar says the app is still on it.
            ProgressView().progressViewStyle(.linear).tint(palette.accent).opacity(connecting ? 1 : 0)
            ScrollView {
                VStack(spacing: 16) {
                    PlatformHeader(kind: .twitch, name: "Twitch", help: tr("twitch_connection_help"),
                                   subtitle: tr("platform_settings_subtitle"), compact: account != nil && !connecting)
                    if connecting {
                        waitingCard
                    } else if let account {
                        accountCard(account)
                    } else {
                        HowItWorksCard(steps: [tr("twitch_step_account"), tr("twitch_step_key"), tr("twitch_auto_hint")])
                    }
                    if let error { AlertBanner(title: tr("save_failed"), message: error.resolve()) }
                    if request.profile != nil && !connecting {
                        SectionDivider()
                        Button(role: .destructive) { showDelete = true } label: {
                            Label(tr("delete_platform"), systemImage: "trash")
                        }
                        .font(.subheadline.weight(.semibold)).foregroundStyle(palette.dangerText)
                    }
                }
                .padding(.horizontal, 20).frame(maxWidth: 560).frame(maxWidth: .infinity)
            }
            // Both ways in sit together: connect the account, or paste a key by hand.
            VStack(spacing: 4) {
                if account == nil || connecting {
                    ConnectButton(kind: .twitch, title: tr("twitch_connect"), enabled: !connecting) { connect() }
                }
                Button(tr(connecting ? "cancel" : "youtube_manual")) {
                    if connecting { task?.cancel() } else { onManual() }
                }
                .font(.subheadline.weight(.semibold)).foregroundStyle(palette.link)
                .frame(maxWidth: .infinity, minHeight: 44)
            }
            .frame(maxWidth: 560).padding(.horizontal, 20).padding(.vertical, 12)
        }
        .foregroundStyle(palette.text).background(palette.background.ignoresSafeArea())
        .onDisappear { task?.cancel() }
        .alert(tr("delete_platform_title", "Twitch"), isPresented: $showDelete) {
            Button(tr("delete"), role: .destructive) {
                if let profile = request.profile { error = model.deleteProfile(profile) }
            }
            Button(tr("cancel"), role: .cancel) {}
        } message: { Text(tr("delete_platform_message")) }
    }

    /// While Twitch waits for the approval: the code, for entering it in a browser or on a computer.
    private var waitingCard: some View {
        BridgeCard(spacing: 12) {
            Text(tr("twitch_connect_waiting")).font(.subheadline)
                .frame(maxWidth: .infinity, alignment: .leading)
            if let code, !code.userCode.isEmpty {
                Text(tr("twitch_code_hint")).font(.footnote).foregroundStyle(palette.muted)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Text(code.userCode)
                    .font(.title.monospaced().weight(.semibold))
                    .textSelection(.enabled)
                    .frame(maxWidth: .infinity)
                    .environment(\.layoutDirection, .leftToRight)
                Button(tr("twitch_open_browser")) { openURL(code.verificationUri) }
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(palette.link)
            }
        }
    }

    /// The connected Twitch channel, with a way to connect another one.
    private func accountCard(_ account: TwitchConnection) -> some View {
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
                Button { connect() } label: { Image(systemName: "arrow.left.arrow.right") }
                    .font(.body.weight(.semibold)).foregroundStyle(palette.text)
                    .frame(width: 44, height: 44).overlay(Circle().strokeBorder(palette.border, lineWidth: 1))
                    .accessibilityLabel(tr("change"))
            }
        }
    }

    private func connect() {
        error = nil
        task?.cancel()
        let serverUrl = request.profile?.serverUrl ?? request.kind.defaultServerUrl ?? ""
        task = Task {
            defer {
                task = nil
                code = nil
            }
            do {
                let result = try await TwitchActivation().run { code = $0 }
                error = model.saveProfile(request, serverUrl: serverUrl, streamKey: result.key, twitch: result.connection)
            } catch is CancellationError {
            } catch let failure as TwitchError {
                error = failure.text
            } catch {
                self.error = TwitchError().text
            }
        }
    }
}
