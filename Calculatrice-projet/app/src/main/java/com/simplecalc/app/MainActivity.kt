package com.simplecalc.app

import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.simplecalc.app.calc.CalcState
import com.simplecalc.app.calc.CalculatorScreen
import com.simplecalc.app.store.Entry
import com.simplecalc.app.store.Prefs
import com.simplecalc.app.store.Session
import com.simplecalc.app.store.Vault
import com.simplecalc.app.ui.Actions
import com.simplecalc.app.ui.Nav
import com.simplecalc.app.ui.Ui
import com.simplecalc.app.ui.VaultApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Selecteur multi-fichiers qui demande aussi l'acces en ecriture (pour supprimer les originaux). */
class OpenDocs : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent {
        val i = super.createIntent(context, input)
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        return i
    }
}

class MainActivity : ComponentActivity(), Actions {

    private val calc = CalcState()
    private val unlocking = AtomicBoolean(false)
    private val jobs = AtomicInteger(0)
    @Volatile private var foreground = false

    private var pendingExport: Entry? = null
    private var pendingList: List<Entry> = emptyList()
    private var pendingPass: String? = null
    private var screenReceiver: BroadcastReceiver? = null

    // ---------------- selecteurs systeme ----------------

    private val importLauncher = registerForActivityResult(OpenDocs()) { uris ->
        Session.external = false
        if (uris.isNotEmpty() && Vault.open) doImport(uris, Nav.folder)
    }

    private val exportOne = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        Session.external = false
        val e = pendingExport
        pendingExport = null
        if (uri != null && e != null && Vault.open) {
            runJob("Export en cours…") {
                contentResolver.openOutputStream(uri)?.use { Vault.exportTo(e, it) { } } ?: throw IllegalStateException()
                "Fichier exporté."
            }
        }
    }

    private val exportTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        Session.external = false
        val list = pendingList
        pendingList = emptyList()
        if (tree != null && list.isNotEmpty() && Vault.open) {
            runJob("Export en cours…") {
                val dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                var n = 0
                for (e in list) {
                    val d = DocumentsContract.createDocument(
                        contentResolver, dir, e.mime.ifEmpty { "application/octet-stream" }, e.name
                    ) ?: continue
                    contentResolver.openOutputStream(d)?.use { Vault.exportTo(e, it) { } }
                    n++
                }
                "$n fichier(s) exporté(s)."
            }
        }
    }

    private val backupLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        Session.external = false
        val pass = pendingPass
        pendingPass = null
        if (uri != null && pass != null && Vault.open) {
            runJob("Création de la sauvegarde…") {
                val pb = pass.toByteArray()
                try {
                    contentResolver.openOutputStream(uri)?.use { Vault.backup(it, pb) { } } ?: throw IllegalStateException()
                } finally { pb.fill(0) }
                "Sauvegarde créée. Conservez-la ailleurs que sur ce téléphone, ainsi que votre phrase de passe."
            }
        }
    }

    private val restoreLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        Session.external = false
        val pass = pendingPass
        pendingPass = null
        if (uri != null && pass != null && Vault.open) {
            runJob("Restauration en cours…") {
                val pb = pass.toByteArray()
                val n = try {
                    contentResolver.openInputStream(uri)?.use { Vault.restore(it, pb) { } } ?: -1
                } finally { pb.fill(0) }
                if (n < 0) "Échec : phrase de passe incorrecte ou fichier invalide." else "$n élément(s) restauré(s)."
            }
        }
    }

    private val deleteLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        Session.external = false
    }

    // ---------------- cycle de vie ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Vault.init(applicationContext)
        Prefs.init(applicationContext)
        // Activite (re)creee : on repart toujours verrouille.
        if (Vault.open) lockNow()

        setContent { AppTheme { Root() } }

        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) { if (jobs.get() == 0) lockNow() }
        }
        ContextCompat.registerReceiver(this, r, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        screenReceiver = r

        lifecycleScope.launch {
            snapshotFlow { Vault.open }.collect { open ->
                if (open) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }

        lifecycleScope.launch {
            while (true) {
                delay(3000)
                if (!Vault.open) continue
                val now = SystemClock.elapsedRealtime()
                if (Session.external && now - Session.extAt > 300_000) {
                    Session.external = false
                    lockNow()
                    continue
                }
                if (Session.external || Session.busy || jobs.get() > 0) continue
                if (now - Session.lastTouch > Prefs.autoLockSec * 1000L) lockNow()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        foreground = true
    }

    override fun onStop() {
        super.onStop()
        foreground = false
        if (Vault.open && !Session.external && jobs.get() == 0) lockNow()
    }

    override fun onDestroy() {
        screenReceiver?.let { try { unregisterReceiver(it) } catch (e: Exception) { } }
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        Session.touch()
        return super.dispatchTouchEvent(ev)
    }

    // ---------------- UI ----------------

    @Composable
    private fun AppTheme(content: @Composable () -> Unit) {
        val dark = isSystemInDarkTheme()
        val ctx = LocalContext.current
        val cs = when {
            Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
            dark -> darkColorScheme()
            else -> lightColorScheme()
        }
        MaterialTheme(colorScheme = cs, content = content)
    }

    @Composable
    private fun Root() {
        Surface(modifier = Modifier.fillMaxSize()) {
            if (Vault.open) VaultApp(this@MainActivity)
            else CalculatorScreen(calc) { code -> onCode(code) }
        }
    }

    // ---------------- deverrouillage ----------------

    /**
     * Appele par la touche "=" quand la saisie BRUTE est composee d'au moins 8 chiffres.
     * Premier usage (pas de coffre) : ce code devient le code d'acces.
     * Ensuite : tentative silencieuse de deverrouillage ; en cas d'echec, rien ne se passe.
     */
    private fun onCode(code: String) {
        if (Vault.open || !unlocking.compareAndSet(false, true)) return
        lifecycleScope.launch(Dispatchers.Default) {
            val b = code.toByteArray(Charsets.UTF_8)
            try {
                val ok = try {
                    if (!Vault.exists()) {
                        val created = Vault.create(b)
                        if (created) Ui.newCode = code
                        created
                    } else Vault.unlock(b)
                } catch (t: Throwable) {
                    false
                }
                if (ok) withContext(Dispatchers.Main) {
                    calc.clear()
                    Nav.reset()
                    Session.touch()
                }
            } finally {
                b.fill(0)
                unlocking.set(false)
            }
        }
    }

    override fun lockNow() {
        Vault.lock()
        Nav.reset()
        Ui.clear()
        calc.clear()
    }

    // ---------------- Actions ----------------

    private fun ext() {
        Session.external = true
        Session.extAt = SystemClock.elapsedRealtime()
    }

    override fun pickImport() {
        ext()
        importLauncher.launch(arrayOf("*/*"))
    }

    override fun export(list: List<Entry>) {
        if (list.isEmpty()) return
        ext()
        if (list.size == 1) {
            pendingExport = list[0]
            exportOne.launch(list[0].name)
        } else {
            pendingList = list
            exportTree.launch(null)
        }
    }

    override fun backup(pass: String) {
        pendingPass = pass
        ext()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        backupLauncher.launch("sauvegarde-$stamp.bin")
    }

    override fun restore(pass: String) {
        pendingPass = pass
        ext()
        restoreLauncher.launch(arrayOf("*/*"))
    }

    // ---------------- taches longues ----------------

    private fun endJob() {
        Ui.jobText = null
        Ui.jobFrac = -1f
        if (jobs.decrementAndGet() == 0 && !foreground) lockNow()
    }

    private fun runJob(text: String, block: () -> String?) {
        jobs.incrementAndGet()
        Ui.cancel = false
        Ui.jobText = text
        Ui.jobFrac = -1f
        lifecycleScope.launch(Dispatchers.IO) {
            val msg = try { block() } catch (t: Throwable) { "L'opération a échoué." }
            withContext(Dispatchers.Main) {
                endJob()
                if (Vault.open && msg != null) Ui.message = msg
            }
        }
    }

    private fun sizeOf(u: Uri): Long = try {
        contentResolver.query(u, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L
        } ?: 0L
    } catch (t: Throwable) {
        0L
    }

    private fun doImport(uris: List<Uri>, parent: String) {
        jobs.incrementAndGet()
        Ui.cancel = false
        Ui.jobText = "Chiffrement en cours…"
        Ui.jobFrac = 0f
        lifecycleScope.launch(Dispatchers.IO) {
            val total = uris.sumOf { sizeOf(it) }
            var done = 0L
            val okUris = ArrayList<Uri>()
            var failed = 0
            for ((idx, u) in uris.withIndex()) {
                if (Ui.cancel) break
                Ui.jobText = "Chiffrement ${idx + 1}/${uris.size}…"
                val ok = Vault.importOne(u, parent, { n ->
                    done += n
                    if (total > 0) Ui.jobFrac = (done.toFloat() / total).coerceIn(0f, 1f)
                }, { Ui.cancel })
                if (ok) okUris.add(u) else if (!Ui.cancel) failed++
            }
            withContext(Dispatchers.Main) {
                endJob()
                if (Vault.open) {
                    if (failed > 0) {
                        Ui.message = "$failed fichier(s) n'ont pas pu être importés. Les originaux ont été conservés."
                    }
                    if (okUris.isNotEmpty() && Prefs.deleteOriginals) deleteOriginals(okUris)
                }
            }
        }
    }

    /** Document du fournisseur de medias -> URI MediaStore (pour la demande de suppression definitive). */
    private fun toMediaUri(u: Uri): Uri? {
        return try {
            when (u.authority) {
                MediaStore.AUTHORITY -> u
                "com.android.providers.media.documents" -> {
                    val parts = DocumentsContract.getDocumentId(u).split(":")
                    val id = parts[1].toLong()
                    val base = when (parts[0]) {
                        "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                        else -> return null
                    }
                    ContentUris.withAppendedId(base, id)
                }
                else -> null
            }
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * Suppression DEFINITIVE des originaux (jamais la corbeille) :
     * 1) suppression directe du document si le fournisseur l'autorise ;
     * 2) sinon une seule demande de confirmation systeme pour tout le lot (Android 11+).
     */
    private fun deleteOriginals(uris: List<Uri>) {
        lifecycleScope.launch {
            val pending = withContext(Dispatchers.IO) {
                val p = ArrayList<Uri>()
                for (u in uris) {
                    var done = false
                    if (DocumentsContract.isDocumentUri(this@MainActivity, u)) {
                        try { done = DocumentsContract.deleteDocument(contentResolver, u) } catch (t: Throwable) { }
                    }
                    if (!done) {
                        val mu = toMediaUri(u)
                        if (mu != null && Build.VERSION.SDK_INT >= 30) {
                            p.add(mu)
                        } else {
                            try { done = contentResolver.delete(mu ?: u, null, null) > 0 } catch (t: Throwable) { }
                            if (!done) p.add(Uri.EMPTY)
                        }
                    }
                }
                p
            }
            val real = pending.filter { it != Uri.EMPTY }
            val manual = pending.size - real.size
            if (real.isNotEmpty() && Build.VERSION.SDK_INT >= 30) {
                try {
                    val pi = MediaStore.createDeleteRequest(contentResolver, real)
                    ext()
                    deleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                } catch (t: Throwable) {
                    Ui.message = "Les originaux n'ont pas pu être supprimés automatiquement. Supprimez-les depuis votre galerie."
                }
            } else if (manual > 0 && Vault.open) {
                Ui.message = "$manual original(aux) n'ont pas pu être supprimés automatiquement. Supprimez-les depuis votre galerie."
            }
        }
    }
}
