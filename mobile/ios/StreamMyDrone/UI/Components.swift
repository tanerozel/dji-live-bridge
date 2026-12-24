import SwiftUI

// Sized for a 360-point wide phone at a larger text size: four platform tiles fit in a row.
enum Metrics {
    static let edge: CGFloat = 12
    static let gap: CGFloat = 8
    static let icon: CGFloat = 22
    static let cardHeight: CGFloat = 52
    static let cardRadius: CGFloat = 14
    static let panelRadius: CGFloat = 18
    static let sideButton: CGFloat = 40
    static let tileRadius: CGFloat = 12
    static let tileIcon: CGFloat = 30
    static let visibleTiles: CGFloat = 4
    static let tileSpacing: CGFloat = 6
    /// Five of these fit a 360-point wide phone: the four big platforms and the one for the others.
    static let minTileWidth: CGFloat = 56
    static let squareAction: CGFloat = 52
    static let squareActionMaxWidth: CGFloat = 76
    static let landscapeActionsWidth: CGFloat = 320
}

/// How wide a platform tile is in a row of `available` points: all `count` of them when they fit,
/// else so that the row ends in half a tile, which shows that there is more to scroll to.
func platformTileWidth(available: CGFloat, count: Int) -> CGFloat {
    let spacing = Metrics.tileSpacing
    let fitting = Int((available + spacing) / (Metrics.minTileWidth + spacing))
    if count <= fitting { return (available - spacing * CGFloat(count - 1)) / CGFloat(count) }
    let whole = CGFloat(max(fitting - 1, 1))
    return max((available - spacing * whole) / (whole + 0.5), 0)
}

extension View {
    /// The see-through dark surface with a faint edge that everything over the picture uses.
    func glass<S: InsettableShape>(_ shape: S) -> some View {
        background(DroneColors.glass, in: shape)
            .overlay(shape.strokeBorder(.white.opacity(0.15), lineWidth: 1))
            .clipShape(shape)
    }

    func glass(radius: CGFloat = Metrics.cardRadius) -> some View {
        glass(RoundedRectangle(cornerRadius: radius, style: .continuous))
    }
}

/// One line that shrinks rather than cutting off a name at a large text size.
struct FittedText: View {
    let text: String
    var font: Font = .caption
    var weight: Font.Weight = .regular
    var color: Color = .white
    var minimumScale: CGFloat = 0.55

    var body: some View {
        Text(text)
            .font(font.weight(weight))
            .foregroundStyle(color)
            .lineLimit(1)
            .minimumScaleFactor(minimumScale)
    }
}

/// A small switch that fits a platform tile; the whole tile is the control.
struct MiniSwitch: View {
    let checked: Bool

    var body: some View {
        Capsule()
            .fill(checked ? DroneColors.goLiveStart : .white.opacity(0.18))
            .overlay(Capsule().strokeBorder(checked ? DroneColors.goLiveStart : .white.opacity(0.3), lineWidth: 1))
            .frame(width: 32, height: 18)
            .overlay(alignment: checked ? .trailing : .leading) {
                Circle()
                    .fill(.white.opacity(checked ? 1 : 0.85))
                    .frame(width: 12, height: 12)
                    .padding(3)
            }
            .animation(.easeInOut(duration: 0.18), value: checked)
    }
}

struct PulsingDot: View {
    let color: Color
    var size: CGFloat = 8
    @State private var dim = false

    var body: some View {
        Circle()
            .fill(color)
            .frame(width: size, height: size)
            .opacity(dim ? 0.3 : 1)
            .onAppear {
                withAnimation(.easeInOut(duration: 0.9).repeatForever(autoreverses: true)) { dim = true }
            }
    }
}

extension View {
    /// VoiceOver says `text` whenever it changes, and with `atOnce` when the view appears: iOS
    /// has no live regions, so a state the pilot is not touching would change in silence.
    func announces(_ text: String?, atOnce: Bool = false) -> some View {
        onChange(of: text, initial: atOnce) {
            if let text, !text.isEmpty { AccessibilityNotification.Announcement(text).post() }
        }
    }
}

/// How long the broadcast has been live, ticking every second.
struct LiveTimer: View {
    let since: TimeInterval
    var font: Font = .caption2
    var color: Color = .white

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { _ in
            let elapsed = formatDuration(millis: Int64((ProcessInfo.processInfo.systemUptime - since) * 1_000))
            Text(elapsed)
                .font(font.monospacedDigit())
                .foregroundStyle(color)
                .accessibilityLabel(tr("stream_time", elapsed))
        }
    }
}

// MARK: - Themed surfaces (guide, key screen, details)

struct BridgeCard<Content: View>: View {
    var padding: EdgeInsets = EdgeInsets(top: 20, leading: 20, bottom: 20, trailing: 20)
    var spacing: CGFloat = 16
    @ViewBuilder let content: Content
    @Environment(\.palette) private var palette

    var body: some View {
        VStack(alignment: .leading, spacing: spacing) { content }
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .foregroundStyle(palette.text)
            .background(palette.card, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 20, style: .continuous).strokeBorder(palette.border, lineWidth: 1))
    }
}

struct SectionHeader: View {
    let title: String

    var body: some View {
        Text(title)
            .font(.subheadline.weight(.semibold))
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityAddTraits(.isHeader)
    }
}

struct DetailRow: View {
    let label: String
    let value: String
    @Environment(\.palette) private var palette

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Text(label)
                .foregroundStyle(palette.muted)
                .frame(maxWidth: .infinity, alignment: .leading)
            Text(value)
                .foregroundStyle(palette.text)
                .multilineTextAlignment(.trailing)
                .frame(maxWidth: .infinity, alignment: .trailing)
        }
        .font(.subheadline)
        .accessibilityElement(children: .combine)
    }
}

/// Soft accent box for short explanations (desktop .callout).
struct TipBox: View {
    let text: String
    var systemImage = "lightbulb"
    @Environment(\.palette) private var palette

    var body: some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: systemImage).font(.subheadline)
            Text(text).font(.subheadline)
        }
        .foregroundStyle(palette.onAccentSoft)
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(palette.accentSoft, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }
}

struct AlertBanner: View {
    let title: String
    var message: String?
    @Environment(\.palette) private var palette

    var body: some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: "exclamationmark.circle").foregroundStyle(palette.dangerText)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(palette.dangerText)
                if let message { Text(message).font(.subheadline).foregroundStyle(palette.text) }
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(palette.dangerSoft, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .accessibilityElement(children: .combine)
    }
}

struct PrimaryButton: View {
    let title: String
    var systemImage: String?
    var enabled = true
    var fill: Color?
    var onFill: Color = .white
    let action: () -> Void
    @Environment(\.palette) private var palette

    var body: some View {
        Button(action: action) {
            HStack(spacing: 8) {
                if let systemImage { Image(systemName: systemImage) }
                Text(title).font(.headline)
            }
            .frame(maxWidth: .infinity, minHeight: 54)
            .foregroundStyle(enabled ? onFill : palette.muted)
            .background(enabled ? fill ?? palette.action : palette.fieldStrong, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
    }
}

/// One choice in a list of them, with an optional line under its name saying what it means.
struct OptionCard: View {
    let label: String
    var hint: String?
    let selected: Bool
    let action: () -> Void
    @Environment(\.palette) private var palette
    @Environment(\.isEnabled) private var enabled

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 12, style: .continuous)
        Button(action: action) {
            HStack(spacing: 12) {
                Image(systemName: selected ? "largecircle.fill.circle" : "circle")
                    .font(.title3)
                    .foregroundStyle(selected ? palette.accent : palette.faint)
                VStack(alignment: .leading, spacing: 2) {
                    Text(label).font(.subheadline.weight(.semibold)).foregroundStyle(palette.text)
                    if let hint { Text(hint).font(.footnote).foregroundStyle(palette.muted) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .multilineTextAlignment(.leading)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(selected ? palette.accentSoft : palette.field, in: shape)
            .overlay(shape.strokeBorder(selected ? palette.accent : palette.border, lineWidth: 1))
            .contentShape(shape)
            .opacity(enabled ? 1 : 0.5)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? [.isSelected] : [])
    }
}

/// The colour a platform's settings screen marks its choices and its Save button with.
struct PlatformAccent {
    let fill: Color
    let onFill: Color

    static func of(_ kind: DestinationKind, _ palette: BridgePalette) -> PlatformAccent {
        switch kind {
        case .facebook: PlatformAccent(fill: Color(hex: 0x0866FF), onFill: .white)
        // YouTube's own controls are near-black on light and near-white on dark.
        default: PlatformAccent(fill: palette.text, onFill: palette.background)
        }
    }
}

/// A few short choices side by side in one pill, so a settings screen fits without scrolling.
/// Nothing is chosen while `selected` is nil.
struct SegmentedChoice<Value: Hashable>: View {
    let options: [Value]
    let selected: Value?
    let accent: PlatformAccent
    let label: (Value) -> String
    var icon: ((Value) -> String)?
    let select: (Value) -> Void
    @Environment(\.palette) private var palette
    @Environment(\.isEnabled) private var enabled

    var body: some View {
        HStack(spacing: 4) {
            ForEach(options, id: \.self) { option in
                let chosen = option == selected
                Button { select(option) } label: {
                    HStack(spacing: 6) {
                        if let icon { Image(systemName: icon(option)).font(.subheadline) }
                        Text(label(option))
                            .font(.subheadline.weight(.semibold))
                            .multilineTextAlignment(.center)
                            .lineLimit(2)
                            .minimumScaleFactor(0.85)
                    }
                    .foregroundStyle(chosen ? accent.onFill : palette.text)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 6)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .frame(minHeight: 44)
                    .background(chosen ? accent.fill : .clear, in: Capsule())
                    .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(chosen ? [.isSelected] : [])
            }
        }
        .fixedSize(horizontal: false, vertical: true)
        .padding(4)
        .background(palette.field, in: Capsule())
        .overlay(Capsule().strokeBorder(palette.border, lineWidth: 1))
        .opacity(enabled ? 1 : 0.5)
    }
}

/// One group of settings: an icon, a title and a line saying what it does, then the control.
struct SettingsBlock<Content: View>: View {
    let icon: String
    let title: String
    var subtitle: String?
    @ViewBuilder let content: () -> Content
    @Environment(\.palette) private var palette

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 14) {
                Image(systemName: icon)
                    .font(.title3)
                    .foregroundStyle(palette.text)
                    .frame(width: 44, height: 44)
                    .background(palette.field, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.headline).accessibilityAddTraits(.isHeader)
                    if let subtitle { Text(subtitle).font(.footnote).foregroundStyle(palette.muted) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            content()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// The thin line between two settings blocks.
struct SectionDivider: View {
    @Environment(\.palette) private var palette
    var body: some View { Rectangle().fill(palette.border).frame(height: 1) }
}

/// The soft wave behind a connected platform's heading.
private struct HeaderWave: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        path.move(to: CGPoint(x: 0, y: rect.height * 0.55))
        path.addCurve(to: CGPoint(x: rect.width, y: rect.height * 0.25),
                      control1: CGPoint(x: rect.width * 0.3, y: rect.height * 1.15),
                      control2: CGPoint(x: rect.width * 0.65, y: rect.height * 0.1))
        path.addLine(to: CGPoint(x: rect.width, y: rect.height))
        path.addLine(to: CGPoint(x: 0, y: rect.height))
        path.closeSubpath()
        return path
    }
}

/// A platform screen's heading. Before an account is connected it explains what connecting does;
/// after that it is one row, the platform's tile beside its name, over a soft wave.
struct PlatformHeader: View {
    let kind: DestinationKind
    let name: String
    let help: String
    let subtitle: String
    let compact: Bool
    @Environment(\.palette) private var palette

    var body: some View {
        if compact {
            HStack(spacing: 16) {
                PlatformTile(kind: kind, size: 56)
                VStack(alignment: .leading, spacing: 2) {
                    Text(name).font(.title2.weight(.bold)).accessibilityAddTraits(.isHeader)
                    Text(subtitle).font(.subheadline).foregroundStyle(palette.muted)
                }
            }
            .padding(.vertical, 20)
            .frame(maxWidth: .infinity)
            .background(HeaderWave().fill(palette.border.opacity(0.45)))
        } else {
            VStack(spacing: 16) {
                PlatformTile(kind: kind, size: 64)
                VStack(spacing: 6) {
                    Text(name).font(.title2.weight(.semibold)).accessibilityAddTraits(.isHeader)
                    Text(help).font(.subheadline).foregroundStyle(palette.muted).multilineTextAlignment(.center)
                }
            }
        }
    }
}

/// Steps in order, each after a round number.
struct NumberedSteps: View {
    let steps: [String]
    @Environment(\.palette) private var palette

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            ForEach(Array(steps.enumerated()), id: \.offset) { index, step in
                HStack(alignment: .top, spacing: 12) {
                    Text("\(index + 1)")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(palette.onAccentSoft)
                        .frame(width: 24, height: 24)
                        .background(palette.accentSoft, in: Circle())
                    Text(step).font(.subheadline).foregroundStyle(palette.text)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.top, 2)
                }
                .accessibilityElement(children: .combine)
            }
        }
    }
}

/// "How it works", with its steps, for a platform the app connects itself.
struct HowItWorksCard: View {
    let steps: [String]

    var body: some View {
        BridgeCard(spacing: 14) {
            SectionHeader(title: tr("how_it_works"))
            NumberedSteps(steps: steps)
        }
    }
}
