package net.iegy.mofile.ui.viewer

import android.os.Build
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.toSize
import coil3.compose.AsyncImage
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private const val MAX_ZOOM = 8f
private const val SHARP_PX = 4096

/** One picture: pinch or double tap to zoom, drag to move. At the edge the drag turns the page instead. */
@Composable
fun ImagePage(model: Any?, name: String, active: Boolean, onTap: () -> Unit, onFail: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val tap by rememberUpdatedState(onTap)
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(Size.Zero) }
    var picture by remember { mutableStateOf(Size.Unspecified) }
    var sharp by remember { mutableStateOf(false) }
    LaunchedEffect(active) { if (!active) { scale = 1f; offset = Offset.Zero; sharp = false } }

    fun clamp(o: Offset, s: Float): Offset {
        val fit = if (picture.isSpecified && picture.width > 0 && picture.height > 0) min(box.width / picture.width, box.height / picture.height) else 0f
        val shown = if (fit > 0f) Size(picture.width * fit, picture.height * fit) else box
        val x = max(0f, (shown.width * s - box.width) / 2)
        val y = max(0f, (shown.height * s - box.height) / 2)
        return Offset(o.x.coerceIn(-x, x), o.y.coerceIn(-y, y))
    }
    fun zoomTo(s: Float, focus: Offset, pan: Offset = Offset.Zero) {
        val at = focus - Offset(box.width / 2, box.height / 2)
        offset = clamp((offset - at) * (s / scale) + at + pan, s)
        scale = s
        if (s > 1.3f) sharp = true
    }

    Box(
        Modifier.fillMaxSize().onSizeChanged { box = it.toSize() }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { tap() },
                    onDoubleTap = { p -> scope.launch { animate(scale, if (scale > 1.1f) 1f else 3f) { v, _ -> zoomTo(v, p) } } },
                )
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var moving = false
                    do {
                        val ev = awaitPointerEvent()
                        val pan = ev.calculatePan()
                        if (ev.changes.count { it.pressed } >= 2) {
                            zoomTo((scale * ev.calculateZoom()).coerceIn(1f, MAX_ZOOM), ev.calculateCentroid(useCurrent = false), pan)
                            ev.changes.forEach { it.consume() }
                            moving = true
                        } else if (scale > 1f && ev.changes.any { it.positionChanged() }) {
                            val to = clamp(offset + pan, scale)
                            if (moving || to.x != offset.x || abs(pan.y) > abs(pan.x)) {
                                offset = to; moving = true
                                ev.changes.forEach { it.consume() }
                            }
                        }
                    } while (ev.changes.any { it.pressed })
                }
            },
    ) {
        val layer = Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }
        // GIF and animated WebP move here only; in lists they stay still.
        val animated = remember { if (Build.VERSION.SDK_INT >= 28) AnimatedImageDecoder.Factory() else GifDecoder.Factory() }
        if (model != null) AsyncImage(
            remember(model) { ImageRequest.Builder(ctx).data(model).decoderFactory(animated).memoryCacheKeyExtra("viewer", "1").build() },
            name, layer,
            onSuccess = { picture = it.painter.intrinsicSize }, onError = { onFail() },
        )
        // The first copy is only as sharp as the screen; zooming in brings the full picture.
        if (model != null && sharp) AsyncImage(
            remember(model) { ImageRequest.Builder(ctx).data(model).size(SHARP_PX, SHARP_PX).memoryCachePolicy(CachePolicy.DISABLED).build() }, null, layer,
        )
    }
}
