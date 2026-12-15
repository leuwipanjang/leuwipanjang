package id.biz.id.leuwipanjang.ssh

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.SftpProgressMonitor
import id.biz.id.leuwipanjang.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream

/**
 * Uploads files picked on the phone into a folder on the server, over SFTP on the session's
 * own connection. Runs outside any screen (the foreground service keeps the process alive
 * while a session is open) and shows progress in a notification that can cancel it.
 */
object FileUploader {

    /** A file on the phone to upload. [size] is -1 when the provider does not say. */
    class Item(val uri: Uri, val name: String, val size: Long)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableSetOf<Job>()

    /** Reads display names and sizes. Blocks briefly: call off the main thread. */
    fun describe(context: Context, uris: List<Uri>): List<Item> = uris.mapIndexed { index, uri ->
        var name: String? = null
        var size = -1L
        try {
            context.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val s = c.getColumnIndex(OpenableColumns.SIZE)
                    if (n >= 0 && !c.isNull(n)) name = c.getString(n)
                    if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
                }
            }
        } catch (e: Exception) {
            // Some providers refuse queries; the file can still be read.
        }
        Item(uri, safeName(name ?: uri.lastPathSegment, index), size)
    }

    /** A plain file name: no folders, nothing the server would refuse. */
    internal fun safeName(raw: String?, index: Int): String {
        val name = raw.orEmpty().substringAfterLast('/').replace('\u0000', '_').trim()
        return if (name.isEmpty() || name == "." || name == "..") "upload-${index + 1}" else name
    }

    /**
     * Starts uploading [items] into [dir] on [session]. [dir] may start with `~` or be
     * relative to the home folder. The files are opened right away, while the caller still
     * holds the permission to read them, and [onOpened] runs (main thread) once they are.
     */
    fun start(
        context: Context,
        session: SshManager,
        dir: String,
        items: List<Item>,
        onOpened: () -> Unit = {},
    ) {
        if (items.isEmpty()) return
        val app = context.applicationContext
        val notificationId = Transfers.newNotificationId()
        val job = scope.launch {
            val streams = items.map { item ->
                item to runCatching { app.contentResolver.openInputStream(item.uri) ?: throw IOException("Cannot open") }
            }
            withContext(Dispatchers.Main) { onOpened() }
            val failures = mutableListOf<String>()
            var done = 0
            var target = dir
            var sftp: ChannelSftp? = null
            try {
                val totalBytes = items.sumOf { it.size.coerceAtLeast(0) }
                var sentBefore = 0L
                notifyProgress(app, notificationId, items.first().name, 0, items.size, 0, totalBytes)
                sftp = session.openSftp()
                target = resolveDir(sftp, dir)
                for ((index, pair) in streams.withIndex()) {
                    val (item, opened) = pair
                    if (!isActive) break
                    val input = opened.getOrNull()
                    if (input == null) {
                        failures += "${item.name}: ${opened.exceptionOrNull()?.message}"
                        continue
                    }
                    val remote = freeName(sftp, target, item.name)
                    var sent = 0L
                    var lastShown = 0L
                    val monitor = object : SftpProgressMonitor {
                        override fun init(op: Int, src: String?, dest: String?, max: Long) {}
                        override fun count(count: Long): Boolean {
                            sent += count
                            val now = System.currentTimeMillis()
                            if (now - lastShown >= Transfers.PROGRESS_EVERY_MS) {
                                lastShown = now
                                notifyProgress(app, notificationId, item.name, index, items.size, sentBefore + sent, totalBytes)
                            }
                            return isActive // false aborts the transfer
                        }
                        override fun end() {}
                    }
                    try {
                        input.use { sftp._put(it, remote, monitor, ChannelSftp.OVERWRITE) }
                        if (!isActive) throw IOException("Cancelled")
                        done++
                    } catch (e: Exception) {
                        runCatching { sftp.rm(Transfers.quote(remote)) } // don't leave half a file
                        if (!isActive) break
                        failures += "${item.name}: ${Transfers.describe(e)}"
                    }
                    sentBefore += item.size.coerceAtLeast(sent)
                }
            } catch (e: Exception) {
                failures += Transfers.describe(e)
            } finally {
                sftp?.disconnect()
                streams.forEach { (_, opened) -> opened.getOrNull()?.let { runCatching { it.close() } } }
            }
            val cancelled = !isActive
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                finish(app, notificationId, target, items.size, done, failures, cancelled)
            }
        }
        synchronized(jobs) { jobs += job }
        job.invokeOnCompletion { synchronized(jobs) { jobs -= job } }
    }

    fun cancelAll() {
        synchronized(jobs) { jobs.toList() }.forEach { it.cancel() }
    }

    /** Absolute form of [dir] (`~` = home, relative = under home); fails if it is not a folder. */
    private fun resolveDir(sftp: ChannelSftp, dir: String): String =
        RemoteFiles.absolute(sftp, dir).also { RemoteFiles.requireDir(sftp, it) }

    /** [dir]/[name], or "name (1).ext" and so on if that file already exists. */
    private fun freeName(sftp: ChannelSftp, dir: String, name: String): String {
        val base = if (dir.endsWith("/")) dir else "$dir/"
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val stem = name.substring(0, dot)
        val ext = name.substring(dot)
        var candidate = base + name
        var n = 1
        while (exists(sftp, candidate)) {
            candidate = "$base$stem ($n)$ext"
            n++
        }
        return candidate
    }

    private fun exists(sftp: ChannelSftp, path: String): Boolean = try {
        sftp.lstat(Transfers.quote(path))
        true
    } catch (e: SftpException) {
        if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) false else throw e
    }

    private fun notifyProgress(
        context: Context, id: Int, name: String, index: Int, count: Int, sent: Long, total: Long,
    ) {
        val title = if (count == 1) context.getString(R.string.upload_progress_title_one, name)
        else context.getString(R.string.upload_progress_title_many, index + 1, count, name)
        Transfers.notify(context, id, Transfers.progress(context, android.R.drawable.stat_sys_upload, title, sent, total))
    }

    private fun finish(
        context: Context, id: Int, dir: String, count: Int, done: Int,
        failures: List<String>, cancelled: Boolean,
    ) {
        val title = when {
            cancelled -> context.getString(R.string.upload_cancelled)
            // The folder's own name: a toast has room for two lines only.
            failures.isEmpty() -> context.resources.getQuantityString(
                R.plurals.upload_done, done, done, Transfers.nameOf(dir)
            )
            else -> context.getString(R.string.upload_failed_count, count - done, count)
        }
        val text = failures.joinToString("\n")
        Toast.makeText(context, if (text.isEmpty()) title else "$title\n${failures.first()}", Toast.LENGTH_LONG).show()
        if (cancelled) {
            Transfers.cancel(context, id)
            return
        }
        val builder = Transfers.builder(context)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle(title)
            .setAutoCancel(true)
        if (text.isNotEmpty()) {
            builder.setContentText(failures.first())
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        } else {
            builder.setContentText(dir)
        }
        Transfers.notify(context, id, builder.build())
    }
}
