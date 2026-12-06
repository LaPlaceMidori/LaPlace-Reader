import LaPlaceCore
import LaPlaceServices
import LaPlaceUI
import SwiftUI

/// Floating Liquid Glass "now playing" pill for active Text-to-Speech narration inside the Reader window.
/// Collapsed: waveform, chapter + current sentence, transport, speed & sleep chips.
/// Expanded (in place): speed / volume / engine / voice / sleep-timer cards.
public struct TTSFloatingBarView: View {
    public let tts: TTSCoordinator
    public let ttsPrefs: TTSPreferences
    public let eInkMode: Bool
    public let onClose: () -> Void

    @DSAmbient private var ambient

    @State private var isExpanded: Bool = false
    @State private var availableVoices: [TTSVoiceInfo] = []
    @State private var isLoadingVoices: Bool = false
    @State private var sleepMinutesDraft: Double = 15

    public init(
        tts: TTSCoordinator,
        ttsPrefs: TTSPreferences,
        eInkMode: Bool = false,
        onClose: @escaping () -> Void
    ) {
        self.tts = tts
        self.ttsPrefs = ttsPrefs
        self.eInkMode = eInkMode
        self.onClose = onClose
    }

    private var animationsEnabled: Bool { !eInkMode && !ambient.still }
    private var expandAnimation: Animation? {
        animationsEnabled ? .spring(response: 0.42, dampingFraction: 0.86) : nil
    }
    private var isBuffering: Bool { tts.state.status == .buffering }
    private var hasError: Bool { !(tts.state.errorMessage ?? "").isEmpty }

    // MARK: Body

    public var body: some View {
        Group {
            if isExpanded {
                expandedBody
                    .frame(width: 380)
            } else {
                collapsedBody
            }
        }
        .readerGlass(
            in: RoundedRectangle(cornerRadius: isExpanded ? Theme.Radius.sheet : 30, style: .continuous),
            eInk: eInkMode
        )
        .animation(expandAnimation, value: isExpanded)
        .animation(expandAnimation, value: tts.state.sleepTimerEndDate != nil)
        .accessibilityElement(children: .contain)
        .accessibilityLabel("朗读控制")
    }

    // MARK: Collapsed pill

    private var collapsedBody: some View {
        HStack(spacing: Theme.Space.s) {
            statusIndicator

            titleBlock(maxWidth: 190, lines: 1)

            transport(prominentSize: 36)

            speedChip

            sleepChip

            expandToggle

            stopButton
        }
        .padding(.horizontal, Theme.Space.m)
        .padding(.vertical, Theme.Space.s + 2)
        .transition(.opacity)
    }

    // MARK: Expanded card

    private var expandedBody: some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            HStack(spacing: Theme.Space.s + 2) {
                statusIndicator
                titleBlock(maxWidth: .infinity, lines: 2)
                expandToggle
                stopButton
            }

            HStack {
                Spacer(minLength: 0)
                transport(prominentSize: 44)
                Spacer(minLength: 0)
            }

            ViewThatFits(in: .vertical) {
                controlCards
                ScrollView(.vertical, showsIndicators: false) {
                    controlCards
                }
                .frame(maxHeight: 320)
            }
        }
        .padding(Theme.Space.m + 4)
        .transition(.opacity)
        .task {
            if let endDate = tts.state.sleepTimerEndDate {
                let mins = Self.remainingMinutes(until: endDate, now: .now)
                sleepMinutesDraft = Double(min(60, max(5, ((mins + 2) / 5) * 5)))
            }
            await loadVoices(for: tts.activeEngine)
        }
    }

    private var controlCards: some View {
        VStack(spacing: Theme.Space.s) {
            playbackCard
            voiceCard
            sleepCard
        }
    }

    // MARK: Shared pieces

    @ViewBuilder
    private var statusIndicator: some View {
        Group {
            if isBuffering {
                ProgressView()
                    .controlSize(.small)
                    .frame(width: 20, height: 20)
            } else {
                ReaderWaveform(isActive: tts.isPlaying, eInk: eInkMode)
            }
        }
        .frame(width: 24, height: 24)
    }

    private func titleBlock(maxWidth: CGFloat, lines: Int) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(tts.currentChapterTitle.isEmpty ? "正在朗读" : tts.currentChapterTitle)
                .font(.system(size: 11, weight: .semibold))
                .foregroundStyle(.secondary)
                .lineLimit(1)

            Text(statusSubtitle)
                .font(.system(size: 13))
                .foregroundStyle(hasError ? Theme.danger : Color.primary)
                .lineLimit(lines)
                .fixedSize(horizontal: false, vertical: lines > 1)
        }
        .frame(maxWidth: maxWidth, alignment: .leading)
    }

    private func transport(prominentSize: CGFloat) -> some View {
        HStack(spacing: Theme.Space.xs) {
            Button {
                tts.previousSentence()
            } label: {
                Image(systemName: "backward.fill")
            }
            .buttonStyle(ReaderIconButtonStyle(size: 32, eInk: eInkMode))
            .help("上一句")
            .accessibilityLabel("上一句")

            Button {
                tts.togglePlayPause()
            } label: {
                Image(systemName: tts.isPlaying ? "pause.fill" : "play.fill")
                    .font(.system(size: prominentSize * 0.4, weight: .semibold))
                    .contentTransition(.symbolEffect(.replace))
            }
            .buttonStyle(TTSPlayButtonStyle(size: prominentSize, eInk: eInkMode))
            .help(tts.isPlaying ? "暂停" : "播放")
            .accessibilityLabel(tts.isPlaying ? "暂停" : "播放")

            Button {
                tts.nextSentence()
            } label: {
                Image(systemName: "forward.fill")
            }
            .buttonStyle(ReaderIconButtonStyle(size: 32, eInk: eInkMode))
            .help("下一句")
            .accessibilityLabel("下一句")
        }
    }

    private var speedChip: some View {
        Button {
            isExpanded = true
        } label: {
            Text(Self.rateText(tts.state.rate))
                .font(.system(size: 12, weight: .semibold, design: .rounded).monospacedDigit())
                .contentTransition(.numericText())
                .foregroundStyle(Color.primary.opacity(0.88))
                .padding(.horizontal, Theme.Space.s + 2)
                .frame(minHeight: 28)
                .modifier(TTSChipSurface(eInk: eInkMode, isActive: false))
        }
        .buttonStyle(.plain)
        .help("语速与音色")
        .accessibilityLabel("语速 \(Self.rateText(tts.state.rate))，展开语速与音色设置")
    }

    @ViewBuilder
    private var sleepChip: some View {
        let endDate = tts.state.sleepTimerEndDate
        Button {
            isExpanded = true
        } label: {
            HStack(spacing: Theme.Space.xs) {
                Image(systemName: endDate != nil ? "moon.zzz.fill" : "moon.zzz")
                    .font(.system(size: 12, weight: .medium))
                if let endDate {
                    TimelineView(.periodic(from: .now, by: 15)) { context in
                        Text("\(Self.remainingMinutes(until: endDate, now: context.date)) 分钟")
                            .font(.system(size: 12, weight: .semibold, design: .rounded).monospacedDigit())
                    }
                }
            }
            .foregroundStyle(endDate != nil && !eInkMode ? ambient.accent : Color.primary.opacity(0.72))
            .padding(.horizontal, endDate != nil ? Theme.Space.s + 2 : Theme.Space.s)
            .frame(minWidth: 28, minHeight: 28)
            .modifier(TTSChipSurface(eInk: eInkMode, isActive: endDate != nil))
        }
        .buttonStyle(.plain)
        .help("定时关闭")
        .accessibilityLabel(endDate != nil ? "定时关闭已开启，展开设置" : "定时关闭，展开设置")
    }

    private var expandToggle: some View {
        Button {
            isExpanded.toggle()
        } label: {
            Image(systemName: "chevron.up")
                .font(.system(size: 12, weight: .medium))
                .rotationEffect(.degrees(isExpanded ? 180 : 0))
        }
        .buttonStyle(ReaderIconButtonStyle(size: 28, eInk: eInkMode))
        .help(isExpanded ? "收起" : "展开")
        .accessibilityLabel(isExpanded ? "收起朗读设置" : "展开朗读设置")
    }

    private var stopButton: some View {
        Button {
            tts.stop()
            onClose()
        } label: {
            Image(systemName: "stop.fill")
                .font(.system(size: 12, weight: .medium))
        }
        .buttonStyle(ReaderIconButtonStyle(size: 28, eInk: eInkMode))
        .help("停止朗读")
        .accessibilityLabel("停止朗读")
    }

    private var statusSubtitle: String {
        if let err = tts.state.errorMessage, !err.isEmpty {
            return err
        }
        if !tts.state.currentSentenceText.isEmpty {
            return tts.state.currentSentenceText
        }
        switch tts.state.status {
        case .buffering: return "正在合成语音…"
        case .paused: return "已暂停"
        case .playing: return "正在播放"
        case .stopped: return "已停止"
        }
    }

    // MARK: Cards

    private var playbackCard: some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            ReaderSectionLabel("朗读参数", systemImage: "gauge.with.needle")

            VStack(alignment: .leading, spacing: Theme.Space.s + 2) {
                DSSliderRow(
                    title: "语速",
                    value: Binding(
                        get: { tts.state.rate },
                        set: { newRate in
                            ttsPrefs.rate = newRate
                            tts.setRate(newRate)
                        }
                    ),
                    in: 0.5...2.5,
                    step: 0.05,
                    valueText: Self.rateText(tts.state.rate),
                    labelWidth: 44,
                    valueWidth: 52
                )

                HStack(spacing: 2) {
                    ForEach([0.75, 1.0, 1.25, 1.5, 2.0], id: \.self) { preset in
                        let selected = abs(tts.state.rate - preset) < 0.01
                        Button {
                            ttsPrefs.rate = preset
                            tts.setRate(preset)
                        } label: {
                            Text(Self.rateText(preset))
                                .font(.system(size: 12, weight: .semibold, design: .rounded).monospacedDigit())
                                .foregroundStyle(selected ? (eInkMode ? Color.primary : Color.white) : Color.primary.opacity(0.8))
                                .frame(maxWidth: .infinity, minHeight: 28)
                                .background {
                                    if selected {
                                        Capsule(style: .continuous)
                                            .fill(eInkMode ? Color.primary.opacity(0.12) : ambient.accent)
                                            .overlay {
                                                if eInkMode {
                                                    Capsule(style: .continuous).strokeBorder(Color.primary, lineWidth: 1)
                                                }
                                            }
                                    }
                                }
                                .contentShape(Capsule(style: .continuous))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("语速 \(Self.rateText(preset))")
                        .accessibilityAddTraits(selected ? .isSelected : [])
                    }
                }
                .padding(2)
                .background(Capsule(style: .continuous).fill(Color.primary.opacity(eInkMode ? 0 : 0.06)))
                .overlay(Capsule(style: .continuous).strokeBorder(Color.primary.opacity(eInkMode ? 0.6 : 0), lineWidth: 1))
                .animation(animationsEnabled ? .snappy(duration: 0.2) : nil, value: tts.state.rate)

                DSSliderRow(
                    title: "音量",
                    value: Binding(
                        get: { tts.state.volume },
                        set: { val in
                            ttsPrefs.volume = val
                            tts.setVolume(val)
                        }
                    ),
                    in: 0.0...1.0,
                    step: 0.05,
                    valueText: "\(Int((tts.state.volume * 100).rounded()))%",
                    labelWidth: 44,
                    valueWidth: 52
                )
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .readerCard(padding: Theme.Space.m, radius: Theme.Radius.control, eInk: eInkMode)
    }

    private var voiceCard: some View {
        VStack(alignment: .leading, spacing: Theme.Space.s) {
            ReaderSectionLabel("引擎与音色", systemImage: "person.wave.2")

            HStack(spacing: Theme.Space.s) {
                Text("引擎")
                    .font(.system(size: 13))
                    .foregroundStyle(.secondary)
                    .frame(width: 40, alignment: .leading)
                Spacer(minLength: 0)
                Picker("引擎", selection: Binding(
                    get: { tts.activeEngine },
                    set: { newEngine in
                        ttsPrefs.selectedEngine = newEngine
                        let cfg = ttsPrefs.config(for: newEngine)
                        tts.configure(engine: newEngine, backendConfig: cfg)
                        Task { await loadVoices(for: newEngine) }
                    }
                )) {
                    ForEach(TTSEngineKind.allCases, id: \.self) { kind in
                        Text(kind.displayName).tag(kind)
                    }
                }
                .labelsHidden()
                .pickerStyle(.menu)
                .frame(maxWidth: 220)
            }
            .frame(minHeight: 28)

            HStack(spacing: Theme.Space.s) {
                Text("音色")
                    .font(.system(size: 13))
                    .foregroundStyle(.secondary)
                    .frame(width: 40, alignment: .leading)
                Spacer(minLength: 0)
                if isLoadingVoices {
                    HStack(spacing: 6) {
                        ProgressView().controlSize(.small)
                        Text("正在加载音色…")
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                    }
                } else if !availableVoices.isEmpty {
                    let activeVoiceId = currentVoiceId
                    Picker("音色", selection: Binding(
                        get: { activeVoiceId },
                        set: { newVoice in
                            applyVoiceSelection(newVoice)
                        }
                    )) {
                        Text("默认音色").tag("")
                        ForEach(availableVoices) { voice in
                            Text("\(voice.name) (\(voice.languageCode))").tag(voice.id)
                        }
                    }
                    .labelsHidden()
                    .pickerStyle(.menu)
                    .frame(maxWidth: 220)
                } else {
                    Text("默认音色")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                }
            }
            .frame(minHeight: 28)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .readerCard(padding: Theme.Space.m, radius: Theme.Radius.control, eInk: eInkMode)
    }

    private var sleepCard: some View {
        let endDate = tts.state.sleepTimerEndDate
        return VStack(alignment: .leading, spacing: Theme.Space.s + 2) {
            HStack {
                ReaderSectionLabel("定时关闭", systemImage: endDate != nil ? "moon.zzz.fill" : "moon.zzz")
                if let endDate {
                    TimelineView(.periodic(from: .now, by: 1)) { context in
                        let remaining = max(0, Int(ceil(endDate.timeIntervalSince(context.date))))
                        Text("剩余 \(remaining / 60):\(String(format: "%02d", remaining % 60))")
                            .font(.system(size: 12, weight: .semibold, design: .rounded).monospacedDigit())
                            .foregroundStyle(eInkMode ? Color.primary : ambient.accent)
                    }
                } else {
                    Text("未开启")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                }
            }

            HStack(spacing: 6) {
                ForEach([0, 10, 15, 30, 45, 60], id: \.self) { mins in
                    let selected = (mins == 0 && endDate == nil)
                        || (mins > 0 && endDate != nil && Int(sleepMinutesDraft.rounded()) == mins)
                    Button {
                        sleepMinutesDraft = Double(mins)
                        applySleepTimer(minutes: mins)
                    } label: {
                        Text(mins == 0 ? "关闭" : "\(mins)")
                            .font(.system(size: 12, weight: .semibold, design: .rounded).monospacedDigit())
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(ReaderPillButtonStyle(isActive: selected, eInk: eInkMode))
                    .help(mins == 0 ? "关闭定时" : "\(mins) 分钟后停止朗读")
                    .accessibilityLabel(mins == 0 ? "关闭定时" : "\(mins) 分钟")
                }
            }

            DSSliderRow(
                title: "定时",
                value: $sleepMinutesDraft,
                in: 0...60,
                step: 5,
                valueText: Int(sleepMinutesDraft) == 0 ? "关闭" : "\(Int(sleepMinutesDraft)) 分钟",
                labelWidth: 44,
                valueWidth: 52,
                onEditingChanged: { editing in
                    if !editing {
                        applySleepTimer(minutes: Int(sleepMinutesDraft.rounded()))
                    }
                }
            )
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .readerCard(padding: Theme.Space.m, radius: Theme.Radius.control, eInk: eInkMode)
    }

    // MARK: Actions & helpers

    private func applySleepTimer(minutes: Int) {
        if minutes <= 0 {
            tts.cancelSleepTimer()
        } else {
            tts.setSleepTimer(minutes: minutes)
        }
    }

    private var currentVoiceId: String {
        if tts.activeEngine == .system {
            return ttsPrefs.systemVoiceId
        }
        return ttsPrefs.config(for: tts.activeEngine).voiceId
    }

    private func applyVoiceSelection(_ voiceId: String) {
        var cfg = ttsPrefs.config(for: tts.activeEngine)
        cfg.voiceId = voiceId
        if tts.activeEngine == .system {
            ttsPrefs.systemVoiceId = voiceId
        }
        ttsPrefs.setConfig(cfg)
        tts.updateBackendConfig(cfg)
    }

    @MainActor
    private func loadVoices(for engine: TTSEngineKind) async {
        isLoadingVoices = true
        defer { isLoadingVoices = false }
        if let fetched = try? await tts.availableVoices(for: engine) {
            availableVoices = fetched
        } else {
            availableVoices = []
        }
    }

    private static func remainingMinutes(until endDate: Date, now: Date) -> Int {
        max(0, Int(ceil(endDate.timeIntervalSince(now) / 60.0)))
    }

    /// "1×", "1.25×", "0.75×" — no trailing zeros, never loses the second decimal.
    private static func rateText(_ rate: Double) -> String {
        let rounded = (rate * 100).rounded() / 100
        var text = String(format: "%.2f", rounded)
        while text.hasSuffix("0") { text.removeLast() }
        if text.hasSuffix(".") { text.removeLast() }
        return text + "×"
    }
}

// MARK: - Private styling helpers

private struct TTSChipSurface: ViewModifier {
    let eInk: Bool
    let isActive: Bool

    @DSAmbient private var ambient

    private var flat: Bool { eInk || ambient.eInk }

    func body(content: Content) -> some View {
        content
            .background(
                Capsule(style: .continuous)
                    .fill(flat ? Color.clear : (isActive ? ambient.accentSelectionFill : Color.primary.opacity(0.07)))
            )
            .overlay {
                if flat {
                    Capsule(style: .continuous).strokeBorder(Color.primary, lineWidth: 1)
                }
            }
            .contentShape(Capsule(style: .continuous))
    }
}

/// Large circular accent play / pause button.
private struct TTSPlayButtonStyle: ButtonStyle {
    let size: CGFloat
    let eInk: Bool

    func makeBody(configuration: Configuration) -> some View {
        TTSPlayButtonBody(configuration: configuration, size: size, eInk: eInk)
    }
}

private struct TTSPlayButtonBody: View {
    let configuration: ButtonStyleConfiguration
    let size: CGFloat
    let eInk: Bool

    @DSAmbient private var ambient

    private var flat: Bool { eInk || ambient.eInk }

    var body: some View {
        configuration.label
            .foregroundStyle(flat ? Color.primary : Color.white)
            .frame(width: size, height: size)
            .background {
                if flat {
                    Circle().fill(Color.clear)
                } else {
                    Circle()
                        .fill(ambient.accentGradient)
                        .opacity(configuration.isPressed ? 0.82 : 1)
                }
            }
            .overlay {
                if flat {
                    Circle().strokeBorder(Color.primary, lineWidth: 1.5)
                }
            }
            .contentShape(Circle())
            .scaleEffect(configuration.isPressed && !flat ? 0.94 : 1)
            .animation(flat || ambient.still ? nil : .snappy(duration: 0.16), value: configuration.isPressed)
    }
}
