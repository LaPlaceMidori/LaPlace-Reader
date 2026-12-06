import AVFoundation
import Foundation
import LaPlaceCore

/// Native macOS `AVSpeechSynthesizer` TTS backend.
///
/// Fixes Anx Reader's P0 fresh-install crash (`No voice selected for TtsService.system`) by
/// gracefully falling back to the locale default voice whenever `voiceId` is empty or unavailable.
@MainActor
public final class SystemTTSBackend: NSObject {
    private let synthesizer = AVSpeechSynthesizer()
    private var activeCompletion: ((Bool) -> Void)?
    public var onWordRange: ((NSRange, String) -> Void)?
    public var onSentenceFinished: ((Bool) -> Void)?

    public override init() {
        super.init()
        synthesizer.delegate = self
    }

    public var isSpeaking: Bool {
        synthesizer.isSpeaking
    }

    public var isPaused: Bool {
        synthesizer.isPaused
    }

    /// Discovers all installed macOS system voices mapped to `TTSVoiceInfo`.
    public static func availableVoices() -> [TTSVoiceInfo] {
        AVSpeechSynthesisVoice.speechVoices()
            .map { voice in
                let qualityLabel: String
                switch voice.quality {
                case .premium: qualityLabel = "高品质"
                case .enhanced: qualityLabel = "增强"
                default: qualityLabel = "默认"
                }
                let genderLabel: String?
                switch voice.gender {
                case .female: genderLabel = "女声"
                case .male: genderLabel = "男声"
                default: genderLabel = nil
                }
                return TTSVoiceInfo(
                    id: voice.identifier,
                    name: voice.name,
                    languageCode: voice.language,
                    gender: genderLabel,
                    engine: .system,
                    quality: qualityLabel
                )
            }
            .sorted { lhs, rhs in
                if lhs.languageCode != rhs.languageCode {
                    return lhs.languageCode < rhs.languageCode
                }
                return lhs.name.localizedCaseInsensitiveCompare(rhs.name) == .orderedAscending
            }
    }

    /// Groups installed macOS voices by language code with localized display names.
    public static func voicesGroupedByLanguage(locale: Locale = Locale(identifier: "zh-Hans")) -> [(languageCode: String, displayName: String, voices: [TTSVoiceInfo])] {
        let grouped = Dictionary(grouping: availableVoices(), by: \.languageCode)
        return grouped.keys.sorted().map { code in
            let display = locale.localizedString(forIdentifier: code) ?? code
            return (languageCode: code, displayName: display, voices: grouped[code] ?? [])
        }
    }

    /// Resolves a voice identifier safely; falls back to best locale match and never fails on blank voice IDs.
    public static func resolveVoice(identifier: String?, preferredLanguage: String? = nil) -> AVSpeechSynthesisVoice? {
        let trimmed = identifier?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if !trimmed.isEmpty {
            if let exact = AVSpeechSynthesisVoice(identifier: trimmed) {
                return exact
            }
            if let byLang = AVSpeechSynthesisVoice(language: trimmed) {
                return byLang
            }
        }
        if let lang = preferredLanguage, !lang.isEmpty,
           let matched = AVSpeechSynthesisVoice(language: lang) {
            return matched
        }
        return AVSpeechSynthesisVoice(language: "zh-CN")
            ?? AVSpeechSynthesisVoice(language: Locale.current.identifier)
            ?? AVSpeechSynthesisVoice(language: "en-US")
            ?? AVSpeechSynthesisVoice.speechVoices().first
    }

    /// Maps unified playback rate (`0.5...2.5`, where `1.0` is normal) into `AVSpeechUtterance` rate bounds.
    public static func mapRate(_ rate: Double) -> Float {
        let clamped = min(max(rate, 0.25), 3.0)
        let defaultRate = Double(AVSpeechUtteranceDefaultSpeechRate)
        let minRate = Double(AVSpeechUtteranceMinimumSpeechRate)
        let maxRate = Double(AVSpeechUtteranceMaximumSpeechRate)
        if clamped <= 1.0 {
            let t = (clamped - 0.25) / 0.75
            return Float(minRate + t * (defaultRate - minRate))
        } else {
            let t = min((clamped - 1.0) / 1.5, 1.0)
            return Float(defaultRate + t * (maxRate - defaultRate))
        }
    }

    /// Speaks a single sentence and awaits completion (returns `true` if finished normally, `false` if cancelled).
    public func speak(
        text: String,
        voiceId: String?,
        rate: Double,
        pitch: Double,
        volume: Double,
        languageHint: String? = nil
    ) async -> Bool {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return true }

        // Cancel any previous utterance cleanly first
        if synthesizer.isSpeaking || synthesizer.isPaused {
            synthesizer.stopSpeaking(at: .immediate)
        }
        if let previous = activeCompletion {
            activeCompletion = nil
            previous(false)
        }

        let utterance = AVSpeechUtterance(string: trimmed)
        utterance.voice = Self.resolveVoice(identifier: voiceId, preferredLanguage: languageHint)
        utterance.rate = Self.mapRate(rate)
        utterance.pitchMultiplier = Float(min(max(pitch, 0.5), 2.0))
        utterance.volume = Float(min(max(volume, 0.0), 1.0))

        return await withCheckedContinuation { continuation in
            self.activeCompletion = { finishedNormally in
                continuation.resume(returning: finishedNormally)
            }
            self.synthesizer.speak(utterance)
        }
    }

    public func pause() {
        if synthesizer.isSpeaking {
            synthesizer.pauseSpeaking(at: .word)
        }
    }

    public func resume() {
        if synthesizer.isPaused {
            synthesizer.continueSpeaking()
        }
    }

    public func stop() {
        let pending = activeCompletion
        activeCompletion = nil
        if synthesizer.isSpeaking || synthesizer.isPaused {
            synthesizer.stopSpeaking(at: .immediate)
        }
        pending?(false)
    }
}

extension SystemTTSBackend: AVSpeechSynthesizerDelegate {
    nonisolated public func speechSynthesizer(
        _ synthesizer: AVSpeechSynthesizer,
        willSpeakRangeOfSpeechString characterRange: NSRange,
        utterance: AVSpeechUtterance
    ) {
        let spokenText = utterance.speechString
        Task { @MainActor [weak self] in
            self?.onWordRange?(characterRange, spokenText)
        }
    }

    nonisolated public func speechSynthesizer(
        _ synthesizer: AVSpeechSynthesizer,
        didFinish utterance: AVSpeechUtterance
    ) {
        Task { @MainActor [weak self] in
            guard let self else { return }
            let completion = self.activeCompletion
            self.activeCompletion = nil
            completion?(true)
            self.onSentenceFinished?(true)
        }
    }

    nonisolated public func speechSynthesizer(
        _ synthesizer: AVSpeechSynthesizer,
        didCancel utterance: AVSpeechUtterance
    ) {
        Task { @MainActor [weak self] in
            guard let self else { return }
            let completion = self.activeCompletion
            self.activeCompletion = nil
            completion?(false)
            self.onSentenceFinished?(false)
        }
    }
}
