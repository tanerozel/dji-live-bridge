import SwiftUI

/// The platforms a title dialog is for.
struct TitleRequest: Identifiable, Equatable {
    let id = UUID()
    let profileIds: [String]
}

/**
 * The last step before going live: where the broadcast goes, its title when a platform takes one
 * from the app and, for Instagram, who sees it. Dark like the camera screen it opens over, with the one big orange button.
 */
struct BroadcastTitleDialog: View {
    @Environment(AppModel.self) private var model
    let request: TitleRequest
    @State private var draft: String
    @State private var audience: InstagramAudience
    /// Whether to record this broadcast; nil when there is nothing to choose.
    @State private var recording: Bool?
    @State private var touched = false
    @FocusState private var focused: Bool
    /// Sideways the keyboard leaves room for little more than the field and the buttons.
    @Environment(\.verticalSizeClass) private var verticalSize

    init(request: TitleRequest, initialTitle: String, initialAudience: InstagramAudience, initialRecording: Bool?) {
        self.request = request
        _draft = State(initialValue: initialTitle)
        _audience = State(initialValue: initialAudience)
        _recording = State(initialValue: initialRecording)
    }

    private var profiles: [DestinationProfile] {
        model.destinations.profiles.filter { request.profileIds.contains($0.id) }
    }

    var body: some View {
        let title = try? validateBroadcastTitle(draft)
        let kinds = profiles.map(\.kind).reduce(into: [DestinationKind]()) { if !$0.contains($1) { $0.append($1) } }
        let hasInstagram = profiles.contains { $0.kind == .instagram && !model.instagramManualProfiles.contains($0.id) }
        let usesTitle = model.usesTitle(request.profileIds)
        let short = verticalSize == .compact
        // The platforms that keep their own title, whatever is written here.
        let untitled = profiles.filter {
            ($0.kind != .instagram && $0.youtube == nil && $0.facebook == nil) || model.instagramManualProfiles.contains($0.id)
        }.map(\.kind).reduce(into: [DestinationKind]()) { if !$0.contains($1) { $0.append($1) } }
        LiveDialog(onDismiss: { model.titleRequest = nil }) {
                VStack(alignment: .leading, spacing: short ? 12 : 18) {
                    VStack(alignment: .leading, spacing: 12) {
                        Text(tr("go_live")).font(.title2.weight(.semibold)).accessibilityAddTraits(.isHeader)
                        if !kinds.isEmpty { PlatformChips(kinds: kinds) }
                    }
                    if usesTitle { VStack(alignment: .leading, spacing: 6) {
                        Text(tr("broadcast_title")).font(.caption.weight(.semibold))
                            .foregroundStyle(touched && title == nil ? DroneColors.danger : focused ? DroneColors.goLiveStart : .white.opacity(0.7))
                        HStack {
                            TextField(tr("broadcast_title"), text: $draft)
                                .focused($focused)
                                .submitLabel(.go)
                                .onSubmit(submit)
                                .onChange(of: draft) { touched = true }
                            if !draft.isEmpty {
                                Button { draft = ""; focused = true } label: {
                                    Image(systemName: "xmark.circle.fill").foregroundStyle(.white.opacity(0.5))
                                }
                                .accessibilityLabel(tr("broadcast_title_clear"))
                            }
                        }
                        .padding(.horizontal, 14)
                        .frame(minHeight: 52)
                        .background(.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(
                            touched && title == nil ? DroneColors.danger : focused ? DroneColors.goLiveStart : .white.opacity(0.2),
                            lineWidth: focused ? 2 : 1))
                        Text(touched && title == nil ? tr("broadcast_title_error") : "\(draft.unicodeScalars.count)/100")
                            .font(.caption)
                            .foregroundStyle(touched && title == nil ? DroneColors.danger : .white.opacity(0.6))
                            .padding(.horizontal, 4)
                    } }
                    if usesTitle && !untitled.isEmpty {
                        Text(tr("broadcast_title_not_used", untitled.map(\.displayName).joined(separator: ", ")))
                            .font(.footnote).foregroundStyle(.white.opacity(0.6))
                    }
                    if hasInstagram {
                        VStack(alignment: .leading, spacing: 8) {
                            Text(tr("instagram_audience")).font(.subheadline.weight(.semibold)).foregroundStyle(.white.opacity(0.7))
                            ForEach(InstagramAudience.allCases) { choice in
                                LiveChoice(label: tr(choice.labelKey), hint: tr(choice.hintKey), selected: choice == audience) {
                                    audience = choice
                                }
                            }
                        }
                    }
                    if let on = recording { RecordingSwitch(on: on) { recording = $0 } }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 20)
                .padding(.top, short ? 14 : 22)
                .padding(.bottom, short ? 8 : 18)
        } footer: {
            // Outside what scrolls, so the keyboard never covers them.
            let goLive = LiveButton(title: tr("go_live"), systemImage: "dot.radiowaves.left.and.right", enabled: title != nil, action: submit)
            let cancel = Button { model.titleRequest = nil } label: {
                Text(tr("cancel"))
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.white.opacity(0.8))
                    .frame(maxWidth: .infinity, minHeight: 48)
                    .contentShape(Rectangle())
            }
            Group {
                if short {
                    HStack(spacing: 8) { cancel.frame(maxWidth: 140); goLive }
                } else {
                    VStack(spacing: 4) { goLive; cancel }
                }
            }
            .padding(.horizontal, 20)
            .padding(.bottom, short ? 12 : 14)
        }
        // Sideways the keyboard would hide the rest at once; there it opens when the field is tapped.
        .onAppear { focused = usesTitle && !short }
    }

    private func submit() {
        guard let title = try? validateBroadcastTitle(draft) else { touched = true; return }
        model.startBroadcast(request, title: title, audience: audience, recording: recording)
    }
}

/// Whether this broadcast is saved in Photos too.
private struct RecordingSwitch: View {
    let on: Bool
    let onChange: (Bool) -> Void
    @Environment(\.openURL) private var openURL
    @State private var refused = false
    @State private var lowSpace = BroadcastRecorder.lowSpace

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Toggle(isOn: Binding(get: { on }, set: change)) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(tr("record_broadcast")).font(.subheadline.weight(.semibold)).foregroundStyle(.white)
                    if refused || on && lowSpace {
                        Text(tr(refused ? "ios_record_allow" : "record_low_space"))
                            .font(.footnote).foregroundStyle(DroneColors.warning)
                    }
                }
            }
            .tint(DroneColors.goLiveStart)
            if refused {
                Button(tr("ios_vmic_app_settings")) {
                    if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                }
                .font(.footnote.weight(.semibold))
                .foregroundStyle(DroneColors.goLiveStart)
                .frame(minHeight: 32)
            }
        }
    }

    private func change(_ value: Bool) {
        onChange(value)
        guard value else { return }
        Task {
            // Asked here rather than when the flight is over.
            refused = !(await BroadcastRecorder.askPermission())
            if refused { onChange(false) }
        }
    }
}

/**
 * While the app gets Instagram ready by itself. Instagram's window opens by itself only when it
 * needs the user to sign in; a setup problem shows here, with Instagram's page as a last resort.
 */
struct InstagramPreparingCard: View {
    /// A string key saying why preparation stopped, or nil while it is on its way.
    let problem: String?
    let onRetry: (() -> Void)?
    let onShowPage: () -> Void
    let onCancel: () -> Void

    var body: some View {
        LiveDialog(onDismiss: onCancel) {
            VStack(spacing: 12) {
                ZStack {
                    Circle().stroke(.white.opacity(0.08), lineWidth: 3).frame(width: 84, height: 84)
                    if problem == nil { SpinningArc().frame(width: 84, height: 84) }
                    PlatformTile(kind: .instagram, size: 56)
                    if problem != nil {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .font(.system(size: 18, weight: .semibold))
                            .foregroundStyle(DroneColors.warning)
                            .padding(6)
                            .background(DroneColors.sheet, in: Circle())
                            .offset(x: 30, y: 30)
                            .accessibilityHidden(true)
                    }
                }
                .padding(.bottom, 4)
                if let problem {
                    Text(tr(problem)).font(.body).multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)
                    VStack(spacing: 4) {
                        if let onRetry {
                            LiveButton(title: tr("retry"), systemImage: "arrow.clockwise", enabled: true, action: onRetry)
                        }
                        Button(tr("instagram_open_producer"), action: onShowPage)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.white)
                            .frame(maxWidth: .infinity, minHeight: 48)
                        Button(tr("cancel"), action: onCancel)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.white.opacity(0.8))
                            .frame(maxWidth: .infinity, minHeight: 48)
                    }
                    .padding(.top, 4)
                } else {
                    Text(tr("instagram_preparing")).font(.title3.weight(.semibold)).multilineTextAlignment(.center)
                    Text(tr("instagram_preparing_hint")).font(.subheadline).foregroundStyle(.white.opacity(0.7)).multilineTextAlignment(.center)
                    Button(tr("cancel"), action: onCancel)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.white.opacity(0.8))
                        .frame(maxWidth: .infinity, minHeight: 48)
                }
            }
            .padding(.horizontal, 24)
            .padding(.top, 28)
            .padding(.bottom, 12)
            .accessibilityElement(children: .contain)
        }
    }
}

/// An orange arc going round, like Android's progress ring around the Instagram tile.
private struct SpinningArc: View {
    @State private var turning = false

    var body: some View {
        Circle()
            .trim(from: 0, to: 0.3)
            .stroke(DroneColors.goLiveStart, style: StrokeStyle(lineWidth: 3, lineCap: .round))
            .rotationEffect(.degrees(turning ? 360 : 0))
            .animation(.linear(duration: 1).repeatForever(autoreverses: false), value: turning)
            .onAppear { turning = true }
            .accessibilityHidden(true)
    }
}

/**
 * A dialog over the camera screen: always dark, whatever theme the rest of the app uses. It is
 * as tall as its content, and scrolls when the keyboard or a large text size leaves less room.
 */
struct LiveDialog<Content: View, Footer: View>: View {
    let onDismiss: () -> Void
    @ViewBuilder let content: Content
    /// Buttons that stay in view while the content scrolls.
    @ViewBuilder let footer: Footer
    @State private var contentHeight: CGFloat = 0

    var body: some View {
        GeometryReader { space in
            ZStack {
                Color.black.opacity(0.5).ignoresSafeArea().onTapGesture(perform: onDismiss)
                    .accessibilityAddTraits(.isButton)
                    .accessibilityLabel(tr("close"))
                VStack(spacing: 0) {
                    ScrollView {
                        content.background(GeometryReader { measured in
                            Color.clear.preference(key: DialogHeight.self, value: measured.size.height)
                        })
                    }
                    .scrollBounceBehavior(.basedOnSize)
                    .frame(maxHeight: contentHeight)
                    footer
                }
                .foregroundStyle(.white)
                .frame(maxWidth: 440)
                .background(DroneColors.sheet, in: RoundedRectangle(cornerRadius: 28, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 28, style: .continuous).strokeBorder(.white.opacity(0.08), lineWidth: 1))
                .padding(.horizontal, 24)
                // Around the card, not in it: this frame takes all the height it may.
                .frame(maxHeight: max(space.size.height - (space.size.height < 400 ? 16 : 48), 0))
            }
            .frame(width: space.size.width, height: space.size.height)
        }
        .onPreferenceChange(DialogHeight.self) { contentHeight = $0 }
        .environment(\.colorScheme, .dark)
    }
}

extension LiveDialog where Footer == EmptyView {
    init(onDismiss: @escaping () -> Void, @ViewBuilder content: () -> Content) {
        self.init(onDismiss: onDismiss, content: content, footer: { EmptyView() })
    }
}

private struct DialogHeight: PreferenceKey {
    static let defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = max(value, nextValue()) }
}

/// One choice in a list of them, with a line under its name saying what it means.
struct LiveChoice: View {
    let label: String
    let hint: String?
    let selected: Bool
    let onSelect: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 14, style: .continuous)
        Button(action: onSelect) {
            HStack(spacing: 12) {
                Image(systemName: selected ? "largecircle.fill.circle" : "circle")
                    .font(.title3)
                    .foregroundStyle(selected ? DroneColors.goLiveStart : .white.opacity(0.5))
                VStack(alignment: .leading, spacing: 2) {
                    Text(label).font(.subheadline.weight(.semibold)).foregroundStyle(.white)
                    if let hint { Text(hint).font(.footnote).foregroundStyle(.white.opacity(0.65)) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .multilineTextAlignment(.leading)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(selected ? DroneColors.goLiveStart.opacity(0.12) : .white.opacity(0.04), in: shape)
            .overlay(shape.strokeBorder(selected ? DroneColors.goLiveStart.opacity(0.9) : .white.opacity(0.12), lineWidth: 1))
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? [.isSelected] : [])
    }
}

/// The orange button of the camera screen, full width; its text shrinks to fit any language.
struct LiveButton: View {
    let title: String
    var systemImage: String?
    var enabled = true
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 8) {
                if let systemImage { Image(systemName: systemImage).font(.system(size: 18, weight: .semibold)) }
                Text(title).font(.system(size: 16, weight: .semibold)).lineLimit(1).minimumScaleFactor(0.65)
            }
            .foregroundStyle(.white)
            .padding(.horizontal, 16)
            .frame(maxWidth: .infinity, minHeight: 52)
            .background(LinearGradient(colors: [DroneColors.goLiveStart, DroneColors.goLiveEnd], startPoint: .leading, endPoint: .trailing), in: Capsule())
            .opacity(enabled ? 1 : 0.45)
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
    }
}

/// The platforms a broadcast goes to, as small labelled tiles.
struct PlatformChips: View {
    let kinds: [DestinationKind]

    var body: some View {
        FlowLayout(spacing: 6) {
            ForEach(kinds) { kind in
                HStack(spacing: 6) {
                    PlatformTile(kind: kind, size: 20)
                    Text(kind.displayName).font(.caption.weight(.medium)).foregroundStyle(.white)
                }
                .padding(.leading, 4)
                .padding(.trailing, 10)
                .padding(.vertical, 4)
                .background(.white.opacity(0.07), in: Capsule())
                .overlay(Capsule().strokeBorder(.white.opacity(0.1), lineWidth: 1))
            }
        }
    }
}

/// Lays its children out in rows, starting a new row when one is full.
struct FlowLayout: Layout {
    var spacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let rows = arrange(proposal.width ?? .infinity, subviews)
        let width = rows.map(\.width).max() ?? 0
        let height = rows.map(\.height).reduce(0, +) + spacing * CGFloat(max(rows.count - 1, 0))
        return CGSize(width: width, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var y = bounds.minY
        for row in arrange(bounds.width, subviews) {
            var x = bounds.minX
            for index in row.indices {
                let size = subviews[index].sizeThatFits(.unspecified)
                subviews[index].place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(size))
                x += size.width + spacing
            }
            y += row.height + spacing
        }
    }

    private struct Row { var indices: [Int] = []; var width: CGFloat = 0; var height: CGFloat = 0 }

    private func arrange(_ maxWidth: CGFloat, _ subviews: Subviews) -> [Row] {
        var rows = [Row()]
        for index in subviews.indices {
            let size = subviews[index].sizeThatFits(.unspecified)
            if !rows[rows.count - 1].indices.isEmpty && rows[rows.count - 1].width + spacing + size.width > maxWidth {
                rows.append(Row())
            }
            var row = rows[rows.count - 1]
            row.width += (row.indices.isEmpty ? 0 : spacing) + size.width
            row.height = max(row.height, size.height)
            row.indices.append(index)
            rows[rows.count - 1] = row
        }
        return rows
    }
}
