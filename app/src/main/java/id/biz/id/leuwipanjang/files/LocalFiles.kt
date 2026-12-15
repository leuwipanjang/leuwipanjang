package id.biz.id.leuwipanjang.files

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/** Where fetched files go on the phone, and intents to open or share them. */
object LocalFiles {

    private const val FOLDER = "LeuwiPanjang"

    /** A file being written; [commit] makes it visible, [discard] removes it. */
    class Target(
        val uri: Uri,
        val name: String,
        val output: OutputStream,
        private val onCommit: () -> Unit,
        private val onDiscard: () -> Unit,
    ) {
        fun commit() {
            output.close()
            onCommit()
        }

        fun discard() {
            runCatching { output.close() }
            runCatching { onDiscard() }
        }
    }

    /** Where downloads are saved, as the user would look for it. */
    fun downloadsLabel(context: Context): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER"
        else legacyDownloads(context).absolutePath

    fun mimeOf(name: String): String {
        val lower = name.lowercase()
        if (lower.endsWith(".tar.gz") || lower.endsWith(".tgz")) return "application/gzip"
        if (lower.endsWith(".md") || lower.endsWith(".markdown")) return "text/markdown"
        val ext = lower.substringAfterLast('.', "")
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    /**
     * A new file in Download/LeuwiPanjang. Android 10+ uses MediaStore (no permission
     * needed; an existing name gets " (1)" added). Older versions use this app's own
     * Download folder, which needs no permission either.
     */
    fun createDownload(context: Context, name: String, mime: String = mimeOf(name)): Target {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val folder = "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/"
            // Pick a free name first: Android would turn "a.tar.gz" into "a.tar (1).gz".
            val free = freeName(name) { candidate ->
                resolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                    arrayOf(candidate, folder),
                    null,
                )?.use { it.count > 0 } ?: false
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, free)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Cannot create $name in Downloads")
            val actualName = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: free
            val output = try {
                resolver.openOutputStream(uri) ?: throw IOException("Cannot write $name")
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            return Target(
                uri, actualName, output,
                onCommit = {
                    resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                },
                onDiscard = { resolver.delete(uri, null, null) },
            )
        }
        val dir = legacyDownloads(context).apply { mkdirs() }
        val file = freeFile(dir, name)
        return Target(uriFor(context, file), file.name, FileOutputStream(file), onCommit = {}, onDiscard = { file.delete() })
    }

    /** Copies a local file (e.g. a preview) into Download/LeuwiPanjang. Blocks. */
    fun saveCopy(context: Context, source: File, name: String): Target {
        val target = createDownload(context, name)
        try {
            source.inputStream().use { it.copyTo(target.output) }
            target.commit()
        } catch (e: Exception) {
            target.discard()
            throw e
        }
        return target
    }

    private fun legacyDownloads(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, Environment.DIRECTORY_DOWNLOADS)

    /** [dir]/[name], or "name (1).ext" and so on if taken. */
    fun freeFile(dir: File, name: String): File = File(dir, freeName(name) { File(dir, it).exists() })

    /** [name], or "name (1).ext" and so on while [taken]; keeps ".tar.gz" and the like whole. */
    fun freeName(name: String, taken: (String) -> Boolean): String {
        val lower = name.lowercase()
        val ext = DOUBLE_EXTENSIONS.firstOrNull { lower.endsWith(it) && name.length > it.length }
            ?: name.lastIndexOf('.').takeIf { it > 0 }?.let { name.substring(it) }
            ?: ""
        val stem = name.substring(0, name.length - ext.length)
        var candidate = name
        var n = 1
        while (taken(candidate)) {
            candidate = "$stem ($n)$ext"
            n++
        }
        return candidate
    }

    private val DOUBLE_EXTENSIONS = listOf(".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst")

    /** A content URI other apps can be given access to (see res/xml/file_paths.xml). */
    fun uriFor(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    /** Fetched-for-viewing files; cleared regularly. */
    fun previewRoot(context: Context): File = File(context.cacheDir, "preview")

    /** "Open with…" for [uri]. */
    fun viewIntent(uri: Uri, mime: String, title: CharSequence): Intent {
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(view, title)
    }

    /** The Share sheet for [uris]. */
    fun shareIntent(uris: List<Uri>, mime: String, title: CharSequence): Intent {
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        send.type = mime
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uris.first()).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        return Intent.createChooser(send, title)
    }
}
