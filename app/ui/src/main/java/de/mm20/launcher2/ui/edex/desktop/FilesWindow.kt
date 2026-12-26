// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX desktop: a file manager window. Shared storage via java.io.File when the launcher has all-files access
// (GitHub build), otherwise a Storage Access Framework folder the user picks.
package de.mm20.launcher2.ui.edex.desktop

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

data class DeskFile(
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val modified: Long,
    val file: File? = null,
    val docUri: Uri? = null,
    val mime: String? = null,
)

/** Pure listing order: folders first, then case-insensitive name; dotfiles hidden unless asked. */
fun sortDeskFiles(files: List<DeskFile>, showHidden: Boolean): List<DeskFile> =
    files.filter { showHidden || !it.name.startsWith(".") }
        .sortedWith(compareBy<DeskFile>({ !it.isDir }, { it.name.lowercase() }))

private fun hasAllFiles(): Boolean =
    if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else true

private suspend fun listDir(dir: File): List<DeskFile> = withContext(Dispatchers.IO) {
    (dir.listFiles() ?: emptyArray()).map { DeskFile(it.name, it.isDirectory, it.length(), it.lastModified(), file = it) }
}

private suspend fun listTree(context: Context, tree: Uri, docId: String): List<DeskFile> = withContext(Dispatchers.IO) {
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
    val out = ArrayList<DeskFile>()
    runCatching {
        context.contentResolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            ), null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val mime = c.getString(2)
                out.add(
                    DeskFile(
                        c.getString(1) ?: id, mime == DocumentsContract.Document.MIME_TYPE_DIR,
                        c.getLong(3), c.getLong(4),
                        docUri = DocumentsContract.buildDocumentUriUsingTree(tree, id), mime = mime,
                    )
                )
            }
        }
    }
    out
}

@Composable
fun FilesWindow(displayId: Int) {
    val context = LocalContext.current
    val allFiles = remember { hasAllFiles() }
    // File mode
    var dir by remember { mutableStateOf(Environment.getExternalStorageDirectory()) }
    // SAF mode: tree root + stack of (docId, name)
    var tree by remember { mutableStateOf<Uri?>(null) }
    var docStack by remember { mutableStateOf(listOf<Pair<String, String>>()) }
    var entries by remember { mutableStateOf<List<DeskFile>>(emptyList()) }
    var showHidden by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            tree = uri
            docStack = listOf(DocumentsContract.getTreeDocumentId(uri) to "root")
        }
    }

    LaunchedEffect(dir, tree, docStack, showHidden) {
        val raw = when {
            allFiles -> listDir(dir)
            tree != null && docStack.isNotEmpty() -> listTree(context, tree!!, docStack.last().first)
            else -> emptyList()
        }
        entries = sortDeskFiles(raw, showHidden)
    }

    fun open(f: DeskFile) {
        if (f.isDir) {
            if (f.file != null) dir = f.file else if (f.docUri != null) {
                docStack = docStack + (DocumentsContract.getDocumentId(f.docUri) to f.name)
            }
            return
        }
        val uri = f.docUri ?: f.file?.let {
            runCatching { FileProvider.getUriForFile(context, context.packageName + ".fileprovider", it) }.getOrNull()
        } ?: return
        val mime = f.mime ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.name.substringAfterLast('.', "").lowercase())
        ?: "*/*"
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val dm = context.resources.displayMetrics
        val ok = DesktopLaunch.startIntent(context, i, displayId, DesktopLaunch.nextBounds(dm.widthPixels, dm.heightPixels))
        status = if (ok) "opened ${f.name}" else "no app opens ${f.name}"
    }

    Column(Modifier.fillMaxSize().padding(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val canUp = if (allFiles) dir.parentFile?.canRead() == true else docStack.size > 1
            SmallButton("↑ UP", enabled = canUp) {
                if (allFiles) dir.parentFile?.let { dir = it } else docStack = docStack.dropLast(1)
            }
            SmallButton(if (showHidden) "HIDE .*" else "SHOW .*") { showHidden = !showHidden }
            if (!allFiles) SmallButton("PICK FOLDER") { pick.launch(null) }
            Spacer(Modifier.width(6.dp))
            BasicText(
                if (allFiles) dir.absolutePath else docStack.joinToString("/") { it.second },
                Modifier.weight(1f), style = DeskStyle.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(4.dp))
        if (!allFiles && tree == null) {
            BasicText(
                "Pick a folder to browse, or give eDEX Launcher all-files access to browse all of shared storage.",
                style = DeskStyle.body.copy(color = DeskStyle.dim),
            )
            if (Build.VERSION.SDK_INT >= 30) SmallButton("ALL-FILES ACCESS…") {
                DesktopLaunch.startIntent(
                    context,
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + context.packageName)),
                    displayId, null,
                )
            }
        }
        val df = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(entries, key = { it.name }) { f ->
                Row(Modifier.fillMaxWidth().clickable { open(f) }.padding(vertical = 3.dp, horizontal = 2.dp)) {
                    BasicText(if (f.isDir) "▸ " else "  ", style = DeskStyle.body.copy(color = DeskStyle.accent))
                    BasicText(f.name, Modifier.weight(1f), style = DeskStyle.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BasicText(if (f.isDir) "" else humanSize(f.size), Modifier.width(80.dp), style = DeskStyle.label)
                    BasicText(if (f.modified > 0) df.format(Date(f.modified)) else "", Modifier.width(140.dp), style = DeskStyle.label)
                }
            }
        }
        status?.let { BasicText(it, style = DeskStyle.label) }
    }
}

fun humanSize(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "%.1f K".format(b / 1024.0)
    b < 1024L * 1024 * 1024 -> "%.1f M".format(b / 1024.0 / 1024)
    else -> "%.1f G".format(b / 1024.0 / 1024 / 1024)
}

@Composable
fun SmallButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.padding(end = 4.dp).border(1.dp, if (enabled) DeskStyle.line else DeskStyle.line.copy(alpha = 0.3f))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 8.dp, vertical = 3.dp)
    ) { BasicText(label, style = DeskStyle.label.copy(color = if (enabled) DeskStyle.text else DeskStyle.dim.copy(alpha = 0.4f))) }
}
