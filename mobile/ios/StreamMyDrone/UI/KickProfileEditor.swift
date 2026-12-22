import SwiftUI

/**
 * Kick's own screen, laid out like Twitch's: connect the account, or paste a key by hand.
 * Connecting opens Kick's login, reads the stream key once and saves it; no Kick login is kept.
 */
struct KickProfileEditor: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var palette
    let request: ProfileEditorRequest
    let onManual: () -> Void
    /// Kick's login is open or its key is being read.
    @State private var task: Task<Void, Never>?
    @State private var error: UiText?
    @State private var showDelete = false

    private var connecting: Bool { task != nil }
    private var account: KickConnection? { request.profile?.kick }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Button { task?.cancel(); model.editor = nil } label: {
                    Image(systemName: "xmark").font(.body.weight(.semibold)).foregroundStyle(palette.muted).frame(width: 44, height: 44)
                }.accessibilityLabel(tr("close"))
                Spacer()
            }.padding(.horizontal, 4)
            ProgressView().progressViewStyle(.linear).tint(palette.accent).opacity(connecting ? 1 : 0)
            ScrollView {
                VStack(spacing: 16) {
                    PlatformHeader(kind: .kick, name: "Kick", help: tr("kick_connection_help"),
                                   subtitle: tr("platform_settings_subtitle"), compact: account != nil && !connecting)
                    if connecting {
                        BridgeCard(spacing: 12) {
                            Text(tr("kick_connect_waiting")).font(.subheadline)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                    } else if let account {
                        accountCard(account)
                    } else {
                        HowItWorksCard(steps: [tr("kick_step_account"), tr("kick_step_key"), tr("kick_auto_hint")])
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
            VStack(spacing: 4) {
                if account == nil || connecting {
                    ConnectButton(kind: .kick, title: tr("kick_connect"), enabled: !connecting) { connect() }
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
        .alert(tr("delete_platform_title", "Kick"), isPresented: $showDelete) {
            Button(tr("delete"), role: .destructive) {
                if let profile = request.profile { error = model.deleteProfile(profile) }
            }
            Button(tr("cancel"), role: .cancel) {}
        } message: { Text(tr("delete_platform_message")) }
    }

    /// The connected Kick channel, with a way to connect another one.
    private func accountCard(_ account: KickConnection) -> some View {
        BridgeCard(padding: EdgeInsets(top: 12, leading: 16, bottom: 12, trailing: 8)) {
            HStack(spacing: 12) {
                Text(account.username.first.map { String($0).uppercased() } ?? "")
                    .font(.headline)
                    .foregroundStyle(palette.onAccentSoft)
                    .frame(width: 40, height: 40)
                    .background(palette.accentSoft, in: Circle())
                VStack(alignment: .leading, spacing: 2) {
                    Text(account.username).font(.subheadline.weight(.semibold)).lineLimit(1)
                    Text("kick.com/\(account.slug)").font(.footnote).foregroundStyle(palette.muted).lineLimit(1)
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
        task = Task {
            let authorization = KickAuthorization()
            defer {
                authorization.close()
                task = nil
            }
            do {
                let result = try await authorization.run()
                error = model.saveProfile(request, serverUrl: result.serverUrl, streamKey: result.key, kick: result.connection)
            } catch is CancellationError {
            } catch let failure as KickError {
                error = failure.text
            } catch {
                self.error = KickError().text
            }
        }
    }
}
