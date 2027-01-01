import SwiftUI

/// Under the drone's address: the way in for people with a DJI Osmo camera instead of a drone.
struct OsmoOffer: View {
    @Environment(AppModel.self) private var model
    let onSetup: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 10, style: .continuous)
        Button {
            if model.osmo.settings == nil { onSetup() } else { model.osmo.select(true) }
        } label: {
            HStack(spacing: 10) {
                Image(systemName: "video").font(.system(size: 17, weight: .medium)).frame(width: 24)
                VStack(alignment: .leading, spacing: 1) {
                    Text(tr("osmo_connect")).font(.subheadline.weight(.semibold))
                    Text(tr("osmo_no_mimo")).font(.caption).foregroundStyle(.white.opacity(0.7))
                }
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: "chevron.forward").font(.caption.weight(.semibold)).foregroundStyle(.white.opacity(0.7))
            }
            .foregroundStyle(.white)
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .background(.white.opacity(0.08), in: shape)
            .overlay(shape.strokeBorder(.white.opacity(0.12), lineWidth: 1))
            .contentShape(shape)
        }
        .buttonStyle(.plain)
    }
}

/// The connect card for a saved camera: start it, watch it start, or read what went wrong.
struct OsmoPanel: View {
    @Environment(AppModel.self) private var model
    let settings: OsmoSettings
    let onSetup: () -> Void
    let onShareReport: () -> Void

    var body: some View {
        let osmo = model.osmo
        HStack(spacing: 8) {
            Image(systemName: "video").foregroundStyle(.white)
            Text(settings.displayName).font(.subheadline.weight(.semibold)).foregroundStyle(.white)
        }
        if let step = osmo.step {
            OsmoSteps(current: step)
            if osmo.needsApproval {
                HStack(alignment: .top, spacing: 8) {
                    Image(systemName: "hand.tap").foregroundStyle(DroneColors.warning)
                    PanelText(text: tr("osmo_approve_now"))
                }
            }
            PanelButton(title: tr("cancel"), systemImage: "xmark", action: osmo.stop)
        } else if osmo.state == .stopping {
            HStack(spacing: 10) {
                ProgressView().tint(.white).controlSize(.small)
                PanelText(text: tr("osmo_stopping"))
            }
        } else if case let .failed(failure) = osmo.state {
            HStack(alignment: .top, spacing: 8) {
                Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(DroneColors.warning)
                PanelText(text: tr(failure.textKey))
            }
            .accessibilityElement(children: .combine)
            if failure.concernsNetwork {
                PanelButton(title: tr("osmo_change"), systemImage: "wifi", action: onSetup)
            }
            PanelButton(title: tr("share_report"), systemImage: "square.and.arrow.up", action: onShareReport)
            startButton(tr("retry"))
            if !failure.concernsNetwork { secondary }
        } else {
            PanelText(text: "\(tr(settings.network == .hotspot ? "osmo_network_hotspot" : "osmo_network_wifi")): \(settings.ssid)\n\(settings.quality.label)")
            startButton(tr("osmo_start"))
            secondary
        }
    }

    private func startButton(_ title: String) -> some View {
        PrimaryButton(title: title, fill: DroneColors.goLiveStart, onFill: Color(hex: 0x1C0B00), action: model.osmo.start)
    }

    @ViewBuilder private var secondary: some View {
        PanelButton(title: tr("osmo_change"), systemImage: "slider.horizontal.3", action: onSetup)
        PanelButton(title: tr("osmo_use_drone"), systemImage: "arrow.left.arrow.right") { model.osmo.select(false) }
    }
}

private struct OsmoSteps: View {
    let current: OsmoStep

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(OsmoStep.allCases, id: \.self) { step in
                let done = step.rawValue < current.rawValue
                HStack(spacing: 10) {
                    Group {
                        if done {
                            Image(systemName: "checkmark.circle.fill").foregroundStyle(DroneColors.ready)
                        } else if step == current {
                            ProgressView().tint(.white).controlSize(.small)
                        } else {
                            Image(systemName: "circle").foregroundStyle(.white.opacity(0.4))
                        }
                    }
                    .frame(width: 20)
                    PanelText(text: tr(step.labelKey), color: .white.opacity(step.rawValue <= current.rawValue ? 0.9 : 0.55))
                }
                .accessibilityElement(children: .combine)
                .accessibilityAddTraits(step == current ? .isSelected : [])
            }
        }
        .padding(.vertical, 2)
    }
}

/// Choosing the camera and the network it joins; saving starts the camera.
struct OsmoSetup: View {
    @Environment(AppModel.self) private var model
    @State private var picked: OsmoFound?
    @State private var choosing = false

    var body: some View {
        // A saved camera opens on its settings; another one can be chosen from there.
        if let camera = choosing ? nil : picked ?? model.osmo.settings?.camera {
            // In the field there is no Wi-Fi: the phone's own hotspot is then the way.
            OsmoNetworkForm(camera: camera, saved: model.osmo.settings, network: model.lan?.kind == .wifi ? .wifi : .hotspot) {
                choosing = true
            }
        } else {
            OsmoFinder {
                picked = $0
                choosing = false
            }
        }
    }
}

private struct OsmoFinder: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var palette
    let onPick: (OsmoFound) -> Void

    var body: some View {
        let osmo = model.osmo
        VStack(alignment: .leading, spacing: 14) {
            Text(tr("osmo_pick_title")).font(.title3.weight(.semibold)).accessibilityAddTraits(.isHeader)
            Text(tr("osmo_pick_help")).font(.subheadline).foregroundStyle(palette.muted)
            ForEach(osmo.found) { camera in
                Button { onPick(camera) } label: {
                    HStack(spacing: 12) {
                        Image(systemName: "video").frame(width: 24)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(camera.model.displayName ?? tr("osmo_unknown_camera")).font(.subheadline.weight(.semibold))
                            if !camera.name.isEmpty {
                                Text(camera.name).font(.caption).foregroundStyle(palette.muted)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        Image(systemName: "chevron.forward").font(.caption.weight(.semibold)).foregroundStyle(palette.muted)
                    }
                    .padding(14)
                    .background(palette.field, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
            if let failure = osmo.scanFailure {
                AlertBanner(title: tr(failure.textKey))
            } else {
                HStack(spacing: 10) {
                    ProgressView().controlSize(.small)
                    Text(tr("osmo_searching")).font(.subheadline).foregroundStyle(palette.muted)
                }
            }
            TipBox(text: tr("osmo_experimental"), systemImage: "flask")
        }
        .onAppear { osmo.startScan() }
        .onDisappear { osmo.stopScan() }
    }
}

private struct OsmoNetworkForm: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.palette) private var palette
    let camera: OsmoFound
    let onOtherCamera: () -> Void

    @State private var settings: OsmoSettings
    @State private var password = ""
    @State private var passwordVisible = false
    @State private var error: String?
    private let existing: Bool

    init(camera: OsmoFound, saved: OsmoSettings?, network: OsmoNetwork, onOtherCamera: @escaping () -> Void) {
        self.camera = camera
        self.onOtherCamera = onOtherCamera
        existing = saved != nil
        // Another camera joins the same networks as the one before it.
        var settings = saved ?? OsmoSettings(cameraId: camera.id, name: camera.name, model: camera.model, network: network)
        settings.cameraId = camera.id
        settings.name = camera.name
        settings.model = camera.model
        _settings = State(initialValue: settings)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text(settings.displayName).font(.title3.weight(.semibold)).accessibilityAddTraits(.isHeader)
            VStack(alignment: .leading, spacing: 10) {
                Text(tr("osmo_network_title")).font(.subheadline.weight(.semibold))
                SegmentedChoice(options: OsmoNetwork.allCases, selected: settings.network,
                                accent: PlatformAccent(fill: palette.text, onFill: palette.background),
                                label: { tr($0 == .wifi ? "osmo_network_wifi" : "osmo_network_hotspot") },
                                icon: { $0 == .wifi ? "wifi" : "personalhotspot" }) { settings.network = $0 }
                Text(tr(settings.network == .wifi ? "osmo_network_wifi_help" : "osmo_network_hotspot_help"))
                    .font(.footnote).foregroundStyle(palette.muted)
            }
            FieldBox(label: tr("osmo_ssid")) {
                // An iPhone's own name has a curly apostrophe, the one iOS puts in while typing.
                ExactTextField(text: $settings.ssid, label: tr("osmo_ssid"), curlyQuotes: settings.network == .hotspot)
            }
            FieldBox(label: tr("osmo_password"), error: osmoPasswordValid(password) ? nil : tr("osmo_password_length")) {
                HStack {
                    ExactTextField(text: $password, label: tr("osmo_password"), secure: !passwordVisible)
                    Button { passwordVisible.toggle() } label: {
                        Image(systemName: passwordVisible ? "eye.slash" : "eye").foregroundStyle(palette.muted)
                            .frame(width: 44, height: 24)
                    }
                    .accessibilityLabel(tr(passwordVisible ? "osmo_password_hide" : "osmo_password_show"))
                }
            }
            HStack {
                Text(tr("osmo_quality")).font(.subheadline)
                Spacer()
                Picker(tr("osmo_quality"), selection: $settings.quality) {
                    ForEach(OsmoQuality.allCases) { Text($0.label).tag($0) }
                }
            }
            if settings.model.takesStabilization {
                HStack {
                    Text(tr("osmo_stabilization")).font(.subheadline)
                    Spacer()
                    Picker(tr("osmo_stabilization"), selection: $settings.stabilization) {
                        ForEach(OsmoStabilization.allCases) { Text($0.displayName ?? tr("osmo_off")).tag($0) }
                    }
                }
            }
            if let error { AlertBanner(title: error) }
            PrimaryButton(title: tr("osmo_save_start"), enabled: osmoNetworkValid(ssid: settings.ssid, password: password),
                          fill: DroneColors.goLiveStart, onFill: Color(hex: 0x1C0B00), action: save)
            Text(tr("osmo_approve_hint")).font(.footnote).foregroundStyle(palette.muted)
            HStack(spacing: 20) {
                Button(tr("osmo_other_camera"), action: onOtherCamera)
                if existing {
                    Button(tr("osmo_forget"), role: .destructive) {
                        model.osmo.forget()
                        dismiss()
                    }
                    .foregroundStyle(palette.dangerText)
                }
            }
            .font(.subheadline)
        }
        .onChange(of: settings.network, initial: true) { password = model.osmo.savedPassword(settings.network) }
    }

    private func save() {
        do {
            try model.osmo.save(settings, password: password)
        } catch {
            self.error = tr("osmo_error_save")
            return
        }
        dismiss()
        model.osmo.start()
    }
}

/// A text field that keeps what is typed. SwiftUI's own cannot turn off iOS's curly quotes and long
/// dashes, which would change a network's name or password without anyone seeing it.
private struct ExactTextField: UIViewRepresentable {
    @Binding var text: String
    let label: String
    var secure = false
    var curlyQuotes = false
    @Environment(\.palette) private var palette

    func makeCoordinator() -> Coordinator { Coordinator(text: $text) }

    func makeUIView(context: Context) -> UITextField {
        let field = UITextField()
        field.font = .preferredFont(forTextStyle: .body)
        field.adjustsFontForContentSizeCategory = true
        field.autocapitalizationType = .none
        field.autocorrectionType = .no
        field.spellCheckingType = .no
        field.smartDashesType = .no
        field.smartInsertDeleteType = .no
        field.returnKeyType = .done
        // Otherwise iOS takes the two fields for a sign-in and offers to save the password, over the picture.
        field.textContentType = .oneTimeCode
        field.delegate = context.coordinator
        field.addTarget(context.coordinator, action: #selector(Coordinator.changed), for: .editingChanged)
        field.setContentHuggingPriority(.defaultLow, for: .horizontal)
        field.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        return field
    }

    func updateUIView(_ field: UITextField, context: Context) {
        context.coordinator.text = $text
        if field.text != text { field.text = text }
        field.textColor = UIColor(palette.text)
        field.accessibilityLabel = label
        if field.isSecureTextEntry != secure { field.isSecureTextEntry = secure }
        let quotes: UITextSmartQuotesType = curlyQuotes ? .yes : .no
        if field.smartQuotesType != quotes {
            field.smartQuotesType = quotes
            // The keyboard that is already up only reads this again when told to.
            if field.isFirstResponder { field.reloadInputViews() }
        }
    }

    @MainActor
    final class Coordinator: NSObject, UITextFieldDelegate {
        var text: Binding<String>

        init(text: Binding<String>) { self.text = text }

        @objc func changed(_ field: UITextField) { text.wrappedValue = field.text ?? "" }

        func textFieldShouldReturn(_ field: UITextField) -> Bool {
            field.resignFirstResponder()
            return true
        }
    }
}
