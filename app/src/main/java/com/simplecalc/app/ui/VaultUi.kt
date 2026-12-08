@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.simplecalc.app.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.simplecalc.app.store.Entry
import com.simplecalc.app.store.Kind
import com.simplecalc.app.store.Prefs
import com.simplecalc.app.store.Vault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

object Nav {
    var folder by mutableStateOf("")
    var viewing by mutableStateOf<String?>(null)
    var settings by mutableStateOf(false)
    fun reset() { folder = ""; viewing = null; settings = false }
}

object Ui {
    var jobText by mutableStateOf<String?>(null)
    var jobFrac by mutableStateOf(-1f)
    @Volatile var cancel = false
    var newCode by mutableStateOf<String?>(null)
    var message by mutableStateOf<String?>(null)
    fun clear() { jobText = null; jobFrac = -1f; newCode = null; message = null; cancel = false }
}

interface Actions {
    fun pickImport()
    fun export(list: List<Entry>)
    fun backup(pass: String)
    fun restore(pass: String)
    fun lockNow()
}

fun fmtSize(b: Long): String = when {
    b < 1024 -> "$b o"
    b < 1048576 -> "${b / 1024} Ko"
    b < 1073741824 -> String.format("%.1f Mo", b / 1048576.0)
    else -> String.format("%.2f Go", b / 1073741824.0)
}

private fun iconFor(k: Kind): ImageVector = when (k) {
    Kind.FOLDER -> Icons.Filled.Folder
    Kind.IMAGE -> Icons.Filled.Image
    Kind.VIDEO -> Icons.Filled.Videocam
    Kind.AUDIO -> Icons.Filled.MusicNote
    Kind.PDF -> Icons.Filled.PictureAsPdf
    Kind.TEXT -> Icons.Filled.Description
    Kind.OTHER -> Icons.Filled.InsertDriveFile
}

@Composable
fun VaultApp(act: Actions) {
    BackHandler { act.lockNow() }
    val viewing = Nav.viewing
    when {
        Nav.settings -> SettingsScreen(act)
        viewing != null -> ViewerScreen(viewing, act)
        else -> LibraryScreen(act)
    }

    Ui.jobText?.let { text ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(text) },
            text = {
                if (Ui.jobFrac in 0f..1f) LinearProgressIndicator(progress = { Ui.jobFrac }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            },
            confirmButton = { TextButton(onClick = { Ui.cancel = true }) { Text("Annuler") } }
        )
    }
    Ui.message?.let { m ->
        AlertDialog(
            onDismissRequest = { Ui.message = null },
            text = { Text(m) },
            confirmButton = { TextButton(onClick = { Ui.message = null }) { Text("OK") } }
        )
    }
    Ui.newCode?.let { c ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Code défini") },
            text = {
                Column {
                    Text("Voici votre code d'accès :")
                    Text(c, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(vertical = 12.dp))
                    Text(
                        "Notez-le dans un endroit sûr. Il ne peut PAS être récupéré : sans lui, les fichiers sont perdus. " +
                            "Pour y revenir : tapez ce code dans la calculatrice puis \"=\"."
                    )
                }
            },
            confirmButton = { TextButton(onClick = { Ui.newCode = null }) { Text("J'ai noté mon code") } }
        )
    }
}

private sealed class Dlg {
    object NewFolder : Dlg()
    class Rename(val e: Entry) : Dlg()
    object Delete : Dlg()
    object Move : Dlg()
}

@Composable
fun LibraryScreen(act: Actions) {
    val all = Vault.items
    val folder = Nav.folder
    val cur = all.firstOrNull { it.id == folder }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var sort by remember { mutableStateOf(0) }
    var filter by remember { mutableStateOf(0) }
    var dlg by remember { mutableStateOf<Dlg?>(null) }
    var menu by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    val selecting = selected.isNotEmpty()

    LaunchedEffect(folder) { selected = emptySet() }
    if (cur == null && folder != "") LaunchedEffect(Unit) { Nav.folder = "" }

    val shown = remember(all, folder, query, sort, filter) {
        val base = all.filter { if (query.isNotBlank()) it.name.contains(query, true) else it.parent == folder }
        val filtered = base.filter {
            filter == 0 || (!it.folder && when (filter) {
                1 -> it.kind == Kind.IMAGE
                2 -> it.kind == Kind.VIDEO
                3 -> it.kind == Kind.AUDIO
                else -> it.kind == Kind.TEXT || it.kind == Kind.PDF || it.kind == Kind.OTHER
            })
        }
        val cmp: Comparator<Entry> = when (sort) {
            1 -> compareBy<Entry> { it.name.lowercase() }
            2 -> compareByDescending<Entry> { it.size }
            3 -> compareBy<Entry>({ it.kind.ordinal }, { it.name.lowercase() })
            else -> compareByDescending<Entry> { it.added }
        }
        filtered.sortedWith(compareByDescending<Entry> { it.folder }.then(cmp))
    }

    BackHandler(enabled = folder != "") { Nav.folder = cur?.parent ?: "" }
    BackHandler(enabled = searching) { searching = false; query = "" }
    BackHandler(enabled = selecting) { selected = emptySet() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (searching) {
                        TextField(
                            value = query, onValueChange = { query = it }, singleLine = true,
                            placeholder = { Text("Rechercher") }, modifier = Modifier.fillMaxWidth()
                        )
                    } else Text(if (selecting) "${selected.size} sélectionné(s)" else (cur?.name ?: "Fichiers"))
                },
                navigationIcon = {
                    when {
                        selecting -> IconButton(onClick = { selected = emptySet() }) { Icon(Icons.Filled.Close, "Annuler") }
                        searching -> IconButton(onClick = { searching = false; query = "" }) { Icon(Icons.Filled.Close, "Fermer") }
                        folder != "" -> IconButton(onClick = { Nav.folder = cur?.parent ?: "" }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour")
                        }
                    }
                },
                actions = {
                    if (selecting) {
                        IconButton(onClick = { dlg = Dlg.Delete }) { Icon(Icons.Filled.Delete, "Supprimer") }
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Plus") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text("Tout sélectionner") }, onClick = { menu = false; selected = shown.map { it.id }.toSet() })
                                DropdownMenuItem(text = { Text("Déplacer") }, onClick = { menu = false; dlg = Dlg.Move })
                                DropdownMenuItem(text = { Text("Exporter") }, onClick = {
                                    menu = false
                                    act.export(Vault.items.filter { it.id in selected && !it.folder })
                                })
                                if (selected.size == 1) {
                                    DropdownMenuItem(text = { Text("Renommer") }, onClick = {
                                        menu = false
                                        Vault.items.firstOrNull { it.id == selected.first() }?.let { dlg = Dlg.Rename(it) }
                                    })
                                }
                            }
                        }
                    } else {
                        IconButton(onClick = { searching = true }) { Icon(Icons.Filled.Search, "Rechercher") }
                        IconButton(onClick = { Nav.settings = true }) { Icon(Icons.Filled.Settings, "Réglages") }
                        IconButton(onClick = { act.lockNow() }) { Icon(Icons.Filled.Lock, "Quitter") }
                    }
                }
            )
        },
        floatingActionButton = {
            if (!selecting) {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SmallFloatingActionButton(onClick = { dlg = Dlg.NewFolder }) { Icon(Icons.Filled.CreateNewFolder, "Nouveau dossier") }
                    FloatingActionButton(onClick = { act.pickImport() }) { Icon(Icons.Filled.Add, "Importer") }
                }
            }
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                listOf("Tous", "Images", "Vidéos", "Audio", "Documents").forEachIndexed { i, l ->
                    FilterChip(selected = filter == i, onClick = { filter = i }, label = { Text(l) })
                }
                Box {
                    TextButton(onClick = { sortMenu = true }) {
                        Text("Tri : " + listOf("date", "nom", "taille", "type")[sort])
                    }
                    DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                        listOf("Date", "Nom", "Taille", "Type").forEachIndexed { i, l ->
                            DropdownMenuItem(text = { Text(l) }, onClick = { sort = i; sortMenu = false })
                        }
                    }
                }
            }
            if (shown.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Aucun fichier. Appuyez sur + pour en ajouter.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(shown, key = { it.id }) { e ->
                        ItemRow(
                            e, e.id in selected,
                            onClick = {
                                if (selecting) selected = if (e.id in selected) selected - e.id else selected + e.id
                                else if (e.folder) { searching = false; query = ""; Nav.folder = e.id }
                                else Nav.viewing = e.id
                            },
                            onLong = { selected = selected + e.id }
                        )
                    }
                }
            }
        }
    }

    when (val d = dlg) {
        null -> {}
        Dlg.NewFolder -> NameDialog("Nouveau dossier", "", { dlg = null }) { n ->
            dlg = null
            if (n.isNotBlank()) Vault.createFolder(n.trim(), folder)
        }
        is Dlg.Rename -> NameDialog("Renommer", d.e.name, { dlg = null }) { n ->
            dlg = null
            if (n.isNotBlank()) { Vault.rename(d.e.id, n.trim()); selected = emptySet() }
        }
        Dlg.Delete -> AlertDialog(
            onDismissRequest = { dlg = null },
            title = { Text("Supprimer ${selected.size} élément(s) ?") },
            text = { Text("Cette action est définitive. Les dossiers sont supprimés avec leur contenu.") },
            confirmButton = {
                TextButton(onClick = {
                    val ids = selected
                    dlg = null; selected = emptySet()
                    Vault.delete(ids)
                }) { Text("Supprimer") }
            },
            dismissButton = { TextButton(onClick = { dlg = null }) { Text("Annuler") } }
        )
        Dlg.Move -> {
            val banned = Vault.withDescendants(selected)
            val dests = listOf<Pair<String, String>>("" to "Racine") +
                Vault.items.filter { it.folder && it.id !in banned }.map { it.id to it.name }
            AlertDialog(
                onDismissRequest = { dlg = null },
                title = { Text("Déplacer vers…") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        dests.forEach { (id, name) ->
                            TextButton(onClick = {
                                val ids = selected
                                dlg = null; selected = emptySet()
                                Vault.move(ids, id)
                            }, modifier = Modifier.fillMaxWidth()) { Text(name) }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { dlg = null }) { Text("Annuler") } }
            )
        }
    }
}

@Composable
private fun ItemRow(e: Entry, selected: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) cs.secondaryContainer else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLong)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Thumb(e)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = if (e.folder) "Dossier" else fmtSize(e.size) + " · " + DateFormat.getDateInstance(DateFormat.SHORT).format(Date(e.added))
            Text(sub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        if (selected) Icon(Icons.Filled.Check, null)
    }
}

@Composable
private fun Thumb(e: Entry) {
    val bmp by produceState<Bitmap?>(null, e.id) {
        value = if (e.thumb != null) withContext(Dispatchers.IO) { Vault.thumb(e) } else null
    }
    Box(
        Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(iconFor(e.kind), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = v, onValueChange = { v = it }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onOk(v) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } }
    )
}

@Composable
fun FieldsDialog(title: String, labels: List<String>, numeric: Boolean, onDismiss: () -> Unit, onOk: (List<String>) -> Unit) {
    val vals = remember { mutableStateListOf<String>().apply { repeat(labels.size) { add("") } } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                labels.forEachIndexed { i, l ->
                    OutlinedTextField(
                        value = vals[i],
                        onValueChange = { t -> vals[i] = if (numeric) t.filter { it in '0'..'9' } else t },
                        label = { Text(l) }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.NumberPassword else KeyboardType.Password)
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { onOk(vals.toList()) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } }
    )
}

private sealed class SDlg {
    object Code : SDlg()
    object Backup : SDlg()
    object Restore : SDlg()
}

@Composable
fun SettingsScreen(act: Actions) {
    BackHandler { Nav.settings = false }
    var dlg by remember { mutableStateOf<SDlg?>(null) }
    var lockSec by remember { mutableStateOf(Prefs.autoLockSec) }
    var delOrig by remember { mutableStateOf(Prefs.deleteOriginals) }
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Réglages") },
                navigationIcon = { IconButton(onClick = { Nav.settings = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") } }
            )
        }
    ) { pad ->
        Column(
            Modifier.padding(pad).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Verrouillage automatique", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(30 to "30 s", 60 to "1 min", 120 to "2 min", 300 to "5 min").forEach { (s, l) ->
                    FilterChip(selected = lockSec == s, onClick = { lockSec = s; Prefs.autoLockSec = s }, label = { Text(l) })
                }
            }
            Text(
                "Le verrouillage a aussi lieu dès que l'application passe en arrière-plan ou que l'écran s'éteint.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Supprimer les originaux après import", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Suppression définitive (pas de corbeille), uniquement après vérification de la copie chiffrée. Une confirmation système est demandée.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = delOrig, onCheckedChange = { delOrig = it; Prefs.deleteOriginals = it })
            }
            HorizontalDivider()
            Button(onClick = { dlg = SDlg.Code }, modifier = Modifier.fillMaxWidth()) { Text("Changer le code") }
            Button(onClick = { dlg = SDlg.Backup }, modifier = Modifier.fillMaxWidth()) { Text("Créer une sauvegarde") }
            OutlinedButton(onClick = { dlg = SDlg.Restore }, modifier = Modifier.fillMaxWidth()) { Text("Restaurer une sauvegarde") }
            Text(
                "Les fichiers sont liés à CE téléphone. Si le téléphone est perdu, réinitialisé ou si l'application est désinstallée, " +
                    "ils sont définitivement perdus. Faites une sauvegarde (protégée par une phrase de passe) et gardez-la ailleurs.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    when (dlg) {
        null -> {}
        SDlg.Code -> FieldsDialog("Changer le code", listOf("Code actuel", "Nouveau code (8 chiffres min.)", "Confirmer le nouveau code"), true, { dlg = null }) { v ->
            dlg = null
            when {
                v[1].length < 8 -> Ui.message = "Le nouveau code doit comporter au moins 8 chiffres."
                v[1] != v[2] -> Ui.message = "La confirmation ne correspond pas."
                else -> {
                    Ui.jobText = "Changement du code…"; Ui.jobFrac = -1f
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            val o = v[0].toByteArray(); val n = v[1].toByteArray()
                            val r = Vault.changeCode(o, n)
                            o.fill(0); n.fill(0)
                            r
                        }
                        Ui.jobText = null
                        Ui.message = if (ok) "Code modifié. Notez-le bien : il ne peut pas être récupéré." else "Code actuel incorrect."
                    }
                }
            }
        }
        SDlg.Backup -> FieldsDialog("Phrase de passe de la sauvegarde", listOf("Phrase de passe (8 caractères min.)", "Confirmer"), false, { dlg = null }) { v ->
            dlg = null
            if (v[0].length < 8) Ui.message = "La phrase de passe doit comporter au moins 8 caractères."
            else if (v[0] != v[1]) Ui.message = "La confirmation ne correspond pas."
            else act.backup(v[0])
        }
        SDlg.Restore -> FieldsDialog("Phrase de passe de la sauvegarde", listOf("Phrase de passe"), false, { dlg = null }) { v ->
            dlg = null
            if (v[0].isNotEmpty()) act.restore(v[0])
        }
    }
}
