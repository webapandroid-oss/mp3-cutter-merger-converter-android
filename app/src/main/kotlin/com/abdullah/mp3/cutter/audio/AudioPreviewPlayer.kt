package com.abdullah.mp3.cutter.audio

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

data class PlayerState(
    val activeSourceId: String? = null,
    val activeTitle: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L
)

class AudioPreviewPlayer(private val scope: CoroutineScope) {
    private var mediaPlayer: MediaPlayer? = null
    private var tickerJob: Job? = null
    private var rangeEndMs: Long = Long.MAX_VALUE

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    fun playUri(
        context: Context,
        sourceId: String,
        title: String,
        uri: Uri,
        startMs: Long = 0L,
        endMs: Long = Long.MAX_VALUE
    ) {
        if (_state.value.activeSourceId == sourceId && mediaPlayer != null) {
            if (_state.value.isPlaying) {
                pause()
                return
            } else {
                resume(startMs, endMs)
                return
            }
        }
        stop()
        try {
            val mp = MediaPlayer().apply {
                setDataSource(context, uri)
                prepare()
                if (startMs > 0L) seekTo(startMs.toInt())
                start()
            }
            attachPlayer(mp, sourceId, title, startMs, endMs)
        } catch (_: Exception) {
            stop()
        }
    }

    fun playUriFrom(
        context: Context,
        sourceId: String,
        title: String,
        uri: Uri,
        positionMs: Long
    ) {
        val safePos = positionMs.coerceAtLeast(0L)
        if (_state.value.activeSourceId == sourceId && mediaPlayer != null) {
            val mp = mediaPlayer ?: return
            if (mp.isPlaying) {
                pause()
                return
            }
            val dur = mp.duration.toLong().coerceAtLeast(0L)
            val clamped = if (dur > 0L) safePos.coerceIn(0L, dur) else safePos
            if (kotlin.math.abs(mp.currentPosition.toLong() - clamped) > 150L) {
                mp.seekTo(clamped.toInt())
            }
            rangeEndMs = Long.MAX_VALUE
            mp.start()
            _state.value = _state.value.copy(isPlaying = true, positionMs = clamped)
            startTicker()
            return
        }
        playUri(
            context = context,
            sourceId = sourceId,
            title = title,
            uri = uri,
            startMs = safePos,
            endMs = Long.MAX_VALUE
        )
    }

    fun playFile(
        sourceId: String,
        title: String,
        file: File,
        startMs: Long = 0L,
        endMs: Long = Long.MAX_VALUE
    ) {
        if (_state.value.activeSourceId == sourceId && mediaPlayer != null) {
            if (_state.value.isPlaying) {
                pause()
                return
            } else {
                resume(startMs, endMs)
                return
            }
        }
        stop()
        try {
            val mp = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                prepare()
                if (startMs > 0L) seekTo(startMs.toInt())
                start()
            }
            attachPlayer(mp, sourceId, title, startMs, endMs)
        } catch (_: Exception) {
            stop()
        }
    }

    private fun attachPlayer(
        mp: MediaPlayer,
        sourceId: String,
        title: String,
        startMs: Long,
        endMs: Long
    ) {
        rangeEndMs = endMs
        mediaPlayer = mp
        mp.setOnCompletionListener {
            _state.value = _state.value.copy(isPlaying = false, positionMs = 0L)
            tickerJob?.cancel()
        }
        _state.value = PlayerState(
            activeSourceId = sourceId,
            activeTitle = title,
            isPlaying = true,
            positionMs = startMs,
            durationMs = mp.duration.toLong()
        )
        startTicker()
    }

    private fun resume(startMs: Long, endMs: Long) {
        val mp = mediaPlayer ?: return
        rangeEndMs = endMs
        val current = mp.currentPosition.toLong()
        if (current < startMs || current >= endMs) {
            mp.seekTo(startMs.toInt())
        }
        mp.start()
        _state.value = _state.value.copy(isPlaying = true)
        startTicker()
    }

    fun resumeCurrent() {
        val mp = mediaPlayer ?: return
        if (!mp.isPlaying) {
            mp.start()
            _state.value = _state.value.copy(isPlaying = true)
            startTicker()
        }
    }

    fun pause() {
        mediaPlayer?.let { mp ->
            if (mp.isPlaying) mp.pause()
        }
        tickerJob?.cancel()
        _state.value = _state.value.copy(isPlaying = false)
    }

    fun seekTo(ms: Long) {
        mediaPlayer?.let { mp ->
            val clamped = ms.coerceIn(0L, mp.duration.toLong())
            mp.seekTo(clamped.toInt())
            _state.value = _state.value.copy(positionMs = clamped)
        }
    }

    fun stop() {
        tickerJob?.cancel()
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
        rangeEndMs = Long.MAX_VALUE
        _state.value = PlayerState()
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch(Dispatchers.Main) {
            while (true) {
                val mp = mediaPlayer ?: break
                val pos = mp.currentPosition.toLong()
                if (pos >= rangeEndMs) {
                    mp.pause()
                    _state.value = _state.value.copy(isPlaying = false, positionMs = rangeEndMs)
                    break
                }
                _state.value = _state.value.copy(
                    isPlaying = mp.isPlaying,
                    positionMs = pos,
                    durationMs = mp.duration.toLong()
                )
                if (!mp.isPlaying) break
                delay(40L)
            }
        }
    }
}
