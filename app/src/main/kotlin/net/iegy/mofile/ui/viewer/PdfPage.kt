package net.iegy.mofile.ui.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.times
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.iegy.mofile.R
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Android's own PDF engine, which allows one page at a time and no use after closing. */
class PdfDoc private constructor(private val renderer: PdfRenderer) {
    private val lock = Mutex()
    private var closed = false
    val pages = renderer.pageCount

    /** The page drawn [width] pixels wide, or smaller when it would not fit in a sane amount of memory. */
    suspend fun render(index: Int, width: Int): Bitmap? = withContext(Dispatchers.IO) {
        lock.withLock {
            if (closed) return@withLock null
            runCatching {
                renderer.openPage(index).use { p ->
                    val ratio = p.height.toFloat() / p.width
                    val w = min(width.toFloat(), sqrt(MAX_PIXELS / ratio)).roundToInt().coerceAtLeast(1)
                    Bitmap.createBitmap(w, (w * ratio).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
                        it.eraseColor(android.graphics.Color.WHITE)
                        p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }.getOrNull()
        }
    }

    suspend fun close() = withContext(NonCancellable + Dispatchers.IO) { lock.withLock { if (!closed) { closed = true; renderer.close() } } }

    companion object {
        private const val MAX_PIXELS = 10_000_000f

        /** Null for a damaged, empty or password-protected file. */
        suspend fun open(ctx: Context, model: Any): PdfDoc? = withContext(Dispatchers.IO) {
            val fd = runCatching {
                if (model is File) ParcelFileDescriptor.open(model, ParcelFileDescriptor.MODE_READ_ONLY) else ctx.contentResolver.openFileDescriptor(model as Uri, "r")
            }.getOrNull() ?: return@withContext null
            val r = try { PdfRenderer(fd) } catch (_: Exception) { runCatching { fd.close() }; return@withContext null }
            if (r.pageCount > 0) PdfDoc(r) else { r.close(); null }
        }
    }
}

private val NIGHT = ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)))

@Composable
fun PdfPage(doc: PdfDoc, night: Boolean, closeScope: kotlinx.coroutines.CoroutineScope) {
    DisposableEffect(doc) { onDispose { closeScope.launch { doc.close() } } }
    val list = rememberLazyListState()
    val across = rememberScrollState()
    val scope = rememberCoroutineScope()
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    var ask by remember { mutableStateOf(false) }
    val ratios = remember(doc) { androidx.compose.runtime.mutableStateMapOf<Int, Float>() }

    fun zoomTo(to: Float, at: Offset, pan: Offset = Offset.Zero) {
        val by = to / zoom
        if (by == 1f && pan == Offset.Zero) return
        val x = (across.value + at.x) * by - at.x - pan.x
        val y = (list.firstVisibleItemScrollOffset + at.y) * (by - 1) - pan.y
        zoom = to
        scope.launch { androidx.compose.runtime.withFrameNanos {}; across.scrollTo(x.roundToInt()) } // the new width exists only after this frame
        list.dispatchRawDelta(y)
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant).testTag("pdf")
                .pointerInput(doc) { detectTapGestures(onDoubleTap = { zoomTo(if (zoom > 1.1f) 1f else 2.5f, it) }) }
                .pointerInput(doc) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        do {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            if (ev.changes.count { it.pressed } >= 2) {
                                zoomTo((zoom * ev.calculateZoom()).coerceIn(1f, 5f), ev.calculateCentroid(useCurrent = false), ev.calculatePan())
                                ev.changes.forEach { it.consume() }
                            }
                        } while (ev.changes.any { it.pressed })
                    }
                },
        ) {
            val base = maxWidth
            val px = with(LocalDensity.current) { (base * zoom).toPx() }.roundToInt()
            Box(Modifier.fillMaxSize().horizontalScroll(across)) {
                LazyColumn(Modifier.width(zoom * base).fillMaxHeight(), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(doc.pages) { i ->
                        var page by remember(doc, i) { mutableStateOf<Bitmap?>(null) }
                        LaunchedEffect(doc, i, px) {
                            if (page != null) delay(200) // while pinching, stretch what is there
                            doc.render(i, px)?.let { page = it; ratios[i] = it.height.toFloat() / it.width }
                        }
                        val ratio = ratios[i] ?: ratios[0] ?: 1.414f
                        Box(Modifier.fillMaxWidth().height(zoom * base * ratio).background(if (night) Color.Black else Color.White), contentAlignment = Alignment.Center) {
                            page?.let { Image(it.asImageBitmap(), (i + 1).toString(), Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds, colorFilter = if (night) NIGHT else null) }
                                ?: CircularProgressIndicator()
                        }
                    }
                }
            }
            val current by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.maxByOrNull { minOf(it.offset + it.size, list.layoutInfo.viewportEndOffset) - maxOf(it.offset, 0) }?.index ?: 0 } }
            Text(
                "${current + 1} / ${doc.pages}",
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.7f))
                    .clickable { ask = true }.padding(horizontal = 16.dp, vertical = 8.dp),
                color = Color.White, style = MaterialTheme.typography.labelLarge,
            )
        }
    }
    if (ask) {
        var text by remember { mutableStateOf("") }
        val target = net.iegy.mofile.core.search.ArabicNormalizer.asciiDigits(text).toIntOrNull()?.takeIf { it in 1..doc.pages }
        AlertDialog(
            { ask = false },
            title = { Text(stringResource(R.string.pdf_go_to)) },
            text = { OutlinedTextField(text, { text = it }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), placeholder = { Text("1 – ${doc.pages}") }) },
            confirmButton = { TextButton({ ask = false; scope.launch { list.scrollToItem(target!! - 1) } }, enabled = target != null) { Text(stringResource(R.string.pdf_go)) } },
            dismissButton = { TextButton({ ask = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
