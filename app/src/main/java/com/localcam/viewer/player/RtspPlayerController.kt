package com.localcam.viewer.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Media3/ExoPlayer RTSP player with a connect watchdog, exponential back-off retries and
 * alternating RTP-over-TCP / UDP transport. All calls on the main thread.
 */
@OptIn(UnstableApi::class)
class RtspPlayerController(ctx: Context, private val onLog: (level: String, msg: String) -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    val player: ExoPlayer = ExoPlayer.Builder(ctx)
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(1000, 4000, 300, 600).build())
        .build()

    private val _state = MutableStateFlow<StreamState>(StreamState.Idle)
    val state: StateFlow<StreamState> = _state.asStateFlow()

    private var url: String? = null
    private var attempt = 0
    private var forceTcp = true
    private val watchdog = Runnable {
        if (player.playbackState != Player.STATE_READY) {
            handleError("انتهت مهلة الاتصال (${RetryPolicy.CONNECT_TIMEOUT_MS / 1000} ث)")
        }
    }
    private val retry = Runnable { startAttempt() }

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> if (_state.value !is StreamState.Playing) {
                        handler.removeCallbacks(watchdog)
                        attempt = 0
                        val f = player.videoFormat
                        _state.value = StreamState.Playing(
                            "RTSP/${if (forceTcp) "TCP" else "UDP"} ${f?.sampleMimeType?.substringAfter('/') ?: ""} ${f?.width ?: 0}x${f?.height ?: 0}"
                        )
                        onLog("INFO", "بدأ بث RTSP")
                    }
                    Player.STATE_ENDED -> handleError("انقطع البث")
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                handleError("${error.errorCodeName}: ${error.cause?.message ?: error.message ?: ""}")
            }
        })
    }

    fun play(u: String) {
        handler.removeCallbacks(watchdog); handler.removeCallbacks(retry)
        url = u; attempt = 0; forceTcp = true
        startAttempt()
    }

    fun fail(reason: String) {
        handler.removeCallbacks(watchdog); handler.removeCallbacks(retry)
        player.stop()
        _state.value = StreamState.Failed(reason)
        onLog("ERROR", reason)
    }

    private fun startAttempt() {
        val u = url ?: return
        attempt++
        _state.value = StreamState.Connecting(attempt)
        val source = RtspMediaSource.Factory()
            .setTimeoutMs(8_000)
            .setForceUseRtpTcp(forceTcp)
            .createMediaSource(MediaItem.fromUri(u))
        player.setMediaSource(source)
        player.prepare()
        player.playWhenReady = true
        handler.removeCallbacks(watchdog)
        handler.postDelayed(watchdog, RetryPolicy.CONNECT_TIMEOUT_MS)
    }

    private fun handleError(reason: String) {
        handler.removeCallbacks(watchdog); handler.removeCallbacks(retry)
        player.stop()
        onLog("WARN", "RTSP محاولة $attempt: $reason")
        if (attempt >= RetryPolicy.MAX_ATTEMPTS) {
            _state.value = StreamState.Failed(reason)
            onLog("ERROR", "فشل RTSP بعد $attempt محاولات")
            return
        }
        forceTcp = attempt % 2 == 0 // alternate TCP / UDP between attempts
        val d = RetryPolicy.backoffMs(attempt)
        _state.value = StreamState.Retrying(attempt, d, reason)
        handler.postDelayed(retry, d)
    }

    fun release() {
        handler.removeCallbacks(watchdog); handler.removeCallbacks(retry)
        player.release()
    }
}
