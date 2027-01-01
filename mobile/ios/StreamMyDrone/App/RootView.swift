import StoreKit
import SwiftUI
import GoogleSignIn

@main
struct StreamMyDroneApp: App {
    init() {
        #if DEBUG
        EncodeProbe.startIfAsked()
        #endif
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .onOpenURL { GIDSignIn.sharedInstance.handle($0) }
        }
    }
}

/// The guide on first launch, then the drone screen; the key screen and questions over it.
struct RootView: View {
    @State private var model = AppModel()
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.colorScheme) private var systemScheme
    @Environment(\.requestReview) private var requestReview

    var body: some View {
        let localizer = Localizer.shared
        @Bindable var model = model
        let themedScreen = model.showGuide || model.editor != nil
        let palette = BridgePalette.forChoice(model.theme, systemDark: systemScheme == .dark)
        ZStack {
            if model.showGuide {
                GuideScreen(onFinish: model.finishGuide).themed(model.theme)
            } else {
                DroneScreen()
            }
        }
        .animation(.easeInOut(duration: 0.2), value: model.showGuide)
        .fullScreenCover(item: $model.editor) { request in
            DestinationEditorView(request: request).themed(model.theme).environment(model)
        }
        .alert(endLiveTitle, isPresented: endLiveShown, presenting: model.endLive) { request in
            Button(tr("end_broadcast"), role: .destructive) { model.endLiveConfirmed(request) }
            Button(tr("keep_streaming"), role: .cancel) {}
        } message: { _ in
            Text(endLiveMessage)
        }
        .alert(tr("interrupted_title"), isPresented: interruptedShown, presenting: model.interrupted) { ids in
            Button(tr("interrupted_resume")) { model.resumeInterrupted(ids) }
            Button(tr("interrupted_dismiss"), role: .cancel) {}
        } message: { ids in
            Text(interruptedMessage(ids))
        }
        .environment(model)
        // Strings are looked up as the views are built; a new language rebuilds them all.
        .id(localizer.effectiveLanguage.tag)
        .environment(\.locale, localizer.locale)
        .environment(\.layoutDirection, localizer.isRightToLeft ? .rightToLeft : .leftToRight)
        // The chosen theme decides the status bar on the guide and key screens; the drone's
        // picture always needs light icons.
        .preferredColorScheme(themedScreen ? (model.theme == .system ? nil : palette.isDark ? .dark : .light) : .dark)
        .onChange(of: scenePhase, initial: true) {
            switch scenePhase {
            case .active: model.becameActive()
            case .background: model.enteredBackground()
            default: break
            }
        }
        .onChange(of: model.phase, initial: true) { model.phaseChanged() }
        .onChange(of: model.relay.state.isLive) { model.phaseChanged() }
        .onChange(of: model.osmo.state) { model.osmoChanged() }
        .onChange(of: model.relay.state.snapshot.status) { model.osmo.relayChanged(model.relay.state.snapshot.status) }
        .onChange(of: model.relay.state.liveProfileIds) { model.liveProfilesChanged() }
        // Instagram's page and dialogs live in windows of their own (InstagramPresenter).
        .onChange(of: instagramPresentation, initial: true) { model.instagramPresenter.update(model) }
        .onChange(of: model.picture.pictureInPicture) { model.pictureInPictureChanged() }
        .task(id: scenePhase == .active && model.screenFree) { await askForReview() }
    }

    /// Asks for a store rating after a good broadcast, as soon as the screen is free.
    /// The App Store decides whether its question really shows, and never says what came of it.
    private func askForReview() async {
        guard scenePhase == .active, model.screenFree else { return }
        var quietSince = ContinuousClock.now
        while model.relay.review.isDue(now: ProcessInfo.processInfo.systemUptime) {
            // A sheet of the drone screen, a menu or a share sheet is open.
            if somethingPresented { quietSince = .now }
            if ContinuousClock.now - quietSince >= .seconds(ReviewMoment.quiet) {
                if model.takeReviewMoment() { requestReview() }
                return
            }
            do { try await Task.sleep(for: .milliseconds(500)) } catch { return }
        }
    }

    private var somethingPresented: Bool {
        UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows).contains { $0.rootViewController?.presentedViewController != nil }
    }

    private var instagramPresentation: [Bool] {
        [model.instagram.hasPage, model.instagram.preparing, model.instagram.visible]
    }

    private var endLiveShown: Binding<Bool> {
        Binding(get: { model.endLive != nil }, set: { if !$0 { model.endLive = nil } })
    }

    private var interruptedShown: Binding<Bool> {
        Binding(get: { model.interrupted != nil }, set: { if !$0 { model.interrupted = nil } })
    }

    private func interruptedMessage(_ ids: [String]) -> String {
        var names: [String] = []
        for profile in model.destinations.profiles where ids.contains(profile.id) && !names.contains(profile.kind.displayName) {
            names.append(profile.kind.displayName)
        }
        return tr("interrupted_message", names.joined(separator: ", "))
    }

    private var endingProfile: DestinationProfile? {
        model.endLive?.profileId.flatMap { id in model.destinations.profiles.first { $0.id == id } }
    }

    private var endLiveTitle: String {
        endingProfile.map { tr("end_one_title", $0.kind.displayName) } ?? tr("end_all_title")
    }

    private var endLiveMessage: String {
        let others = model.relay.state.liveProfileIds.count > 1
        if let ending = endingProfile {
            return sentenceStart(tr("end_one_message", tr(ending.kind.onPlatformKey)))
        }
        if model.relay.state.testVideoName != nil {
            return tr(others ? "end_all_test_video_many" : "end_all_test_video")
        }
        return tr(others ? "end_all_drone_many" : "end_all_drone")
    }
}
