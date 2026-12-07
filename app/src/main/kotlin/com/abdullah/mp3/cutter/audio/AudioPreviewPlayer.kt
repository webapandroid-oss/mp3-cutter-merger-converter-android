package com.abdullah.mp3.cutter.audio

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

data class PlayerState(
    val activeSourceId: String? = null,
    val activeTitle: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L
)

class AudioPreviewPlayer(private val scope: CoroutineScope) {

    private val playerExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "AudioPreviewPlayerThread").apply {
            isDaemon = true
        }
    }
    private val playerDispatcher = playerExecutor.asCoroutineDispatcher()

    private var mediaPlayer: MediaPlayer? = null
    private var tickerJob: Job? = null
    private var rangeEndMs: Long = Long.MAX_VALUE
    private var skipRangesMs: List<Pair<Long, Long>> = emptyList()

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    private fun updateState(transform: (PlayerState) -> PlayerState) {
        val current = _state.value
        val updated = transform(current)
        if (updated != current) {
            _state.value = updated
        }
    }

    fun playUri(
        context: Context,
        sourceId: String,
        title: String,
        uri: Uri,
        startMs: Long = 0L,
        endMs: Long = Long.MAX_VALUE,
        skipRanges: List<Pair<Long, Long>> = emptyList()
    ) {
        val appContext = context.applicationContext
        scope.launch(playerDispatcher) {
            if (_state.value.activeSourceId == sourceId && mediaPlayer != null) {
                if (_state.value.isPlaying) {
                    pauseInternal()
                } else {
                    resumeInternal(startMs, endMs, skipRanges)
                }
                return@launch
            }
            stopInternal()
            try {
                val mp = MediaPlayer().apply {
                    setDataSource(appContext, uri)
                    prepare()
                    if (startMs > 0L) seekTo(startMs.toInt())
                    start()
                }
                attachPlayerInternal(mp, sourceId, title, startMs, endMs, skipRanges)
            } catch (_: Exception) {
                stopInternal()
            }
        }
    }

    fun playUriFrom(
        context: Context,
        sourceId: String,
        title: String,
        uri: Uri,
        positionMs: Long,
        endMs: Long = Long.MAX_VALUE,
        skipRanges: List<Pair<Long, Long>> = emptyList()
    ) {
        val appContext = context.applicationContext
        val safePos = positionMs.coerceAtLeast(0L)
        scope.launch(playerDispatcher) {
            if (_state.value.activeSourceId == sourceId && mediaPlayer != null) {
                val mp = mediaPlayer ?: return@launch
                if (mp.isPlaying) {
                    pauseInternal()
                    return@launch
                }
                val dur = mp.duration.toLong().coerceAtLeast(0L)
                val clamped = if (dur > 0L) safePos.coerceIn(0L, dur) else safePos
                if (abs(mp.currentPosition.toLong() - clamped) > 150L) {
                    mp.seekTo(clamped.toInt())
                }
                rangeEndMs = endMs
                skipRangesMs = skipRanges
                mp.start()
                updateState { it.copy(isPlaying = true, positionMs = clamped) }
                startTickerInternal()
                return@launch
            }
            stopInternal()
            try {
                val mp = MediaPlayer().apply {
                    setDataSource(appContext, uri)
                    prepare()
                    if (safePos > 0L) seekTo(safePos.toInt())
                    start()
                }
                attachPlayerInternal(mp, sourceId, title, safePos, endMs, skipRanges)
            } catch (_: Exception) {
                stopInternal()
            }
        }
    }

    fun playFile(
        sourceId: String,
        title: String,
        file: File,
        startMs: Long = 0L,
        endMs: Long = Long.MAX_VALUE
    ) {
        scope.launch(playerDispatcher) {
            if (_state.value.activeSourceId == sourceId && mediaPlayer != null) {
                if (_state.value.isPlaying) {
                    pauseInternal()
                } else {
                    resumeInternal(startMs, endMs, emptyList())
                }
                return@launch
            }
            stopInternal()
            try {
                val mp = MediaPlayer().apply {
                    setDataSource(file.absolutePath)
                    prepare()
                    if (startMs > 0L) seekTo(startMs.toInt())
                    start()
                }
                attachPlayerInternal(mp, sourceId, title, startMs, endMs, emptyList())
            } catch (_: Exception) {
                stopInternal()
            }
        }
    }

    private fun attachPlayerInternal(
        mp: MediaPlayer,
        sourceId: String,
        title: String,
        startMs: Long,
        endMs: Long,
        skipRanges: List<Pair<Long, Long>>
    ) {
        rangeEndMs = endMs
        skipRangesMs = skipRanges
        mediaPlayer = mp
        mp.setOnCompletionListener { completedPlayer ->
            scope.launch(playerDispatcher) {
                if (mediaPlayer === completedPlayer) {
                    tickerJob?.cancel()
                    updateState { it.copy(isPlaying = false, positionMs = 0L) }
                }
            }
        }
        val dur = runCatching { mp.duration.toLong().coerceAtLeast(0L) }.getOrDefault(0L)
        updateState {
            PlayerState(
                activeSourceId = sourceId,
                activeTitle = title,
                isPlaying = true,
                positionMs = startMs,
                durationMs = dur
            )
        }
        startTickerInternal()
    }

    private fun resumeInternal(
        startMs: Long,
        endMs: Long,
        skipRanges: List<Pair<Long, Long>>
    ) {
        val mp = mediaPlayer ?: return
        rangeEndMs = endMs
        skipRangesMs = skipRanges
        val current = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L)
        if (current < startMs || current >= endMs) {
            mp.seekTo(startMs.toInt())
        }
        mp.start()
        updateState { it.copy(isPlaying = true) }
        startTickerInternal()
    }

    fun resumeCurrent() {
        scope.launch(playerDispatcher) {
            val mp = mediaPlayer ?: return@launch
            if (!mp.isPlaying) {
                mp.start()
                updateState { it.copy(isPlaying = true) }
                startTickerInternal()
            }
        }
    }

    fun pause() {
        scope.launch(playerDispatcher) {
            pauseInternal()
        }
    }

    private fun pauseInternal() {
        runCatching {
            mediaPlayer?.let { mp ->
                if (mp.isPlaying) mp.pause()
            }
        }
        tickerJob?.cancel()
        updateState { it.copy(isPlaying = false) }
    }

    fun seekTo(ms: Long) {
        scope.launch(playerDispatcher) {
            mediaPlayer?.let { mp ->
                val dur = runCatching { mp.duration.toLong().coerceAtLeast(0L) }.getOrDefault(0L)
                val clamped = ms.coerceIn(0L, dur)
                runCatching { mp.seekTo(clamped.toInt()) }
                updateState { it.copy(positionMs = clamped) }
            }
        }
    }

    fun stop() {
        scope.launch(playerDispatcher) {
            stopInternal()
        }
    }

    private fun stopInternal() {
        tickerJob?.cancel()
        tickerJob = null
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
        rangeEndMs = Long.MAX_VALUE
        skipRangesMs = emptyList()
        updateState { PlayerState() }
    }

    fun close() {
        tickerJob?.cancel()
        tickerJob = null
        runCatching {
            playerExecutor.execute {
                runCatching {
                    mediaPlayer?.stop()
                    mediaPlayer?.release()
                }
                mediaPlayer = null
            }
            playerExecutor.shutdown()
        }
    }

    private fun startTickerInternal() {
        tickerJob?.cancel()
        tickerJob = scope.launch(playerDispatcher) {
            while (true) {
                val mp = mediaPlayer ?: break
                var pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L)
                val dur = runCatching { mp.duration.toLong().coerceAtLeast(0L) }.getOrDefault(0L)

                if (skipRangesMs.isNotEmpty()) {
                    val skipped = skipRangesMs.firstOrNull { (s, e) -> pos >= s && pos < e }
                    if (skipped != null) {
                        if (dur > 0L && skipped.second >= dur - 100L) {
                            runCatching { mp.pause() }
                            updateState { it.copy(isPlaying = false, positionMs = skipped.first) }
                            break
                        }
                        runCatching { mp.seekTo(skipped.second.toInt()) }
                        pos = skipped.second
                    }
                }

                if (pos >= rangeEndMs) {
                    runCatching { mp.pause() }
                    updateState { it.copy(isPlaying = false, positionMs = rangeEndMs) }
                    break
                }
                val playingNow = runCatching { mp.isPlaying }.getOrDefault(false)
                updateState {
                    it.copy(
                        isPlaying = playingNow,
                        positionMs = pos,
                        durationMs = dur
                    )
                }
                if (!playingNow) break
                delay(80L)
            }
        }
    }
}
