import AppKit
import AVFoundation
import Foundation
import LaPlaceCore
import LaPlaceEngine
import MediaPlayer
import Observation

/// Unified native macOS TTS coordinator (`@Observable`, `@MainActor`).
///
/// Permanently solves Anx Reader's `#544` architectural flaw: sentence queues are built
/// directly in Swift from `ParsedBook` chapters (`book.sentences(...)`), requiring ZERO WebView
/// so narration never breaks across chapters or in the background!
///
/// Also integrates with macOS Control Center & media keys via `MPNowPlayingInfoCenter` and
/// `MPRemoteCommandCenter` (safely guarded so audio interruption / media commands NEVER auto-start
/// playback when already stopped), and properly cancels sleep timers on `stop()` and `deinit`.
@Observable
@MainActor
public final class TTSCoordinator {
    // MARK: - Observable State

    public private(set) var state: TTSPlaybackState = TTSPlaybackState()
    public private(set) var activeEngine: TTSEngineKind = .system
    public private(set) var backendConfigs: [TTSEngineKind: TTSBackendConfig] = [
        .system: TTSBackendConfig.defaultConfig(for: .system),
        .openai: TTSBackendConfig.defaultConfig(for: .openai),
        .azure: TTSBackendConfig.defaultConfig(for: .azure),
        .aliyun: TTSBackendConfig.defaultConfig(for: .aliyun)
    ]
    public private(set) var sentences: [BookSentence] = []
    public private(set) var currentQueueIndex: Int = 0
    public private(set) var activeWordRangeInSentence: NSRange?
    public private(set) var currentBookTitle: String = ""
    public private(set) var currentBookAuthor: String = ""
    public private(set) var currentChapterTitle: String = ""
    public private(set) var isPreviewing: Bool = false

    /// Called whenever the active spoken sentence changes, so the Reader view can highlight/scroll cleanly.
    @ObservationIgnored
    public var onActiveSentenceChanged: ((BookSentence) -> Void)?

    // MARK: - Dependencies & Internals

    @ObservationIgnored private let systemBackend = SystemTTSBackend()
    @ObservationIgnored private let onlinePipeline = OnlineTTSPipeline()
    @ObservationIgnored private let openAIBackend: OpenAITTSBackend
    @ObservationIgnored private let azureBackend: AzureTTSBackend
    @ObservationIgnored private let aliyunBackend: AliyunTTSBackend
    @ObservationIgnored private var currentBook: ParsedBook?
    @ObservationIgnored private var playbackTask: Task<Void, Never>?
    @ObservationIgnored private var sleepTimerTask: Task<Void, Never>?
    @ObservationIgnored private var remoteCommandTargets: [Any] = []
    @ObservationIgnored private var playbackSessionId: UInt64 = 0

    public var isPlaying: Bool { state.status == .playing || state.status == .buffering }
    public var isPaused: Bool { state.status == .paused }
    public var isStopped: Bool { state.status == .stopped }

    public var currentSentence: BookSentence? {
        guard currentQueueIndex >= 0, currentQueueIndex < sentences.count else { return nil }
        return sentences[currentQueueIndex]
    }

    public init(
        sessionFactory: NetworkSessionFactory = NetworkSessionFactory(),
        keychain: KeychainStore = .shared,
        enableRemoteMediaCommands: Bool = true
    ) {
        self.openAIBackend = OpenAITTSBackend(sessionFactory: sessionFactory, keychain: keychain)
        self.azureBackend = AzureTTSBackend(sessionFactory: sessionFactory, keychain: keychain)
        self.aliyunBackend = AliyunTTSBackend(sessionFactory: sessionFactory, keychain: keychain)

        self.systemBackend.onWordRange = { [weak self] range, _ in
            self?.activeWordRangeInSentence = range
        }

        if enableRemoteMediaCommands {
            configureRemoteCommandCenter()
        }
    }

    deinit {
        playbackTask?.cancel()
        sleepTimerTask?.cancel()
    }

    // MARK: - Configuration & Voice Discovery

    public func configure(
        engine: TTSEngineKind,
        backendConfig: TTSBackendConfig? = nil,
        rate: Double? = nil,
        pitch: Double? = nil,
        volume: Double? = nil
    ) {
        let engineChanged = (activeEngine != engine)
        activeEngine = engine
        if let backendConfig {
            backendConfigs[engine] = backendConfig
        }
        if let rate { state.rate = min(max(rate, 0.25), 3.0) }
        if let pitch { state.pitch = min(max(pitch, 0.5), 2.0) }
        if let volume {
            state.volume = min(max(volume, 0.0), 1.0)
            onlinePipeline.updateVolume(state.volume)
        }

        // If actively playing and engine/rate/pitch changed, restart from current sentence seamlessly
        if state.status == .playing && (engineChanged || rate != nil || pitch != nil || backendConfig != nil) {
            Task { await onlinePipeline.prefetchCache.invalidateAll() }
            restartFromCurrentSentence()
        }
    }

    public func updateBackendConfig(_ config: TTSBackendConfig) {
        backendConfigs[config.engine] = config
        if config.engine == activeEngine && state.status == .playing {
            Task { await onlinePipeline.prefetchCache.invalidateAll() }
            restartFromCurrentSentence()
        }
    }

    public func setRate(_ rate: Double) {
        state.rate = min(max(rate, 0.25), 3.0)
        if state.status == .playing {
            Task { await onlinePipeline.prefetchCache.invalidateAll() }
            restartFromCurrentSentence()
        }
    }

    public func setPitch(_ pitch: Double) {
        state.pitch = min(max(pitch, 0.5), 2.0)
        if state.status == .playing {
            Task { await onlinePipeline.prefetchCache.invalidateAll() }
            restartFromCurrentSentence()
        }
    }

    public func setVolume(_ volume: Double) {
        state.volume = min(max(volume, 0.0), 1.0)
        onlinePipeline.updateVolume(state.volume)
    }

    public func availableVoices(for engine: TTSEngineKind? = nil) async throws -> [TTSVoiceInfo] {
        let targetEngine = engine ?? activeEngine
        let cfg = backendConfigs[targetEngine] ?? TTSBackendConfig.defaultConfig(for: targetEngine)
        switch targetEngine {
        case .system:
            return SystemTTSBackend.availableVoices()
        case .openai:
            return try await openAIBackend.fetchVoices(config: cfg)
        case .azure:
            return try await azureBackend.fetchVoices(config: cfg)
        case .aliyun:
            return try await aliyunBackend.fetchVoices(config: cfg)
        }
    }

    public func systemVoicesGroupedByLanguage() -> [(languageCode: String, displayName: String, voices: [TTSVoiceInfo])] {
        SystemTTSBackend.voicesGroupedByLanguage()
    }

    /// Plays a short voice sample in Settings to test the currently selected engine & voice.
    public func previewVoice(
        sampleText: String = "欢迎使用 LaPlace 阅读。阅读是一场跨越时空的对话。",
        engine: TTSEngineKind? = nil,
        configOverride: TTSBackendConfig? = nil
    ) async throws {
        stop()
        isPreviewing = true
        defer { isPreviewing = false }

        let targetEngine = engine ?? activeEngine
        let cfg = configOverride ?? backendConfigs[targetEngine] ?? TTSBackendConfig.defaultConfig(for: targetEngine)

        switch targetEngine {
        case .system:
            _ = await systemBackend.speak(
                text: sampleText,
                voiceId: cfg.voiceId,
                rate: state.rate,
                pitch: state.pitch,
                volume: state.volume
            )
        case .openai, .azure, .aliyun:
            let backend = resolveOnlineBackend(for: targetEngine)
            let data = try await backend.synthesize(
                text: sampleText,
                config: cfg,
                rate: state.rate,
                pitch: state.pitch
            )
            _ = try await onlinePipeline.play(audioData: data, volume: state.volume)
        }
    }

    // MARK: - Playback Controls

    /// Starts narrating `book` from the specified chapter and UTF-16 character offset.
    public func start(
        book: ParsedBook,
        bookId: Int64,
        chapterIndex: Int = 0,
        characterOffset: Int = 0
    ) {
        stop(keepSleepTimer: true)

        self.currentBook = book
        self.currentBookTitle = book.title
        self.currentBookAuthor = book.author
        self.sentences = book.sentences(startingAtChapter: chapterIndex, characterOffset: characterOffset)
        self.currentQueueIndex = 0
        self.state.bookId = bookId
        self.state.errorMessage = nil

        guard !sentences.isEmpty else {
            state.status = .stopped
            state.errorMessage = "未在此书中找到可朗读的文本。"
            return
        }

        beginPlaybackLoop()
    }

    /// Click-sentence-to-toggle support (like Anx `#794`):
    /// If clicking the currently playing sentence, toggles pause/resume; otherwise jumps to that location.
    public func toggleOrSpeak(
        book: ParsedBook,
        bookId: Int64,
        chapterIndex: Int,
        characterOffset: Int
    ) {
        if state.bookId == bookId,
           let active = currentSentence,
           active.chapterIndex == chapterIndex,
           characterOffset >= active.characterOffset,
           characterOffset <= active.characterOffset + active.characterLength {
            togglePlayPause()
            return
        }
        start(book: book, bookId: bookId, chapterIndex: chapterIndex, characterOffset: characterOffset)
    }

    public func togglePlayPause() {
        switch state.status {
        case .playing, .buffering:
            pause()
        case .paused:
            resume()
        case .stopped:
            if currentBook != nil && !sentences.isEmpty {
                beginPlaybackLoop()
            }
        }
    }

    public func pause() {
        guard state.status == .playing || state.status == .buffering else { return }
        state.status = .paused
        if activeEngine == .system {
            systemBackend.pause()
        } else {
            onlinePipeline.pause()
        }
        updateNowPlayingInfo()
    }

    public func resume() {
        guard state.status == .paused else { return }
        state.status = .playing
        if activeEngine == .system {
            systemBackend.resume()
        } else {
            onlinePipeline.resume()
        }
        updateNowPlayingInfo()
    }

    public func nextSentence() {
        guard !sentences.isEmpty else { return }
        if currentQueueIndex + 1 < sentences.count {
            currentQueueIndex += 1
            restartFromCurrentSentence()
        } else {
            stop()
        }
    }

    public func previousSentence() {
        guard !sentences.isEmpty else { return }
        if currentQueueIndex > 0 {
            currentQueueIndex -= 1
            restartFromCurrentSentence()
        } else {
            restartFromCurrentSentence()
        }
    }

    public func nextChapter() {
        guard let current = currentSentence else { return }
        if let nextIdx = sentences.firstIndex(where: { $0.chapterIndex > current.chapterIndex }) {
            currentQueueIndex = nextIdx
            restartFromCurrentSentence()
        }
    }

    public func previousChapter() {
        guard let current = currentSentence else { return }
        if let prevIdx = sentences.firstIndex(where: { $0.chapterIndex == max(0, current.chapterIndex - 1) }) {
            currentQueueIndex = prevIdx
            restartFromCurrentSentence()
        } else if let book = currentBook, let bookId = state.bookId, current.chapterIndex > 0 {
            start(book: book, bookId: bookId, chapterIndex: current.chapterIndex - 1, characterOffset: 0)
        }
    }

    public func stop(keepSleepTimer: Bool = false) {
        playbackSessionId &+= 1
        playbackTask?.cancel()
        playbackTask = nil

        systemBackend.stop()
        onlinePipeline.stop()

        if !keepSleepTimer {
            cancelSleepTimer()
        }

        state.status = .stopped
        state.currentSentenceText = ""
        activeWordRangeInSentence = nil
        clearNowPlayingInfo()
    }

    // MARK: - Sleep Timer (Properly Cancelled on Stop & Deinit)

    public func setSleepTimer(minutes: Int) {
        cancelSleepTimer()
        guard minutes > 0 else { return }

        let targetDate = Date().addingTimeInterval(TimeInterval(minutes) * 60.0)
        state.sleepTimerEndDate = targetDate

        sleepTimerTask = Task { [weak self] in
            let nanos = UInt64(minutes) * 60 * 1_000_000_000
            do {
                try await Task.sleep(nanoseconds: nanos)
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    self?.stop(keepSleepTimer: false)
                }
            } catch {
                // Sleep timer cancelled cleanly
            }
        }
    }

    public func cancelSleepTimer() {
        sleepTimerTask?.cancel()
        sleepTimerTask = nil
        state.sleepTimerEndDate = nil
    }

    // MARK: - Internal Playback Loop

    private func restartFromCurrentSentence() {
        playbackSessionId &+= 1
        playbackTask?.cancel()
        playbackTask = nil
        systemBackend.stop()
        onlinePipeline.stopPlayerOnly()
        beginPlaybackLoop()
    }

    private func beginPlaybackLoop() {
        playbackSessionId &+= 1
        let sessionId = playbackSessionId
        state.errorMessage = nil

        playbackTask = Task { [weak self] in
            guard let self else { return }
            await self.runQueue(sessionId: sessionId)
        }
    }

    private func runQueue(sessionId: UInt64) async {
        while !Task.isCancelled && playbackSessionId == sessionId {
            guard currentQueueIndex >= 0, currentQueueIndex < sentences.count else {
                stop()
                return
            }

            let sentence = sentences[currentQueueIndex]
            state.chapterIndex = sentence.chapterIndex
            state.sentenceIndex = sentence.sentenceIndex
            state.currentSentenceText = sentence.text
            activeWordRangeInSentence = nil
            currentChapterTitle = currentBook?.chapter(at: sentence.chapterIndex)?.title ?? ""
            onActiveSentenceChanged?(sentence)

            let engine = activeEngine
            let cfg = backendConfigs[engine] ?? TTSBackendConfig.defaultConfig(for: engine)

            if engine == .system {
                state.status = .playing
                updateNowPlayingInfo()

                let finished = await systemBackend.speak(
                    text: sentence.text,
                    voiceId: cfg.voiceId,
                    rate: state.rate,
                    pitch: state.pitch,
                    volume: state.volume,
                    languageHint: currentBook?.language
                )
                guard !Task.isCancelled && playbackSessionId == sessionId else { return }
                if finished {
                    currentQueueIndex += 1
                } else {
                    return
                }
            } else {
                state.status = .buffering
                updateNowPlayingInfo()

                let backend = resolveOnlineBackend(for: engine)
                await onlinePipeline.prefetchCache.prune(around: currentQueueIndex)
                await onlinePipeline.prefetchCache.prefetch(
                    indices: (currentQueueIndex + 1)..<min(sentences.count, currentQueueIndex + 6),
                    sentences: sentences,
                    backend: backend,
                    config: cfg,
                    rate: state.rate,
                    pitch: state.pitch
                )

                do {
                    let audioData = try await onlinePipeline.prefetchCache.audioData(
                        forIndex: currentQueueIndex,
                        sentenceText: sentence.text,
                        backend: backend,
                        config: cfg,
                        rate: state.rate,
                        pitch: state.pitch
                    )
                    guard !Task.isCancelled && playbackSessionId == sessionId else { return }

                    state.status = .playing
                    updateNowPlayingInfo()

                    let finished = try await onlinePipeline.play(audioData: audioData, volume: state.volume)
                    guard !Task.isCancelled && playbackSessionId == sessionId else { return }
                    if finished {
                        currentQueueIndex += 1
                    } else {
                        return
                    }
                } catch is CancellationError {
                    return
                } catch {
                    guard playbackSessionId == sessionId else { return }
                    state.errorMessage = error.localizedDescription
                    state.status = .stopped
                    clearNowPlayingInfo()
                    return
                }
            }
        }
    }

    private func resolveOnlineBackend(for engine: TTSEngineKind) -> any OnlineTTSBackendProtocol {
        switch engine {
        case .openai: return openAIBackend
        case .azure: return azureBackend
        case .aliyun: return aliyunBackend
        case .system: return openAIBackend
        }
    }

    // MARK: - macOS Control Center / Now Playing Integration

    private func configureRemoteCommandCenter() {
        let center = MPRemoteCommandCenter.shared()

        center.playCommand.isEnabled = true
        remoteCommandTargets.append(center.playCommand.addTarget { [weak self] _ in
            Task { @MainActor in
                // Guard: only resume if paused (fixes Anx bug where media events started playback while stopped!)
                if self?.state.status == .paused {
                    self?.resume()
                }
            }
            return .success
        })

        center.pauseCommand.isEnabled = true
        remoteCommandTargets.append(center.pauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in
                self?.pause()
            }
            return .success
        })

        center.togglePlayPauseCommand.isEnabled = true
        remoteCommandTargets.append(center.togglePlayPauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in
                guard let self, self.state.status != .stopped else { return }
                self.togglePlayPause()
            }
            return .success
        })

        center.nextTrackCommand.isEnabled = true
        remoteCommandTargets.append(center.nextTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in
                guard let self, self.state.status != .stopped else { return }
                self.nextSentence()
            }
            return .success
        })

        center.previousTrackCommand.isEnabled = true
        remoteCommandTargets.append(center.previousTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in
                guard let self, self.state.status != .stopped else { return }
                self.previousSentence()
            }
            return .success
        })

        center.stopCommand.isEnabled = true
        remoteCommandTargets.append(center.stopCommand.addTarget { [weak self] _ in
            Task { @MainActor in
                self?.stop()
            }
            return .success
        })
    }

    private func updateNowPlayingInfo() {
        let center = MPNowPlayingInfoCenter.default()
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: currentChapterTitle.isEmpty ? currentBookTitle : "\(currentBookTitle) — \(currentChapterTitle)",
            MPMediaItemPropertyArtist: currentBookAuthor.isEmpty ? "LaPlace 阅读" : currentBookAuthor,
            MPMediaItemPropertyAlbumTitle: currentBookTitle,
            MPNowPlayingInfoPropertyPlaybackRate: (state.status == .playing) ? state.rate : 0.0
        ]

        if let coverData = currentBook?.coverImageData, let nsImage = NSImage(data: coverData) {
            let artwork = MPMediaItemArtwork(boundsSize: nsImage.size) { _ in nsImage }
            info[MPMediaItemPropertyArtwork] = artwork
        }

        center.nowPlayingInfo = info
        switch state.status {
        case .playing, .buffering:
            center.playbackState = .playing
        case .paused:
            center.playbackState = .paused
        case .stopped:
            center.playbackState = .stopped
        }
    }

    private func clearNowPlayingInfo() {
        let center = MPNowPlayingInfoCenter.default()
        center.nowPlayingInfo = nil
        center.playbackState = .stopped
    }
}
