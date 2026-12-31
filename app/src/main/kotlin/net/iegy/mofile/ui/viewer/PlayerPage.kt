package net.iegy.mofile.ui.viewer

import android.net.Uri
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.SubtitlesOff
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import net.iegy.mofile.R
import net.iegy.mofile.core.media.Cue
import net.iegy.mofile.core.media.Subtitles
import net.iegy.mofile.ui.theme.MoColors
import java.io.File
import java.util.Locale

/** How the player talks back to the viewer around it. */
class PlayerCalls(
    val toggleBars: () -> Unit,
    val hideBars: () -> Unit,
    val rotate: () -> Unit,
    /** Next (1) or previous (-1) track; null when there is none. */
    val skip: (Int) -> (() -> Unit)?,
    val failed: () -> Unit,
)

private val SPEEDS = listOf(1f, 1.25f, 1.5f, 2f, 0.5f, 0.75f)

internal fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
}

/** Plays one video or audio file. [resume] remembers where each file stopped while the app stays open. */
@OptIn(UnstableApi::class)
@Composable
fun PlayerPage(
    key: String, model: Any, name: String, video: Boolean, autoplay: Boolean, bars: Boolean,
    cues: List<Cue>, resume: MutableMap<String, Long>, calls: PlayerCalls,
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val call by rememberUpdatedState(calls)
    val player = remember(key) {
        val kind = if (video) C.AUDIO_CONTENT_TYPE_MOVIE else C.AUDIO_CONTENT_TYPE_MUSIC
        ExoPlayer.Builder(ctx)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(kind).build(), true)
            .setHandleAudioBecomingNoisy(true) // unplugging the headphones pauses
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
            .build().apply {
                setMediaItem(MediaItem.fromUri(if (model is File) Uri.fromFile(model) else model as Uri))
                resume[key]?.let { seekTo(it) }
                playWhenReady = autoplay
                prepare()
            }
    }
    var playing by remember(key) { mutableStateOf(autoplay) }
    var shown by remember(key) { mutableStateOf(false) }
    var ratio by remember(key) { mutableFloatStateOf(0f) }
    var position by remember(key) { mutableLongStateOf(0L) }
    var duration by remember(key) { mutableLongStateOf(0L) }
    var drag by remember(key) { mutableStateOf<Float?>(null) }
    var speed by remember(key) { mutableFloatStateOf(1f) }
    var meta by remember(key) { mutableStateOf(MediaMetadata.EMPTY) }
    var subtitles by remember(key) { mutableStateOf(true) }

    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onRenderedFirstFrame() { shown = true }
            override fun onVideoSizeChanged(v: VideoSize) { if (v.width > 0 && v.height > 0) ratio = v.width * v.pixelWidthHeightRatio / v.height }
            override fun onMediaMetadataChanged(m: MediaMetadata) { meta = m }
            override fun onPlayerError(error: PlaybackException) { call.failed() }
            override fun onPlaybackStateChanged(state: Int) {
                if (state != Player.STATE_ENDED) return
                player.pause(); player.seekTo(0)
                if (!video) call.skip(1)?.invoke()
            }
        }
        player.addListener(l)
        onDispose {
            // Within the last seconds the file counts as finished and starts over next time.
            val left = player.duration - player.currentPosition
            if (player.currentPosition > 5_000 && left > 5_000) resume[key] = player.currentPosition else resume.remove(key)
            player.release()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.pause() }
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition
            duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
            delay(200)
        }
    }
    DisposableEffect(playing, video) { view.keepScreenOn = playing && video; onDispose { view.keepScreenOn = false } }
    LaunchedEffect(playing, bars, drag) { if (video && playing && bars && drag == null) { delay(3_500); call.hideBars() } }
    fun toggle() { if (player.isPlaying) player.pause() else player.play() }

    // Players run left to right in Arabic too.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(Modifier.fillMaxSize().testTag("player"), contentAlignment = Alignment.Center) {
            if (video) {
                AndroidView({ SurfaceView(it) }, if (ratio > 0f) Modifier.aspectRatio(ratio) else Modifier.fillMaxSize(), update = { player.setVideoSurfaceView(it) })
                if (!shown) Box(Modifier.fillMaxSize().background(Color.Black)) { AsyncImage(model, name, Modifier.fillMaxSize()) }
                Box(Modifier.fillMaxSize().pointerInput(player) {
                    detectTapGestures(
                        onTap = { call.toggleBars() },
                        onDoubleTap = { p ->
                            when {
                                p.x < size.width / 3 -> player.seekBack()
                                p.x > size.width * 2 / 3 -> player.seekForward()
                                else -> toggle()
                            }
                        },
                    )
                })
                val line = if (subtitles) Subtitles.at(cues, position) else null
                if (line != null) Text(
                    line,
                    Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = if (bars) 168.dp else 32.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 4.dp),
                    color = Color.White, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                )
            } else Column(Modifier.padding(start = 32.dp, end = 32.dp, bottom = 120.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val art = remember(meta) { meta.artworkData?.let { runCatching { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }?.asImageBitmap() }
                Box(Modifier.widthIn(max = 280.dp).fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(24.dp)).background(MoColors.Navy), contentAlignment = Alignment.Center) {
                    if (art != null) Image(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else Icon(Icons.Filled.Audiotrack, null, Modifier.size(96.dp), tint = MoColors.Teal)
                }
                Text(meta.title?.toString()?.takeIf { it.isNotBlank() } ?: name, Modifier.padding(top = 16.dp), color = Color.White, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                meta.artist?.toString()?.takeIf { it.isNotBlank() }?.let { Text(it, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodyLarge, maxLines = 1) }
            }

            if (bars || !video) Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.55f)).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                val at = drag?.let { (it * duration).toLong() } ?: position
                Slider(
                    if (duration > 0) (at.toFloat() / duration).coerceIn(0f, 1f) else 0f, { drag = it }, enabled = duration > 0,
                    onValueChangeFinished = { drag?.let { player.seekTo((it * duration).toLong()); position = (it * duration).toLong() }; drag = null },
                    colors = SliderDefaults.colors(thumbColor = MoColors.Teal, activeTrackColor = MoColors.Teal, inactiveTrackColor = Color.White.copy(alpha = 0.3f)),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(clock(at), Modifier.testTag("player_time"), color = Color.White, style = MaterialTheme.typography.labelMedium)
                    Text(clock(duration), color = Color.White, style = MaterialTheme.typography.labelMedium)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ speed = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.size]; player.setPlaybackSpeed(speed) }) {
                        Text((if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()) + "×", color = Color.White)
                    }
                    if (!video) Control(Icons.Filled.SkipPrevious, R.string.player_previous, calls.skip(-1))
                    Control(Icons.Filled.Replay10, R.string.player_back10, { player.seekBack() })
                    FilledIconButton({ toggle() }, Modifier.size(56.dp).testTag("player_toggle")) {
                        Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, stringResource(if (playing) R.string.player_pause else R.string.player_play), Modifier.size(32.dp))
                    }
                    Control(Icons.Filled.Forward10, R.string.player_forward10, { player.seekForward() })
                    if (!video) Control(Icons.Filled.SkipNext, R.string.player_next, calls.skip(1))
                    if (cues.isNotEmpty()) Control(if (subtitles) Icons.Filled.Subtitles else Icons.Filled.SubtitlesOff, R.string.player_subtitles, { subtitles = !subtitles })
                    if (video) Control(Icons.Filled.ScreenRotation, R.string.player_rotate, calls.rotate)
                }
            }
        }
    }
}

@Composable
private fun Control(icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, onClick: (() -> Unit)?) {
    IconButton({ onClick?.invoke() }, enabled = onClick != null) {
        Icon(icon, stringResource(label), tint = Color.White.copy(alpha = if (onClick != null) 1f else 0.3f))
    }
}
