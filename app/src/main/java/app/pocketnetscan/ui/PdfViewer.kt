package app.pocketnetscan.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.pocketnetscan.tools.Share
import app.pocketnetscan.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saved PDF reports (files/reports), newest first. */
object Reports {
    fun dir(ctx: Context): File = File(ctx.filesDir, "reports").apply { mkdirs() }
    fun newFile(ctx: Context, prefix: String): File = File(dir(ctx), "${prefix}_${Share.stamp()}.pdf")
    /** Changes whenever a report is added or deleted (lists reload). */
    val changed = MutableStateFlow(0)
    fun list(ctx: Context): List<File> = (dir(ctx).listFiles { f -> f.name.endsWith(".pdf") } ?: emptyArray()).sortedByDescending { it.lastModified() }
    fun delete(f: File) { f.delete(); changed.value++ }
    /** Report shown in the viewer; null = closed. */
    val open = MutableStateFlow<File?>(null)
    fun show(f: File) { changed.value++; open.value = f }

    /** "netzwerktest_2026-12-23_181500.pdf" → "Netzwerktest · 23.12.2026 18:15". */
    fun title(f: File): String {
        val kind = when (f.name.substringBefore('_')) { "netzwerktest" -> tr("Netzwerktest"); "netzwerkbericht" -> tr("Netzwerkbericht"); else -> f.nameWithoutExtension }
        return kind + " · " + SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date(f.lastModified()))
    }
}

/** List of saved reports: tap opens the viewer. */
@Composable
fun ReportList(max: Int = 50) {
    val ctx = LocalContext.current
    val ver by Reports.changed.collectAsState()
    val files = remember(ver) { Reports.list(ctx) }
    var ask by remember { mutableStateOf<File?>(null) }
    if (files.isEmpty()) { Text(tr("Noch keine Berichte gespeichert."), color = C.dim, fontSize = 12.sp); return }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (f in files.take(max)) Card(Modifier.clickable { Reports.show(f) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.PictureAsPdf, null, tint = C.accent)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(Reports.title(f), color = C.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${(f.length() + 1023) / 1024} KB", color = C.dim, fontSize = 11.sp)
                }
                IconButton({ Share.file(ctx, f, "application/pdf", Reports.title(f)) }) { Icon(Icons.Filled.Share, tr("Teilen"), tint = C.dim) }
                IconButton({ ask = f }) { Icon(Icons.Filled.Delete, tr("Löschen"), tint = C.dim) }
            }
        }
    }
    ask?.let { f ->
        AlertDialog({ ask = null }, confirmButton = { TextButton({ Reports.delete(f); ask = null }) { Text(tr("Löschen")) } },
            dismissButton = { TextButton({ ask = null }) { Text(tr("Abbrechen")) } },
            title = { Text(tr("Bericht löschen?")) }, text = { Text(Reports.title(f)) })
    }
}

/** Full-screen viewer for [Reports.open]: pages rendered with Android's PdfRenderer, pinch to zoom. */
@Composable
fun PdfViewerHost() {
    val f by Reports.open.collectAsState()
    val file = f ?: return
    Dialog({ Reports.open.value = null }, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        PdfViewer(file) { Reports.open.value = null }
    }
}

@Composable
private fun PdfViewer(file: File, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val lock = remember { Mutex() }
    var error by remember { mutableStateOf("") }
    val renderer = remember(file) {
        try { PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)) } catch (e: Exception) { error = e.message ?: "?"; null }
    }
    DisposableEffect(renderer) { onDispose { try { renderer?.close() } catch (_: Exception) {} } }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Column(Modifier.fillMaxSize().background(C.bg)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Zurück"), tint = C.text) }
            Column(Modifier.weight(1f)) {
                Text(Reports.title(file), color = C.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                renderer?.let { Text(tr("{0} Seiten", it.pageCount), color = C.dim, fontSize = 11.sp) }
            }
            IconButton({ Share.file(ctx, file, "application/pdf", Reports.title(file)) }) { Icon(Icons.Filled.Share, tr("Teilen"), tint = C.text) }
            IconButton({ Reports.delete(file); onClose() }) { Icon(Icons.Filled.Delete, tr("Löschen"), tint = C.text) }
        }
        if (error.isNotEmpty() || renderer == null) { Hint(tr("PDF kann nicht geöffnet werden: {0}", error), C.bad); return@Column }
        Box(Modifier.fillMaxSize().pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ ->
                scale = (scale * zoom).coerceIn(1f, 5f)
                offset = if (scale == 1f) Offset.Zero else Offset(offset.x + pan.x, offset.y + pan.y)
            }
        }) {
            LazyColumn(Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(renderer.pageCount) { i -> PdfPage(renderer, lock, i) }
                item { Spacer(Modifier.padding(16.dp)) }
            }
        }
    }
}

@Composable
private fun PdfPage(r: PdfRenderer, lock: Mutex, index: Int) {
    var bmp by remember(index) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(index) {
        bmp = withContext(Dispatchers.IO) {
            lock.withLock {   // PdfRenderer allows one open page at a time
                r.openPage(index).use { p ->
                    val w = 1240; val h = (w.toFloat() * p.height / p.width).toInt()
                    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
                        b.eraseColor(android.graphics.Color.WHITE)
                        p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
        }
    }
    val b = bmp
    if (b == null) Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).aspectRatio(595f / 842f).background(Color.White))
    else Image(b.asImageBitmap(), tr("Seite {0}", index + 1), Modifier.fillMaxWidth().padding(horizontal = 8.dp).aspectRatio(b.width.toFloat() / b.height))
}
