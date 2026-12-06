import AVFoundation
import Foundation
import LaPlaceCore
import LaPlaceEngine

/// Bounded producer-consumer audio prefetch cache for online TTS backends.
///
/// Fixes all Anx Reader `OnlineTts` P1 bugs:
/// - Bounded buffer size (never leaks `_bufferKeys` endlessly)
/// - Version/generation counter immediately invalidates in-flight fetches on seek/rate/pitch/stop
/// - No duplicate `Completer` crash and instant cancellation on `stop()` (zero 10s hang!)
public actor OnlineTTSPrefetchCache {
    private var generation: UInt64 = 0
    private var cachedAudio: [Int: Data] = [:]
    private var inFlightTasks: [Int: Task<Data, Error>] = [:]
    private let maxBufferedCount: Int

    public init(maxBufferedCount: Int = 8) {
        self.maxBufferedCount = max(2, maxBufferedCount)
    }

    public func currentGeneration() -> UInt64 {
        generation
    }

    /// Cancels all in-flight synthesis tasks, bumps generation, and clears cached audio immediately.
    @discardableResult
    public func invalidateAll() -> UInt64 {
        generation &+= 1
        for task in inFlightTasks.values {
            task.cancel()
        }
        inFlightTasks.removeAll()
        cachedAudio.removeAll()
        return generation
    }

    /// Prunes entries far behind or beyond the current playback window to keep memory strictly bounded.
    public func prune(around index: Int) {
        let lower = max(0, index - 1)
        let upper = index + maxBufferedCount
        for key in Array(cachedAudio.keys) where key < lower || key > upper {
            cachedAudio.removeValue(forKey: key)
        }
        for (key, task) in Array(inFlightTasks) where key < lower || key > upper {
            task.cancel()
            inFlightTasks.removeValue(forKey: key)
        }
    }

    /// Starts background prefetching for upcoming sentence indices within the bounded window.
    public func prefetch(
        indices: Range<Int>,
        sentences: [BookSentence],
        backend: any OnlineTTSBackendProtocol,
        config: TTSBackendConfig,
        rate: Double,
        pitch: Double
    ) {
        let currentGen = generation
        let limitedEnd = min(indices.upperBound, indices.lowerBound + maxBufferedCount)
        guard indices.lowerBound < limitedEnd else { return }

        for idx in indices.lowerBound..<limitedEnd {
            guard idx >= 0, idx < sentences.count else { continue }
            if cachedAudio[idx] != nil || inFlightTasks[idx] != nil {
                continue
            }
            let text = sentences[idx].text
            let task = Task<Data, Error> {
                try await Self.synthesizeWithRetry(
                    text: text,
                    backend: backend,
                    config: config,
                    rate: rate,
                    pitch: pitch
                )
            }
            inFlightTasks[idx] = task

            Task { [weak self] in
                do {
                    let data = try await task.value
                    await self?.storeResult(data, forIndex: idx, expectedGeneration: currentGen)
                } catch {
                    await self?.clearTask(forIndex: idx, expectedGeneration: currentGen)
                }
            }
        }
    }

    /// Fetches (or awaits prefetched) audio for a specific sentence index.
    public func audioData(
        forIndex index: Int,
        sentenceText: String,
        backend: any OnlineTTSBackendProtocol,
        config: TTSBackendConfig,
        rate: Double,
        pitch: Double
    ) async throws -> Data {
        if let hit = cachedAudio[index] {
            return hit
        }

        let currentGen = generation
        let task: Task<Data, Error>
        if let existing = inFlightTasks[index] {
            task = existing
        } else {
            let created = Task<Data, Error> {
                try await Self.synthesizeWithRetry(
                    text: sentenceText,
                    backend: backend,
                    config: config,
                    rate: rate,
                    pitch: pitch
                )
            }
            inFlightTasks[index] = created
            task = created
        }

        let data = try await task.value
        storeResult(data, forIndex: index, expectedGeneration: currentGen)
        return data
    }

    private func storeResult(_ data: Data, forIndex index: Int, expectedGeneration: UInt64) {
        guard generation == expectedGeneration else { return }
        inFlightTasks.removeValue(forKey: index)
        cachedAudio[index] = data
        // Enforce hard cap on cached buffers
        if cachedAudio.count > maxBufferedCount + 2 {
            let sortedKeys = cachedAudio.keys.sorted()
            let overflow = cachedAudio.count - (maxBufferedCount + 2)
            for key in sortedKeys.prefix(overflow) {
                cachedAudio.removeValue(forKey: key)
            }
        }
    }

    private func clearTask(forIndex index: Int, expectedGeneration: UInt64) {
        guard generation == expectedGeneration else { return }
        inFlightTasks.removeValue(forKey: index)
    }

    private static func synthesizeWithRetry(
        text: String,
        backend: any OnlineTTSBackendProtocol,
        config: TTSBackendConfig,
        rate: Double,
        pitch: Double,
        maxRetries: Int = 2
    ) async throws -> Data {
        var lastError: Error?
        for attempt in 0...maxRetries {
            try Task.checkCancellation()
            do {
                return try await backend.synthesize(text: text, config: config, rate: rate, pitch: pitch)
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                lastError = error
                if attempt < maxRetries {
                    try await Task.sleep(nanoseconds: UInt64(350_000_000 * (attempt + 1)))
                }
            }
        }
        throw lastError ?? OnlineTTSError.emptyAudioData
    }
}

/// Manages `AVAudioPlayer` playback of synthesized MP3/WAV audio data with clean cancellation
/// and zero double-resume continuation bugs.
@MainActor
public final class OnlineTTSPipeline: NSObject {
    public let prefetchCache = OnlineTTSPrefetchCache(maxBufferedCount: 8)
    private var audioPlayer: AVAudioPlayer?
    private var playbackContinuation: CheckedContinuation<Bool, Never>?

    public override init() {
        super.init()
    }

    public var isPlaying: Bool {
        audioPlayer?.isPlaying ?? false
    }

    /// Plays raw audio `Data` with volume `[0.0, 1.0]` and awaits completion (`true` = finished naturally, `false` = cancelled).
    public func play(audioData: Data, volume: Double) async throws -> Bool {
        stopPlayerOnly()

        let player = try AVAudioPlayer(data: audioData)
        player.delegate = self
        player.volume = Float(min(max(volume, 0.0), 1.0))
        player.prepareToPlay()
        self.audioPlayer = player

        return await withCheckedContinuation { continuation in
            self.playbackContinuation = continuation
            if !player.play() {
                self.playbackContinuation = nil
                continuation.resume(returning: false)
            }
        }
    }

    public func updateVolume(_ volume: Double) {
        audioPlayer?.volume = Float(min(max(volume, 0.0), 1.0))
    }

    public func pause() {
        audioPlayer?.pause()
    }

    public func resume() {
        audioPlayer?.play()
    }

    /// Stops playback immediately and cancels all in-flight prefetch requests.
    public func stop() {
        stopPlayerOnly()
        Task {
            await prefetchCache.invalidateAll()
        }
    }

    public func stopPlayerOnly() {
        let pending = playbackContinuation
        playbackContinuation = nil
        audioPlayer?.delegate = nil
        audioPlayer?.stop()
        audioPlayer = nil
        pending?.resume(returning: false)
    }
}

extension OnlineTTSPipeline: AVAudioPlayerDelegate {
    nonisolated public func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        Task { @MainActor [weak self] in
            guard let self else { return }
            let pending = self.playbackContinuation
            self.playbackContinuation = nil
            pending?.resume(returning: flag)
        }
    }

    nonisolated public func audioPlayerDecodeErrorDidOccur(_ player: AVAudioPlayer, error: Error?) {
        Task { @MainActor [weak self] in
            guard let self else { return }
            let pending = self.playbackContinuation
            self.playbackContinuation = nil
            pending?.resume(returning: false)
        }
    }
}
