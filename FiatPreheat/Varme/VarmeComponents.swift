import SwiftUI

// Varme's components. Each matches a card in the published design system.

// MARK: - Buttons

/// The white pill button, 60 pt (64 in the hero). `prominent: false` is the raised secondary.
struct VButton: View {
    let title: Text
    var icon: String? = nil
    var prominent = true
    var height: CGFloat = V.buttonHeight
    var tint: Color? = nil
    var loading = false
    /// iOS glass with a white tint, for the main action in a sheet.
    var glass = false
    /// The glass's tint, when it isn't white.
    var glassTint: Color = V.text
    /// Text and icon on the glass: dark on white glass, light on a see-through tint.
    var glassInk: Color = V.ground
    /// A soft light across the top of the glass, so a see-through tint still reads as glass.
    var glassSheen = false
    let action: () -> Void

    init(title: LocalizedStringKey, icon: String? = nil, prominent: Bool = true, height: CGFloat = V.buttonHeight,
         tint: Color? = nil, loading: Bool = false, glass: Bool = false, glassTint: Color = V.text,
         glassInk: Color = V.ground, glassSheen: Bool = false, action: @escaping () -> Void) {
        self.title = Text(title); self.icon = icon; self.prominent = prominent; self.height = height
        self.tint = tint; self.loading = loading; self.glass = glass; self.glassTint = glassTint
        self.glassInk = glassInk; self.glassSheen = glassSheen; self.action = action
    }

    /// A title that is already a finished String (localised where it was made).
    @_disfavoredOverload
    init<S: StringProtocol>(title: S, icon: String? = nil, prominent: Bool = true, height: CGFloat = V.buttonHeight,
         tint: Color? = nil, loading: Bool = false, glass: Bool = false, glassTint: Color = V.text,
         glassInk: Color = V.ground, glassSheen: Bool = false, action: @escaping () -> Void) {
        self.title = Text(verbatim: String(title)); self.icon = icon; self.prominent = prominent; self.height = height
        self.tint = tint; self.loading = loading; self.glass = glass; self.glassTint = glassTint
        self.glassInk = glassInk; self.glassSheen = glassSheen; self.action = action
    }

    var body: some View {
        if glass { glassBody } else { solidBody }
    }

    private var glassBody: some View {
        Button(action: action) {
            HStack(spacing: 10) {
                if loading { ProgressView().controlSize(.small).tint(glassInk) }
                else if let icon { PhIcon(name: icon, size: 20) }
                title.font(V.button)
            }
            .foregroundStyle(glassInk)
            .frame(maxWidth: .infinity)
            .frame(height: height)
            .glassCapsule(tint: glassTint)
            .overlay { if glassSheen { GlassSheen() } }
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
    }

    private var solidBody: some View {
        Button(action: action) {
            HStack(spacing: 10) {
                if loading { ProgressView().controlSize(.small).tint(tint ?? (prominent ? V.ground : V.text)) }
                else if let icon { PhIcon(name: icon, size: 20) }
                title.font(prominent ? V.button : V.body)
            }
            .foregroundStyle(tint ?? (prominent ? V.ground : V.text))
            .frame(maxWidth: .infinity)
            .frame(height: height)
            .background(Capsule().fill(prominent ? V.text : V.raised))
            .overlay(Capsule().strokeBorder(V.raised, lineWidth: prominent ? 0 : 1))
            .contentShape(Capsule())
        }
        .buttonStyle(PressStyle())
    }
}

/// Buttons give slightly under the finger.
struct PressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.97 : 1)
            .opacity(configuration.isPressed ? 0.85 : 1)
            .animation(.easeOut(duration: 0.15), value: configuration.isPressed)
            .onChange(of: configuration.isPressed) { _, pressed in if pressed { Haptics.tap() } }
    }
}

/// A 36 pt round close button for sheet headers.
struct VCloseButton: View {
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            PhIcon(name: "x", size: 18)
                .foregroundStyle(V.text)
                .frame(width: 44, height: 44)
                .glassCircle()
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Close")
    }
}

/// A round raised button holding one icon: the time stepper, the sheet actions.
struct VRoundButton: View {
    let icon: String
    let label: LocalizedStringKey
    var size: CGFloat = 56
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            PhIcon(name: icon, size: size * 0.4)
                .foregroundStyle(V.text)
                .frame(width: size, height: size)
                .background(Circle().fill(V.surface))
                .overlay(Circle().strokeBorder(V.raised, lineWidth: 1))
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(label)
    }
}

// MARK: - Sheet header

struct VSheetHeader: View {
    let eyebrow: LocalizedStringKey
    let title: Text
    var subtitle: String? = nil
    /// A round button beside Close, for the sheet's one extra action (a favourite's star).
    var accessory: AnyView? = nil
    let onClose: () -> Void

    init(eyebrow: LocalizedStringKey, title: LocalizedStringKey, subtitle: String? = nil, accessory: AnyView? = nil, onClose: @escaping () -> Void) {
        self.eyebrow = eyebrow; self.title = Text(title); self.subtitle = subtitle; self.accessory = accessory; self.onClose = onClose
    }

    /// A title that is already a finished String (a car name, an address, a localised sentence).
    @_disfavoredOverload
    init<S: StringProtocol>(eyebrow: LocalizedStringKey, title: S, subtitle: String? = nil, accessory: AnyView? = nil, onClose: @escaping () -> Void) {
        self.eyebrow = eyebrow; self.title = Text(verbatim: String(title)); self.subtitle = subtitle; self.accessory = accessory; self.onClose = onClose
    }

    var body: some View {
        VStack(spacing: 0) {
            Capsule().fill(V.outline).frame(width: 40, height: 4).padding(.top, 10)
            HStack(alignment: .top, spacing: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(eyebrow).eyebrowStyle()
                    title.font(V.title).foregroundStyle(V.text)
                        .fixedSize(horizontal: false, vertical: true)
                    if let subtitle { Text(verbatim: subtitle).font(V.label).foregroundStyle(V.textMuted) }
                }
                Spacer(minLength: 8)
                if let accessory { accessory }
                VCloseButton(action: onClose)
            }
            .padding(.horizontal, V.gutter)
            .padding(.top, 14)
        }
    }
}

/// Sheet chrome: surface, 32 pt top corners, a hairline.
extension View {
    func varmeSheet(_ detents: Set<PresentationDetent> = [.large]) -> some View {
        presentationDetents(detents)
            .presentationBackground(V.surface)
            .presentationCornerRadius(V.radiusSheet)
            .presentationDragIndicator(.hidden)
    }
}

// MARK: - Switch

/// The system switch, green when on, so it slides, bounces and sounds like every other iOS switch.
struct VSwitch: View {
    @Binding var isOn: Bool

    var body: some View {
        Toggle("", isOn: $isOn.animation(.snappy(duration: 0.25)))
            .labelsHidden()
            .tint(V.positive)
            .fixedSize()
    }
}

/// A 56 pt raised row with a label on the left and a switch on the right. No helper text.
struct VSwitchRow: View {
    let title: LocalizedStringKey
    var detail: LocalizedStringKey? = nil
    @Binding var isOn: Bool

    var body: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(V.body).foregroundStyle(V.text)
                if let detail { Text(detail).font(V.label).foregroundStyle(V.textMuted) }
            }
            Spacer()
            VSwitch(isOn: $isOn)
        }
        .padding(.leading, 18).padding(.trailing, 12)
        .frame(minHeight: 56)
        .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))
        .contentShape(Rectangle())
        .onTapGesture { Haptics.select(); withAnimation(.snappy(duration: 0.25)) { isOn.toggle() } }
    }
}

// MARK: - Cards

struct VCard<Content: View>: View {
    var fill: Color = V.surface
    @ViewBuilder let content: Content
    var body: some View {
        content
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(fill))
            .overlay(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).strokeBorder(V.raised, lineWidth: 1))
    }
}

// MARK: - Toast

/// What the last command did, said once at the foot of the screen.
struct VToast: View {
    let title: String
    var detail: String? = nil
    var isError = false

    var body: some View {
        HStack(spacing: 10) {
            Circle().fill(isError ? V.danger : V.positive).frame(width: 8, height: 8)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(V.body).foregroundStyle(V.text)
                if let detail { Text(detail).font(V.label).foregroundStyle(V.textMuted).fixedSize(horizontal: false, vertical: true) }
            }
        }
        .padding(.horizontal, 16).padding(.vertical, 12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).fill(V.raised))
        .overlay(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).strokeBorder(V.outline, lineWidth: 1))
        .padding(.horizontal, V.gutter)
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }
}

// MARK: - Rolling digits

/// Text whose changed characters slide in: from below when the value went up, from above when down.
struct RollingText: View {
    let text: String
    let font: Font
    var up = true

    var body: some View {
        HStack(spacing: 0) {
            ForEach(Array(text.enumerated()), id: \.offset) { _, ch in
                Text(String(ch))
                    .font(font)
                    .transition(.asymmetric(
                        insertion: .move(edge: up ? .bottom : .top).combined(with: .opacity),
                        removal: .move(edge: up ? .top : .bottom).combined(with: .opacity)))
                    .id(ch)
            }
        }
        .clipped()
        .animation(.timingCurve(0.2, 0.8, 0.2, 1, duration: 0.42), value: text)
    }
}

/// A settings row you type into: the name on the left, the value on the right, and a tap anywhere
/// on the row puts the cursor in it.
struct VTextRow: View {
    let title: LocalizedStringKey
    @Binding var text: String
    var caps = false
    @FocusState private var focused: Bool

    init(title: LocalizedStringKey, text: Binding<String>, caps: Bool = false) {
        self.title = title; self._text = text; self.caps = caps
    }

    /// A title that is already a finished String.
    @_disfavoredOverload
    init<S: StringProtocol>(title: S, text: Binding<String>, caps: Bool = false) {
        self.title = LocalizedStringKey(String(title)); self._text = text; self.caps = caps
    }

    var body: some View {
        HStack(spacing: 12) {
            Text(title).font(V.body).foregroundStyle(V.textMuted).fixedSize()
            TextField(title, text: spaced)
                .font(V.body).foregroundStyle(V.text)
                .multilineTextAlignment(.trailing)
                .textInputAutocapitalization(caps ? .characters : .words)
                .autocorrectionDisabled()
                .focused($focused)
            PhIcon(name: "pencil-simple", size: 14).foregroundStyle(focused ? V.text : V.textFaint)
        }
        .padding(.horizontal, 18).frame(height: 56)
        .background(Color.clear.contentShape(Rectangle()).onTapGesture { focused = true })
    }

    /// A right-aligned field doesn't draw a space typed at the end, so the cursor looks stuck.
    /// While editing, spaces are shown as no-break spaces, which it does draw.
    private var spaced: Binding<String> {
        Binding(
            get: { text.replacingOccurrences(of: " ", with: "\u{00A0}") },
            set: { text = $0.replacingOccurrences(of: "\u{00A0}", with: " ") }
        )
    }
}

/// A settings row with a short list of choices: the name on the left, the choice and a chevron on
/// the right, the native menu on tap.
struct VMenuRow<Value: Hashable>: View {
    let title: LocalizedStringKey
    let options: [(value: Value, label: LocalizedStringKey)]
    @Binding var selection: Value

    var body: some View {
        HStack(spacing: 8) {
            Text(title).font(V.body).foregroundStyle(V.textMuted)
            Spacer()
            // Only the value is the menu button, so the menu opens from it, not from the whole row.
            Menu {
                Picker(title, selection: $selection) {
                    ForEach(options, id: \.value) { Text($0.label).tag($0.value) }
                }
            } label: {
                HStack(spacing: 6) {
                    Text(options.first { $0.value == selection }?.label ?? "").font(V.body).foregroundStyle(V.text)
                        .contentTransition(.identity)
                    PhIcon(name: "caret-down", size: 12).foregroundStyle(V.textMuted)
                }
                .frame(height: 44)
                .contentShape(Rectangle())
            }
            .menuIndicator(.hidden)
        }
        .padding(.horizontal, 18).frame(height: 56)
        .onChange(of: selection) { _, _ in Haptics.select() }
    }
}

// MARK: - Glass

extension View {
    /// The system's Liquid Glass in a circle, frosted material before iOS 26.
    @ViewBuilder func glassCircle() -> some View {
        if #available(iOS 26.0, *) {
            glassEffect(.regular.interactive(), in: .circle)
        } else {
            background(Circle().fill(.ultraThinMaterial))
        }
    }

    /// Liquid Glass in a capsule, optionally tinted; frosted material before iOS 26.
    @ViewBuilder func glassCapsule(tint: Color?) -> some View {
        if #available(iOS 26.0, *) {
            glassEffect(tint.map { .regular.tint($0).interactive() } ?? .regular.interactive(), in: .capsule)
        } else {
            background(Capsule().fill(.ultraThinMaterial).overlay(Capsule().fill((tint ?? .clear).opacity(0.85))))
        }
    }

    /// Liquid Glass in the card shape, for tiles that are buttons (unlike the read-only ones).
    @ViewBuilder func glassTile(tint: Color? = nil) -> some View {
        let shape = RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous)
        if #available(iOS 26.0, *) {
            glassEffect(tint.map { .regular.tint($0.opacity(0.25)).interactive() } ?? .regular.interactive(), in: shape)
        } else {
            background(shape.fill(.ultraThinMaterial).overlay(shape.fill((tint ?? .clear).opacity(0.12))))
        }
    }
}

/// A soft light across the top of a capsule and a bright upper edge, so a tinted glass still reads
/// as glass rather than a solid fill. Shared by Heat cabin and the slider's knob.
struct GlassSheen: View {
    var body: some View {
        Capsule().fill(LinearGradient(colors: [.white.opacity(0.22), .white.opacity(0.04), .clear],
                                      startPoint: .top, endPoint: .bottom))
            .overlay(Capsule().strokeBorder(LinearGradient(colors: [.white.opacity(0.35), .white.opacity(0.05)],
                                                           startPoint: .top, endPoint: .bottom), lineWidth: 1))
            .allowsHitTesting(false)
    }
}
