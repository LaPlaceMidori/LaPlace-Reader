package com.laplacereader.services.tts

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import com.laplacereader.core.model.TTSConfig
import com.laplacereader.engine.model.BookSentence
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.coroutines.resume

/**
 * 面向在线听书 (TTS) 引擎的有界预取音频缓存。
 *
 * 特性：
 * - 使用 [Mutex] 保证并发访问安全，严格限制缓存音频数量上限（[maxBufferedCount]），绝不内存泄漏。
 * - 使用单调递增的 [generation] 版本号：在跳句、变速、变调或停止时调用 [invalidateAll] 立即取消全部在途请求，
 *   旧代际请求即便竞态返回也会被丢弃。
 * - 合成失败时最多自动重试 2 次并附带线性退避，协程取消时立即中断（零等待）。
 */
class OnlineTTSPrefetchCache(
    maxBufferedCount: Int = 8
) {
    private val maxBufferedCount: Int = maxBufferedCount.coerceAtLeast(2)
    private val mutex = Mutex()

    @Volatile
    private var _generation: Long = 0L

    private val cachedAudio = LinkedHashMap<Int, ByteArray>()
    private val inFlightTasks = HashMap<Int, Deferred<Result<ByteArray>>>()

    val generation: Long
        get() = _generation

    suspend fun currentGeneration(): Long = mutex.withLock { _generation }

    suspend fun cachedCount(): Int = mutex.withLock { cachedAudio.size }

    suspend fun cachedKeys(): Set<Int> = mutex.withLock { cachedAudio.keys.toSet() }

    suspend fun isCached(index: Int): Boolean = mutex.withLock { cachedAudio.containsKey(index) }

    /**
     * 递增代际版本号、立即取消全部在途预取协程并清空缓存音频。
     */
    suspend fun invalidateAll(): Long = mutex.withLock {
        _generation += 1L
        for (task in inFlightTasks.values) {
            task.cancel()
        }
        inFlightTasks.clear()
        cachedAudio.clear()
        _generation
    }

    /**
     * 按当前播放位置修剪过早或过远的缓存项与在途请求，维持有界内存窗口。
     */
    suspend fun prune(aroundIndex: Int) {
        mutex.withLock {
            val lower = (aroundIndex - 1).coerceAtLeast(0)
            val upper = aroundIndex + maxBufferedCount

            val cachedToRemove = cachedAudio.keys.filter { it < lower || it > upper }
            for (key in cachedToRemove) {
                cachedAudio.remove(key)
            }

            val inFlightToRemove = inFlightTasks.keys.filter { it < lower || it > upper }
            for (key in inFlightToRemove) {
                inFlightTasks.remove(key)?.cancel()
            }
        }
    }

    /**
     * 在有界窗口内启动后续句子的后台并发预取任务。
     */
    suspend fun prefetch(
        indices: IntRange,
        sentences: List<BookSentence>,
        backend: OnlineTTSBackend,
        config: TTSConfig,
        rate: Double,
        pitch: Double,
        scope: CoroutineScope
    ) {
        if (indices.isEmpty()) return
        val start = indices.first
        val limitedEnd = minOf(indices.last, start + maxBufferedCount - 1)
        if (start > limitedEnd) return

        // 先在锁内注册 LAZY 任务，释放锁后再启动，避免 Unconfined 调度器下重入 Mutex 导致死锁
        val toStart = mutableListOf<Deferred<Result<ByteArray>>>()

        mutex.withLock {
            val expectedGen = _generation
            for (idx in start..limitedEnd) {
                if (idx !in sentences.indices) continue
                if (cachedAudio.containsKey(idx) || inFlightTasks.containsKey(idx)) continue

                val text = sentences[idx].text
                val deferred = scope.async(start = CoroutineStart.LAZY) {
                    val result = synthesizeCatching(
                        text = text,
                        backend = backend,
                        config = config,
                        rate = rate,
                        pitch = pitch
                    )
                    if (result.isSuccess) {
                        storeResult(result.getOrThrow(), index = idx, expectedGeneration = expectedGen)
                    } else {
                        clearTask(index = idx, expectedGeneration = expectedGen)
                    }
                    result
                }
                inFlightTasks[idx] = deferred
                toStart.add(deferred)
            }
        }

        for (deferred in toStart) {
            deferred.start()
        }
    }

    /**
     * 获取指定句子的合成音频数据：优先命中缓存，其次复用在途预取任务，未命中则即时合成并重试。
     */
    suspend fun audioData(
        index: Int,
        sentenceText: String,
        backend: OnlineTTSBackend,
        config: TTSConfig,
        rate: Double,
        pitch: Double
    ): ByteArray {
        val existingTask: Deferred<Result<ByteArray>>?
        val expectedGen: Long

        mutex.withLock {
            cachedAudio[index]?.let { return it }
            existingTask = inFlightTasks[index]
            expectedGen = _generation
        }

        if (existingTask != null) {
            val result = existingTask.await()
            val data = result.getOrThrow()
            storeResult(data, index = index, expectedGeneration = expectedGen)
            return data
        }

        val data = synthesizeWithRetry(
            text = sentenceText,
            backend = backend,
            config = config,
            rate = rate,
            pitch = pitch
        )
        storeResult(data, index = index, expectedGeneration = expectedGen)
        return data
    }

    private suspend fun storeResult(
        data: ByteArray,
        index: Int,
        expectedGeneration: Long
    ) {
        mutex.withLock {
            if (_generation != expectedGeneration) return
            inFlightTasks.remove(index)
            cachedAudio[index] = data

            // 严格执行最大缓存容量上限，优先淘汰编号最靠前的旧句子（保留当前刚写入的 index）
            if (cachedAudio.size > maxBufferedCount) {
                val overflow = cachedAudio.size - maxBufferedCount
                val evictCandidates = cachedAudio.keys
                    .filter { it != index }
                    .sorted()
                    .take(overflow)
                for (key in evictCandidates) {
                    cachedAudio.remove(key)
                }
            }
        }
    }

    private suspend fun clearTask(index: Int, expectedGeneration: Long) {
        mutex.withLock {
            if (_generation != expectedGeneration) return
            inFlightTasks.remove(index)
        }
    }

    companion object {
        private const val DEFAULT_MAX_RETRIES = 2
        private const val RETRY_BACKOFF_BASE_MS = 350L

        private suspend fun synthesizeCatching(
            text: String,
            backend: OnlineTTSBackend,
            config: TTSConfig,
            rate: Double,
            pitch: Double,
            maxRetries: Int = DEFAULT_MAX_RETRIES
        ): Result<ByteArray> = try {
            Result.success(
                synthesizeWithRetry(
                    text = text,
                    backend = backend,
                    config = config,
                    rate = rate,
                    pitch = pitch,
                    maxRetries = maxRetries
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }

        internal suspend fun synthesizeWithRetry(
            text: String,
            backend: OnlineTTSBackend,
            config: TTSConfig,
            rate: Double,
            pitch: Double,
            maxRetries: Int = DEFAULT_MAX_RETRIES
        ): ByteArray {
            var lastError: Throwable? = null
            for (attempt in 0..maxRetries) {
                currentCoroutineContext().ensureActive()
                try {
                    return backend.synthesize(
                        text = text,
                        config = config,
                        rate = rate,
                        pitch = pitch
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    lastError = t
                    if (attempt < maxRetries) {
                        delay(RETRY_BACKOFF_BASE_MS * (attempt + 1))
                    }
                }
            }
            throw lastError ?: OnlineTTSError.EmptyAudioData
        }
    }
}

/**
 * 原生 Android [MediaPlayer] 在线 TTS 音频播放管线。
 *
 * 特性：
 * - 通过 `cacheDir` 临时音频文件播放 MP3/WAV 流，播完、出错、停止及 [release] 时彻底清理临时文件。
 * - 使用 [AudioAttributes.USAGE_MEDIA] + [AudioAttributes.CONTENT_TYPE_SPEECH] 音频属性。
 * - 使用单次原子恢复锁杜绝协程 `Continuation` 重复恢复异常。
 * - 在纯 JVM 单元测试环境（`Build.VERSION.SDK_INT == 0`）中自动优雅降级而不挂起或崩溃。
 */
class OnlineTTSPipeline(
    private val cacheDir: File? = null,
    val prefetchCache: OnlineTTSPrefetchCache = OnlineTTSPrefetchCache(maxBufferedCount = 8),
    private val customPlaybackHandler: (suspend (ByteArray, Double) -> Boolean)? = null
) {
    private val stateLock = Any()
    private val pipelineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val trackedTempFiles = linkedSetOf<File>()

    private var mediaPlayer: MediaPlayer? = null
    private var activeTempFile: File? = null
    private var activeContinuation: CancellableContinuation<Boolean>? = null
    private var playToken: Long = 0L

    @Volatile
    private var paused: Boolean = false

    @Volatile
    private var currentVolume: Float = 1.0f

    val isPlaying: Boolean
        get() = !paused && synchronized(stateLock) {
            runCatching { mediaPlayer?.isPlaying == true }.getOrDefault(false)
        }

    val isPaused: Boolean
        get() = paused

    val currentPositionMs: Int
        get() = synchronized(stateLock) {
            runCatching { mediaPlayer?.currentPosition ?: 0 }.getOrDefault(0)
        }

    val durationMs: Int
        get() = synchronized(stateLock) {
            runCatching { mediaPlayer?.duration ?: 0 }.getOrDefault(0)
        }

    /**
     * 播放一段合成音频字节数据并挂起直至播完（自然播完返回 `true`，被中断或出错返回 `false`）。
     */
    suspend fun play(audioData: ByteArray, volume: Double): Boolean {
        if (audioData.isEmpty()) return false

        val clampedVolume = volume.coerceIn(0.0, 1.0)
        currentVolume = clampedVolume.toFloat()

        customPlaybackHandler?.let { handler ->
            stopPlayerOnly()
            return handler(audioData, clampedVolume)
        }

        // 在无 Android 运行时的纯 JVM 单元测试环境下优雅降级，避免桩 MediaPlayer 永久挂起
        if (Build.VERSION.SDK_INT == 0) {
            stopPlayerOnly()
            return false
        }

        stopPlayerOnly()
        val myToken = synchronized(stateLock) {
            playToken += 1L
            playToken
        }

        val tempFile = try {
            withContext(Dispatchers.IO) {
                writeTempAudioFile(audioData)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return false
        }

        val preparedPlayer = try {
            withContext(Dispatchers.IO) {
                prepareMediaPlayer(tempFile, currentVolume)
            }
        } catch (ce: CancellationException) {
            deleteTempFileQuietly(tempFile)
            throw ce
        } catch (_: Throwable) {
            deleteTempFileQuietly(tempFile)
            return false
        }

        // 检查在 IO 准备阶段是否已被 stop / 切句 / 协程取消
        val stillValid = currentCoroutineContext().isActive && synchronized(stateLock) {
            playToken == myToken
        }
        if (!stillValid) {
            releasePlayerInstance(preparedPlayer)
            deleteTempFileQuietly(tempFile)
            return false
        }

        return suspendCancellableCoroutine { continuation ->
            val attached = synchronized(stateLock) {
                if (playToken != myToken) {
                    false
                } else {
                    paused = false
                    mediaPlayer = preparedPlayer
                    activeTempFile = tempFile
                    activeContinuation = continuation
                    true
                }
            }

            if (!attached) {
                releasePlayerInstance(preparedPlayer)
                deleteTempFileQuietly(tempFile)
                if (continuation.isActive) {
                    continuation.resume(false)
                }
                return@suspendCancellableCoroutine
            }

            preparedPlayer.setOnCompletionListener {
                completeIfTokenMatches(myToken, finishedNormally = true)
            }
            preparedPlayer.setOnErrorListener { _, _, _ ->
                completeIfTokenMatches(myToken, finishedNormally = false)
                true
            }

            continuation.invokeOnCancellation {
                completeIfTokenMatches(myToken, finishedNormally = false)
            }

            val started = runCatching {
                preparedPlayer.setVolume(currentVolume, currentVolume)
                preparedPlayer.start()
                true
            }.getOrDefault(false)

            if (!started) {
                completeIfTokenMatches(myToken, finishedNormally = false)
            }
        }
    }

    fun pause() {
        synchronized(stateLock) {
            val mp = mediaPlayer ?: return
            if (!paused) {
                runCatching {
                    if (mp.isPlaying) {
                        mp.pause()
                    }
                }
                paused = true
            }
        }
    }

    fun resume() {
        synchronized(stateLock) {
            val mp = mediaPlayer ?: return
            if (paused) {
                paused = false
                runCatching {
                    mp.setVolume(currentVolume, currentVolume)
                    mp.start()
                }
            }
        }
    }

    fun seekTo(ms: Int) {
        synchronized(stateLock) {
            val mp = mediaPlayer ?: return
            val target = ms.coerceAtLeast(0)
            runCatching { mp.seekTo(target) }
        }
    }

    fun updateVolume(volume: Double) {
        val clamped = volume.coerceIn(0.0, 1.0).toFloat()
        currentVolume = clamped
        synchronized(stateLock) {
            runCatching { mediaPlayer?.setVolume(clamped, clamped) }
        }
    }

    /**
     * 立即停止当前播放并异步失效所有预取缓存与在途请求。
     */
    fun stop() {
        stopPlayerOnly()
        pipelineScope.launch {
            prefetchCache.invalidateAll()
        }
    }

    /**
     * 仅停止当前 [MediaPlayer] 并清理其临时文件，保留预取缓存供跳句使用。
     */
    fun stopPlayerOnly() {
        val playerToRelease: MediaPlayer?
        val fileToDelete: File?
        val pending: CancellableContinuation<Boolean>?

        synchronized(stateLock) {
            playToken += 1L
            paused = false
            playerToRelease = mediaPlayer
            mediaPlayer = null
            fileToDelete = activeTempFile
            activeTempFile = null
            pending = activeContinuation
            activeContinuation = null
        }

        releasePlayerInstance(playerToRelease)
        deleteTempFileQuietly(fileToDelete)

        if (pending != null && pending.isActive) {
            pending.resume(false)
        }
    }

    /**
     * 彻底释放播放器、取消全部预取协程并清除所有残留临时音频文件。
     */
    fun release() {
        stopPlayerOnly()
        pipelineScope.launch {
            prefetchCache.invalidateAll()
            pipelineScope.cancel()
        }
        val leftoverFiles = synchronized(stateLock) {
            val copy = trackedTempFiles.toList()
            trackedTempFiles.clear()
            copy
        }
        for (file in leftoverFiles) {
            runCatching { file.delete() }
        }
    }

    private fun completeIfTokenMatches(expectedToken: Long, finishedNormally: Boolean) {
        val playerToRelease: MediaPlayer?
        val fileToDelete: File?
        val pending: CancellableContinuation<Boolean>?

        synchronized(stateLock) {
            if (playToken != expectedToken) return
            playToken += 1L
            paused = false
            playerToRelease = mediaPlayer
            mediaPlayer = null
            fileToDelete = activeTempFile
            activeTempFile = null
            pending = activeContinuation
            activeContinuation = null
        }

        releasePlayerInstance(playerToRelease)
        deleteTempFileQuietly(fileToDelete)

        if (pending != null && pending.isActive) {
            pending.resume(finishedNormally)
        }
    }

    private fun writeTempAudioFile(audioData: ByteArray): File {
        val baseDir = cacheDir ?: File(System.getProperty("java.io.tmpdir") ?: ".")
        val ttsCacheDir = File(baseDir, "laplace_tts_audio")
        if (!ttsCacheDir.exists()) {
            ttsCacheDir.mkdirs()
        }
        val tempFile = File.createTempFile("tts_", ".mp3", ttsCacheDir)
        FileOutputStream(tempFile).use { fos ->
            fos.write(audioData)
            fos.flush()
        }
        synchronized(stateLock) {
            trackedTempFiles.add(tempFile)
        }
        return tempFile
    }

    private fun prepareMediaPlayer(audioFile: File, volume: Float): MediaPlayer {
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            FileInputStream(audioFile).use { fis ->
                player.setDataSource(fis.fd)
            }
            player.setVolume(volume, volume)
            player.prepare()
            return player
        } catch (t: Throwable) {
            releasePlayerInstance(player)
            throw t
        }
    }

    private fun releasePlayerInstance(player: MediaPlayer?) {
        if (player == null) return
        runCatching { player.setOnCompletionListener(null) }
        runCatching { player.setOnErrorListener(null) }
        runCatching {
            if (player.isPlaying) {
                player.stop()
            }
        }
        runCatching { player.reset() }
        runCatching { player.release() }
    }

    private fun deleteTempFileQuietly(file: File?) {
        if (file == null) return
        synchronized(stateLock) {
            trackedTempFiles.remove(file)
        }
        runCatching {
            if (file.exists()) {
                file.delete()
            }
        }
    }
}
