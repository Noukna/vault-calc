package com.simplecalc.app.store

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.util.LruCache
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.crypto.tink.subtle.AesGcmHkdfStreaming
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.security.MessageDigest
import java.util.UUID

enum class Kind { FOLDER, IMAGE, VIDEO, AUDIO, TEXT, PDF, OTHER }

class Entry(
    val id: String, val name: String, val mime: String, val size: Long, val added: Long,
    val parent: String, val folder: Boolean, val key: ByteArray?, val thumb: String?
) {
    fun edit(name: String = this.name, parent: String = this.parent) =
        Entry(id, name, mime, size, added, parent, folder, key, thumb)

    val kind: Kind
        get() {
            if (folder) return Kind.FOLDER
            val m = mime.lowercase()
            val ext = name.substringAfterLast('.', "").lowercase()
            return when {
                m.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif") -> Kind.IMAGE
                m.startsWith("video/") || ext in setOf("mp4", "mkv", "webm", "mov", "3gp", "m4v", "avi") -> Kind.VIDEO
                m.startsWith("audio/") || ext in setOf("mp3", "m4a", "aac", "wav", "ogg", "flac", "opus") -> Kind.AUDIO
                m == "application/pdf" || ext == "pdf" -> Kind.PDF
                m.startsWith("text/") || ext in setOf("txt", "md", "csv", "json", "xml", "log") -> Kind.TEXT
                else -> Kind.OTHER
            }
        }
}

object Vault {
    private lateinit var ctx: Context
    private lateinit var dir: File
    private var mk: ByteArray? = null

    var open by mutableStateOf(false)
        private set
    var items by mutableStateOf<List<Entry>>(emptyList())
        private set

    private val thumbs = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun init(app: Context) {
        ctx = app.applicationContext
        dir = File(ctx.filesDir, "d")
        dir.mkdirs()
    }

    // ---------- fichiers de base ----------

    private fun streamer(key: ByteArray) = AesGcmHkdfStreaming(key, "HmacSha256", 32, 1 shl 20, 0)
    private fun aad(id: String, thumb: Boolean) = (if (thumb) "t:$id" else "f:$id").toByteArray(Charsets.UTF_8)
    private fun newId() = UUID.randomUUID().toString().replace("-", "")

    private fun atomicWrite(name: String, bytes: ByteArray) {
        val tmp = File(dir, "$name.t")
        val dst = File(dir, name)
        FileOutputStream(tmp).use { it.write(bytes); it.flush(); it.fd.sync() }
        if (dst.exists()) {
            val bak = File(dir, "$name.b")
            bak.delete()
            dst.renameTo(bak)
        }
        if (!tmp.renameTo(dst)) throw IOException("rename")
    }

    private fun readHeader(): Header? {
        for (n in listOf("h", "h.b")) {
            val f = File(dir, n)
            if (f.exists()) Header.parse(f.readBytes())?.let { return it }
        }
        return null
    }

    fun exists(): Boolean = File(dir, "h").exists() || File(dir, "h.b").exists()

    // ---------- index chiffre ----------

    private fun encodeIndex(list: List<Entry>): ByteArray {
        val arr = JSONArray()
        for (e in list) {
            arr.put(JSONObject().apply {
                put("id", e.id); put("n", e.name); put("m", e.mime); put("s", e.size)
                put("t", e.added); put("p", e.parent); put("f", e.folder)
                put("k", e.key?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: "")
                put("th", e.thumb ?: "")
            })
        }
        return JSONObject().put("v", 1).put("items", arr).toString().toByteArray(Charsets.UTF_8)
    }

    private fun decodeIndex(b: ByteArray): List<Entry> {
        val arr = JSONObject(String(b, Charsets.UTF_8)).getJSONArray("items")
        val out = ArrayList<Entry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val k = o.getString("k")
            out.add(
                Entry(
                    o.getString("id"), o.getString("n"), o.getString("m"), o.getLong("s"),
                    o.getLong("t"), o.getString("p"), o.getBoolean("f"),
                    if (k.isEmpty()) null else Base64.decode(k, Base64.NO_WRAP),
                    o.getString("th").ifEmpty { null }
                )
            )
        }
        return out
    }

    private fun saveIndex() {
        val m = mk ?: throw IllegalStateException("locked")
        val blob = Crypto.seal(Crypto.subKey(m, "index"), encodeIndex(items), "idx".toByteArray())
        atomicWrite("i", blob)
    }

    private fun loadIndex(m: ByteArray): List<Entry> {
        val key = Crypto.subKey(m, "index")
        var any = false
        for (n in listOf("i", "i.b")) {
            val f = File(dir, n)
            if (!f.exists()) continue
            any = true
            try {
                return decodeIndex(Crypto.open(key, f.readBytes(), "idx".toByteArray()))
            } catch (e: Exception) { }
        }
        // Pas d'index du tout (coffre neuf) : liste vide. Index illisible : on refuse d'ouvrir
        // plutot que d'ecraser des donnees.
        if (any) throw IOException("index corrupted")
        return emptyList()
    }

    private fun commitItems(l: List<Entry>) {
        items = l
        saveIndex()
    }

    // ---------- cycle de vie ----------

    fun create(code: ByteArray): Boolean {
        return try {
            val m = Crypto.random(32)
            val h = Keys.wrap(m, code)
            atomicWrite("h", h.encode())
            mk = m
            items = emptyList()
            saveIndex()
            open = true
            true
        } catch (t: Throwable) {
            false
        }
    }

    fun unlock(code: ByteArray): Boolean {
        return try {
            val h = readHeader() ?: return false
            val m = Keys.unwrap(h, code) ?: return false
            val list = loadIndex(m)
            mk = m
            items = list
            open = true
            true
        } catch (t: Throwable) {
            false
        }
    }

    fun lock() {
        mk?.fill(0)
        mk = null
        items.forEach { it.key?.fill(0) }
        items = emptyList()
        thumbs.evictAll()
        open = false
    }

    fun changeCode(old: ByteArray, new: ByteArray): Boolean {
        return try {
            val m = mk ?: return false
            val h = readHeader() ?: return false
            val check = Keys.unwrap(h, old) ?: return false
            Crypto.wipe(check)
            atomicWrite("h", Keys.wrap(m, new).encode())
            true
        } catch (t: Throwable) {
            false
        }
    }

    // ---------- import ----------

    private fun guessMime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    /**
     * Chiffre un fichier, VERIFIE la copie (relecture + SHA-256), puis l'ajoute a l'index.
     * Retourne true seulement si la copie chiffree est verifiee.
     */
    fun importOne(uri: Uri, parent: String, onBytes: (Long) -> Unit, cancelled: () -> Boolean): Boolean {
        if (mk == null) return false
        val cr = ctx.contentResolver
        var name = "fichier"
        cr.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (ni >= 0) name = c.getString(ni) ?: name
            }
        }
        val mime = cr.getType(uri) ?: guessMime(name)
        val id = newId()
        val key = Crypto.random(32)
        val f = File(dir, id)
        var thumbName: String? = null
        try {
            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            val input = cr.openInputStream(uri) ?: throw IOException("open")
            input.use { inp ->
                streamer(key).newEncryptingStream(FileOutputStream(f), aad(id, false)).use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        if (cancelled()) throw IOException("cancelled")
                        val n = inp.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n)
                        out.write(buf, 0, n)
                        total += n
                        onBytes(n.toLong())
                    }
                }
            }
            FileOutputStream(f, true).use { it.fd.sync() }

            // verification : relecture complete via le flux dechiffrant
            val md2 = MessageDigest.getInstance("SHA-256")
            var total2 = 0L
            streamer(key).newDecryptingStream(FileInputStream(f), aad(id, false)).use { inp ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    md2.update(buf, 0, n)
                    total2 += n
                }
            }
            if (total2 != total || !MessageDigest.isEqual(md.digest(), md2.digest())) throw IOException("verify")

            thumbName = makeThumb(uri, mime, id, key)
            val e = Entry(id, name, mime, total, System.currentTimeMillis(), parent, false, key, thumbName)
            synchronized(this) { commitItems(items + e) }
            return true
        } catch (t: Throwable) {
            f.delete()
            thumbName?.let { File(dir, it).delete() }
            return false
        }
    }

    private fun scaleDown(b: Bitmap, max: Int): Bitmap {
        val r = max.toFloat() / maxOf(b.width, b.height)
        if (r >= 1f) return b
        return Bitmap.createScaledBitmap(b, (b.width * r).toInt().coerceAtLeast(1), (b.height * r).toInt().coerceAtLeast(1), true)
    }

    private fun rotate(b: Bitmap, orientation: Int): Bitmap {
        val deg = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return b
        }
        val m = Matrix().apply { postRotate(deg) }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    private fun makeThumb(uri: Uri, mime: String, id: String, key: ByteArray): String? {
        return try {
            val cr = ctx.contentResolver
            var bmp: Bitmap? = null
            if (mime.startsWith("image/")) {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
                var s = 1
                while (o.outWidth / (s * 2) >= 320 && o.outHeight / (s * 2) >= 320) s *= 2
                val o2 = BitmapFactory.Options().apply { inSampleSize = s }
                bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o2) }
                val orient = try {
                    cr.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } ?: 1
                } catch (e: Exception) { 1 }
                if (bmp != null) bmp = rotate(bmp, orient)
            } else if (mime.startsWith("video/")) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(ctx, uri)
                    bmp = r.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } finally {
                    r.release()
                }
            }
            if (bmp == null) return null
            val bos = ByteArrayOutputStream()
            scaleDown(bmp, 320).compress(Bitmap.CompressFormat.JPEG, 80, bos)
            val tid = newId()
            streamer(key).newEncryptingStream(FileOutputStream(File(dir, tid)), aad(id, true)).use { it.write(bos.toByteArray()) }
            tid
        } catch (t: Throwable) {
            null
        }
    }

    // ---------- lecture ----------

    private fun readAll(f: File, key: ByteArray, aad: ByteArray, max: Int): ByteArray {
        val bos = ByteArrayOutputStream()
        streamer(key).newDecryptingStream(FileInputStream(f), aad).use { inp ->
            val buf = ByteArray(64 * 1024)
            while (bos.size() < max) {
                val n = inp.read(buf)
                if (n < 0) break
                bos.write(buf, 0, n)
            }
        }
        val all = bos.toByteArray()
        return if (all.size > max) all.copyOf(max) else all
    }

    fun readBytes(e: Entry, max: Int): ByteArray {
        val key = e.key ?: throw IOException("key")
        return readAll(File(dir, e.id), key, aad(e.id, false), max)
    }

    fun thumb(e: Entry): Bitmap? {
        thumbs.get(e.id)?.let { return it }
        val tn = e.thumb ?: return null
        val key = e.key ?: return null
        return try {
            val b = readAll(File(dir, tn), key, aad(e.id, true), 2_000_000)
            BitmapFactory.decodeByteArray(b, 0, b.size)?.also { thumbs.put(e.id, it) }
        } catch (ex: Throwable) {
            null
        }
    }

    /** Image complete, reduite en memoire (cote max 2560 px), orientation EXIF appliquee. */
    fun loadImage(e: Entry): Bitmap? {
        val b = readBytes(e, 80_000_000)
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        var s = 1
        while (o.outWidth / s > 2560 || o.outHeight / s > 2560) s *= 2
        val o2 = BitmapFactory.Options().apply { inSampleSize = s }
        val bmp = BitmapFactory.decodeByteArray(b, 0, b.size, o2) ?: return null
        val orient = try {
            ExifInterface(ByteArrayInputStream(b)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
        } catch (ex: Exception) { 1 }
        return rotate(bmp, orient)
    }

    /** Canal dechiffrant avec acces aleatoire (lecture video / PDF a la volee, rien sur disque). */
    fun openChannel(id: String): SeekableByteChannel {
        val e = items.firstOrNull { it.id == id } ?: throw IOException("not found")
        val key = e.key ?: throw IOException("key")
        val ch = FileInputStream(File(dir, e.id)).channel
        return streamer(key).newSeekableDecryptingChannel(ch, aad(e.id, false))
    }

    fun exportTo(e: Entry, out: OutputStream, onBytes: (Long) -> Unit) {
        val key = e.key ?: throw IOException("key")
        streamer(key).newDecryptingStream(FileInputStream(File(dir, e.id)), aad(e.id, false)).use { inp ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = inp.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                onBytes(n.toLong())
            }
        }
        out.flush()
    }

    // ---------- organisation ----------

    fun createFolder(name: String, parent: String) {
        val e = Entry(newId(), name, "", 0, System.currentTimeMillis(), parent, true, null, null)
        synchronized(this) { commitItems(items + e) }
    }

    fun rename(id: String, name: String) {
        synchronized(this) { commitItems(items.map { if (it.id == id) it.edit(name = name) else it }) }
    }

    fun withDescendants(ids: Set<String>): Set<String> {
        val res = ids.toMutableSet()
        var changed = true
        while (changed) {
            changed = false
            for (e in items) if (e.parent in res && res.add(e.id)) changed = true
        }
        return res
    }

    fun move(ids: Set<String>, newParent: String) {
        if (newParent in withDescendants(ids)) return
        synchronized(this) { commitItems(items.map { if (it.id in ids) it.edit(parent = newParent) else it }) }
    }

    fun delete(ids: Set<String>) {
        val all = withDescendants(ids)
        val targets = items.filter { it.id in all }
        synchronized(this) {
            commitItems(items.filter { it.id !in all })
            saveIndex() // 2e ecriture : la sauvegarde "i.b" ne contient plus les cles supprimees
        }
        // Le contenu est chiffre et sa cle n'existe plus : effacement cryptographique.
        for (e in targets) {
            if (!e.folder) {
                File(dir, e.id).delete()
                e.thumb?.let { File(dir, it).delete() }
            }
            thumbs.remove(e.id)
            e.key?.fill(0)
        }
    }

    // ---------- sauvegarde / restauration (phrase de passe separee, sans cle d'appareil) ----------

    fun backup(out: OutputStream, pass: ByteArray, onBytes: (Long) -> Unit) {
        val salt = Crypto.random(16)
        val key = Crypto.argon2(pass, salt, Keys.MEM_KB, Keys.ITERS, Keys.PAR)
        try {
            out.write(
                ByteBuffer.allocate(32).put("SCB1".toByteArray(Charsets.US_ASCII))
                    .putInt(Keys.MEM_KB).putInt(Keys.ITERS).putInt(Keys.PAR).put(salt).array()
            )
            val snapshot = items
            DataOutputStream(BufferedOutputStream(streamer(key).newEncryptingStream(out, "bk".toByteArray()))).use { d ->
                val idx = encodeIndex(snapshot)
                d.writeInt(idx.size); d.write(idx)
                val names = snapshot.filter { !it.folder }.flatMap { listOfNotNull(it.id, it.thumb) }
                d.writeInt(names.size)
                val buf = ByteArray(256 * 1024)
                for (fn in names) {
                    val f = File(dir, fn)
                    d.writeUTF(fn); d.writeLong(f.length())
                    FileInputStream(f).use { inp ->
                        while (true) {
                            val n = inp.read(buf)
                            if (n < 0) break
                            d.write(buf, 0, n)
                            onBytes(n.toLong())
                        }
                    }
                }
            }
        } finally {
            Crypto.wipe(key)
        }
    }

    private fun readFully(i: InputStream, b: ByteArray) {
        var o = 0
        while (o < b.size) {
            val n = i.read(b, o, b.size - o)
            if (n < 0) throw EOFException()
            o += n
        }
    }

    /** Fusionne une sauvegarde dans le coffre ouvert. Retourne le nombre d'elements ajoutes, ou -1. */
    fun restore(input: InputStream, pass: ByteArray, onBytes: (Long) -> Unit): Int {
        val written = ArrayList<File>()
        var key: ByteArray? = null
        try {
            val hdr = ByteArray(32)
            readFully(input, hdr)
            val bb = ByteBuffer.wrap(hdr)
            val magic = ByteArray(4); bb.get(magic)
            if (!magic.contentEquals("SCB1".toByteArray(Charsets.US_ASCII))) return -1
            val mem = bb.getInt(); val iters = bb.getInt(); val par = bb.getInt()
            if (mem !in 8..262144 || iters !in 1..10 || par !in 1..4) return -1
            val salt = ByteArray(16); bb.get(salt)
            key = Crypto.argon2(pass, salt, mem, iters, par)
            var added = 0
            DataInputStream(BufferedInputStream(streamer(key).newDecryptingStream(input, "bk".toByteArray()))).use { d ->
                val n = d.readInt()
                if (n < 0 || n > 64_000_000) return -1
                val idx = ByteArray(n); d.readFully(idx)
                val incoming = decodeIndex(idx)
                val cnt = d.readInt()
                if (cnt < 0 || cnt > 2_000_000) return -1
                val hex = Regex("[0-9a-f]{32}")
                val buf = ByteArray(256 * 1024)
                repeat(cnt) {
                    val fn = d.readUTF()
                    if (!hex.matches(fn)) throw IOException("bad name")
                    var left = d.readLong()
                    val f = File(dir, fn)
                    written.add(f)
                    FileOutputStream(f).use { o ->
                        while (left > 0) {
                            val r = d.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (r < 0) throw EOFException()
                            o.write(buf, 0, r)
                            left -= r
                            onBytes(r.toLong())
                        }
                    }
                }
                synchronized(this) {
                    val have = items.map { it.id }.toSet()
                    val add = incoming.filter { it.id !in have }
                    added = add.size
                    commitItems(items + add)
                }
            }
            return added
        } catch (t: Throwable) {
            written.forEach { it.delete() }
            return -1
        } finally {
            Crypto.wipe(key)
        }
    }
}
