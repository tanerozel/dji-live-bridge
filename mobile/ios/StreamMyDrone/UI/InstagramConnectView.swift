import SwiftUI

/**
 * Instagram connected by the app itself: no key to paste. Connect opens Instagram's page behind
 * the app; it shows only when Instagram needs the user to sign in, verify or fix something.
 */
struct InstagramConnectView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var palette
    let request: ProfileEditorRequest
    let onManual: () -> Void
    @State private var error: UiText?
    @State private var showDelete = false
    @State private var signedOut = false

    /// The account a saved platform goes live on, while this phone is signed in to it.
    private var connectedAccount: InstagramAccount? {
        let session = model.instagram
        return request.profile != nil && session.signedIn && !session.signingOut ? session.account : nil
    }

    var body: some View {
        let session = model.instagram
        let account = connectedAccount
        VStack(spacing: 0) {
            HStack {
                Button { model.editor = nil } label: {
                    Image(systemName: "xmark").font(.body.weight(.semibold)).foregroundStyle(palette.muted).frame(width: 44, height: 44)
                }
                .accessibilityLabel(tr("close"))
                Spacer()
            }
            .padding(.horizontal, 4)
            ScrollView {
                VStack(spacing: 16) {
                    PlatformTile(kind: .instagram, size: 64)
                    VStack(spacing: 6) {
                        Text("Instagram").font(.title2.weight(.semibold)).accessibilityAddTraits(.isHeader)
                        Text(tr(account != nil ? "instagram_account_ready" : "instagram_automatic_setup"))
                            .font(.subheadline).foregroundStyle(palette.muted).multilineTextAlignment(.center)
                    }
                    if let account {
                        accountCard(account)
                    } else {
                        HowItWorksCard(steps: [tr("instagram_step_signin"), tr("instagram_step_prepare"), tr("instagram_modal_help")])
                    }
                    if let error { AlertBanner(title: error.resolve()) }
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
            // Both ways in sit together: connect the account, or paste a key by hand.
            VStack(spacing: 4) {
                if account == nil {
                    ConnectButton(kind: .instagram, title: tr("instagram_connect")) {
                        signedOut = false
                        error = model.connectInstagram(request)
                    }
                }
                Button(tr("instagram_manual"), action: onManual)
                    .font(.subheadline.weight(.semibold)).foregroundStyle(palette.link)
                    .frame(maxWidth: .infinity, minHeight: 44)
                if signedOut {
                    Text(tr("instagram_signed_out")).font(.footnote).foregroundStyle(palette.muted)
                        .multilineTextAlignment(.center).padding(.vertical, 10)
                } else if session.signedIn || session.signingOut {
                    // Only while this phone is signed in to Instagram.
                    Button { signOut(reconnect: false) } label: {
                        HStack(spacing: 8) {
                            if session.signingOut { ProgressView().controlSize(.small) }
                            Text(tr("instagram_sign_out"))
                        }
                    }
                    .font(.subheadline).foregroundStyle(palette.muted)
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .disabled(session.signingOut)
                }
            }
            .frame(maxWidth: 560)
            .padding(.horizontal, 20)
            .padding(.vertical, 12)
        }
        .foregroundStyle(palette.text)
        .background(palette.background.ignoresSafeArea())
        .onAppear { session.refreshSignedIn() }
        .alert(tr("delete_platform_title", "Instagram"), isPresented: $showDelete) {
            Button(tr("delete"), role: .destructive) {
                if let profile = request.profile { error = model.deleteProfile(profile) }
            }
            Button(tr("cancel"), role: .cancel) {}
        } message: {
            Text(tr("delete_platform_message"))
        }
    }

    private func signOut(reconnect: Bool) {
        error = model.signOutInstagram(request, reconnect: reconnect) { if !reconnect { signedOut = true } }
    }

    /// The Instagram account in use, with a way to switch to another one.
    private func accountCard(_ account: InstagramAccount) -> some View {
        BridgeCard(padding: EdgeInsets(top: 12, leading: 16, bottom: 12, trailing: 8)) {
            HStack(spacing: 12) {
                Group {
                    if let picture = account.picture {
                        Image(uiImage: picture).resizable().scaledToFill()
                    } else {
                        Text(account.username.first.map { String($0).uppercased() } ?? "")
                            .font(.headline).foregroundStyle(palette.onAccentSoft)
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                            .background(palette.accentSoft)
                    }
                }
                .frame(width: 40, height: 40)
                .clipShape(Circle())
                .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    if !account.fullName.isEmpty {
                        Text(account.fullName).font(.subheadline.weight(.semibold)).lineLimit(1)
                    }
                    Text("@" + account.username).font(.footnote).foregroundStyle(palette.muted).lineLimit(1).truncationMode(.middle)
                        .environment(\.layoutDirection, .leftToRight)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Button { signOut(reconnect: true) } label: { Image(systemName: "arrow.left.arrow.right") }
                    .font(.body.weight(.semibold)).foregroundStyle(palette.text)
                    .frame(width: 44, height: 44).overlay(Circle().strokeBorder(palette.border, lineWidth: 1))
                    .accessibilityLabel(tr("instagram_change_account")).disabled(model.instagram.signingOut || model.liveInstagram)
            }
        }
    }
}
