@file:OptIn(ExperimentalMaterial3Api::class)

package com.simplecalc.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn as AndroidOptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.simplecalc.app.store.Entry
import com.simplecalc.app.store.Kind
import com.simplecalc.app.store.Session
import com.simplecalc.app.store.Vault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

@Composable
fun ViewerScreen(id: String, act: Actions) {
    val e = Vault.items.firstOrNull { it.id == id }
    if (e == null) {
        LaunchedEffect(Unit) { Nav.viewing = null }
        return
    }
    BackHandler { Nav.viewing = null }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(e.name, maxLines = 1) },
                navigationIcon = { IconButton(onClick = { Nav.viewing = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") } },
                actions = { TextButton(onClick = { act.export(listOf(e)) }) { Text("Exporter") } }
            )
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (e.kind) {
                Kind.IMAGE -> {
                    ImageViewer(e)
                    val sibs = Vault.items.filter { it.parent == e.parent && it.kind == Kind.IMAGE }.sortedBy { it.added }
                    val i = sibs.indexOfFirst { it.id == e.id }
                    Row(Modifier.align(Alignment.BottomCenter).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        FilledTonalButton(enabled = i > 0, onClick = { Nav.viewing = sibs[i - 1].id }) { Text("‹ Précédente") }
                        FilledTonalButton(enabled = i >= 0 && i < sibs.size - 1, onClick = { Nav.viewing = sibs[i + 1].id }) { Text("Suivante ›") }
                    }
                }
                Kind.VIDEO, Kind.AUDIO -> MediaScreen(e)
                Kind.TEXT -> TextViewer(e)
                Kind.PDF -> PdfViewer(e)
                else -> Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Aperçu non disponible pour ce type de fichier.")
                    Spacer(Modifier.height(12.dp))
                    Text(fmtSize(e.size), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { act.export(listOf(e)) }) { Text("Exporter") }
                }
            }
        }
    }
}

@Composable
private fun ImageViewer(e: Entry) {
    var bmp by remember(e.id) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(e.id) { mutableStateOf(false) }
    var scale by remember(e.id) { mutableFloatStateOf(1f) }
    var offset by remember(e.id) { mutableStateOf(Offset.Zero) }
    LaunchedEffect(e.id) {
        withContext(Dispatchers.IO) {
            try { bmp = Vault.loadImage(e); if (bmp == null) failed = true } catch (t: Throwable) { failed = true }
        }
    }
    Box(
        Modifier.fillMaxSize().pointerInput(e.id) {
            detectTransformGestures { _, pan, zoom, _ ->
                scale = (scale * zoom).coerceIn(1f, 8f)
                offset = if (scale <= 1f) Offset.Zero else offset + pan
            }
        },
        contentAlignment = Alignment.Center
    ) {
        val b = bmp
        if (b != null) {
            Image(
                b.asImageBitmap(), null,
                Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale; scaleY = scale
                    translationX = offset.x; translationY = offset.y
                },
                contentScale = ContentScale.Fit
            )
        } else if (failed) Text("Impossible d'afficher cette image.") else CircularProgressIndicator()
    }
}

/** Source de donnees Media3 qui lit un fichier du coffre en le dechiffrant a la volee (acces aleatoire). */
@AndroidOptIn(UnstableApi::class)
class VaultDataSource : BaseDataSource(false) {
    private var ch: SeekableByteChannel? = null
    private var uri: Uri? = null
    private var remaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val id = dataSpec.uri.toString().removePrefix("vault://")
        val c = Vault.openChannel(id)
        ch = c
        c.position(dataSpec.position)
        val size = c.size()
        remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) size - dataSpec.position else dataSpec.length
        if (remaining < 0) throw IOException("bad range")
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val want = minOf(remaining, length.toLong()).toInt()
        val n = ch!!.read(ByteBuffer.wrap(buffer, offset, want))
        if (n <= 0) return C.RESULT_END_OF_INPUT
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        try { ch?.close() } catch (e: IOException) { }
        ch = null
        uri = null
        if (opened) { opened = false; transferEnded() }
    }
}

@AndroidOptIn(UnstableApi::class)
@Composable
private fun MediaScreen(e: Entry) {
    val ctx = LocalContext.current
    val exo = remember(e.id) { ExoPlayer.Builder(ctx).build() }
    DisposableEffect(e.id) {
        Session.busy = true
        val factory = DataSource.Factory { VaultDataSource() }
        val src = ProgressiveMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(Uri.parse("vault://" + e.id)))
        exo.setMediaSource(src)
        exo.prepare()
        exo.playWhenReady = true
        onDispose {
            Session.busy = false
            exo.release()
        }
    }
    val audio = e.kind == Kind.AUDIO
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { c ->
            PlayerView(c).apply {
                player = exo
                if (audio) {
                    controllerShowTimeoutMs = 0
                    controllerHideOnTouch = false
                    showController()
                }
            }
        }
    )
}

@Composable
private fun TextViewer(e: Entry) {
    var text by remember(e.id) { mutableStateOf<String?>(null) }
    var truncated by remember(e.id) { mutableStateOf(false) }
    LaunchedEffect(e.id) {
        withContext(Dispatchers.IO) {
            try {
                val b = Vault.readBytes(e, 1_000_001)
                truncated = b.size > 1_000_000
                text = String(if (truncated) b.copyOf(1_000_000) else b, Charsets.UTF_8)
            } catch (t: Throwable) { text = "Lecture impossible." }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        val t = text
        if (t == null) CircularProgressIndicator() else {
            Text(t, style = MaterialTheme.typography.bodyMedium)
            if (truncated) Text("\n[Affichage limité aux 1 000 000 premiers octets]", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Rend un PDF en lisant le fichier chiffre a la demande (descripteur proxy : aucun fichier temporaire). */
private class PdfHolder(private val ctx: Context, private val e: Entry) {
    private var ch: SeekableByteChannel? = null
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private val thread = HandlerThread("pdf").apply { start() }

    @Synchronized
    fun open(): Int {
        val c = Vault.openChannel(e.id)
        ch = c
        val cb = object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long = c.size()
            override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                return synchronized(c) {
                    c.position(offset)
                    val bb = ByteBuffer.wrap(data, 0, size)
                    var total = 0
                    while (total < size) {
                        val n = c.read(bb)
                        if (n <= 0) break
                        total += n
                    }
                    total
                }
            }
            override fun onRelease() {}
        }
        val sm = ctx.getSystemService(Context.STORAGE_SERVICE) as StorageManager
        val p = sm.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, cb, Handler(thread.looper))
        pfd = p
        val r = PdfRenderer(p)
        renderer = r
        return r.pageCount
    }

    @Synchronized
    fun render(i: Int, width: Int): Bitmap? {
        val r = renderer ?: return null
        val page = r.openPage(i)
        try {
            val w = width.coerceAtLeast(200)
            val h = (w.toFloat() * page.height / page.width).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(AColor.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bmp
        } finally {
            page.close()
        }
    }

    @Synchronized
    fun close() {
        try { renderer?.close() } catch (t: Throwable) { }
        try { pfd?.close() } catch (t: Throwable) { }
        try { ch?.close() } catch (t: Throwable) { }
        renderer = null; pfd = null; ch = null
        thread.quitSafely()
    }
}

@Composable
private fun PdfViewer(e: Entry) {
    val ctx = LocalContext.current
    val holder = remember(e.id) { PdfHolder(ctx, e) }
    var count by remember(e.id) { mutableIntStateOf(-1) }
    DisposableEffect(e.id) { onDispose { holder.close() } }
    LaunchedEffect(e.id) {
        count = withContext(Dispatchers.IO) { try { holder.open() } catch (t: Throwable) { 0 } }
    }
    val width = ctx.resources.displayMetrics.widthPixels
    when {
        count < 0 -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        count == 0 -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Impossible d'ouvrir ce PDF.") }
        else -> LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(count) { i ->
                val page by produceState<Bitmap?>(null, i) {
                    value = withContext(Dispatchers.IO) { try { holder.render(i, width) } catch (t: Throwable) { null } }
                }
                val b = page
                if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
                else Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
        }
    }
}
