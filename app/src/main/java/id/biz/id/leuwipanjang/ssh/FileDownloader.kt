package id.biz.id.leuwipanjang.ssh

import android.app.DownloadManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpProgressMonitor
import id.biz.id.leuwipanjang.R
import id.biz.id.leuwipanjang.files.LocalFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Downloads files (and folders, as .tar.gz) from the server into Download/LeuwiPanjang,
 * over the session's own connection. Runs outside any screen, with a progress
 * notification that can cancel it, and ends with one that opens or shares the result.
 */
object FileDownloader {

    /** A file or folder on the server. [size] is -1 for folders. */
    class Item(val path: String, val name: String, val isDir: Boolean, val size: Long)

    private class Saved(val uri: Uri, val name: String, val mime: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableSetOf<Job>()

    fun start(context: Context, session: SshManager, items: List<Item>) {
        if (items.isEmpty()) return
        val app = context.applicationContext
        val id = Transfers.newNotificationId()
        val job = scope.launch {
            val saved = mutableListOf<Saved>()
            val failures = mutableListOf<String>()
            // A folder's packed size is unknown in advance: then show bytes, not percent.
            val total = if (items.any { it.isDir }) -1L else items.sumOf { it.size.coerceAtLeast(0) }
            var before = 0L
            var sftp: ChannelSftp? = null
            try {
                for ((index, item) in items.withIndex()) {
                    if (!isActive) break
                    var got = 0L
                    var lastShown = 0L
                    val progress = { n: Long ->
                        got += n
                        val now = System.currentTimeMillis()
                        if (now - lastShown >= Transfers.PROGRESS_EVERY_MS) {
                            lastShown = now
                            notifyProgress(app, id, item, index, items.size, before + got, total)
                        }
                    }
                    progress(0)
                    val name = if (item.isDir) "${item.name}.tar.gz" else item.name
                    val target = try {
                        LocalFiles.createDownload(app, name)
                    } catch (e: Exception) {
                        failures += "${item.name}: ${Transfers.describe(e)}"
                        continue
                    }
                    try {
                        if (item.isDir) {
                            packFolder(session, item.path, target.output) { n ->
                                if (!isActive) throw IOException("Cancelled")
                                progress(n)
                            }
                        } else {
                            val channel = sftp ?: session.openSftp().also { sftp = it }
                            channel.get(Transfers.quote(item.path), target.output, object : SftpProgressMonitor {
                                override fun init(op: Int, src: String?, dest: String?, max: Long) {}
                                override fun count(count: Long): Boolean {
                                    progress(count)
                                    return isActive // false stops the transfer
                                }
                                override fun end() {}
                            })
                        }
                        if (!isActive) throw IOException("Cancelled")
                        target.commit()
                        saved += Saved(target.uri, target.name, LocalFiles.mimeOf(target.name))
                    } catch (e: Exception) {
                        target.discard()
                        if (!isActive) break
                        failures += "${item.name}: ${Transfers.describe(e)}"
                    }
                    before += got
                }
            } catch (e: Exception) {
                failures += Transfers.describe(e)
            } finally {
                sftp?.disconnect()
            }
            val cancelled = !isActive
            withContext(NonCancellable + Dispatchers.Main) {
                finish(app, id, items.size, saved, failures, cancelled)
            }
        }
        synchronized(jobs) { jobs += job }
        job.invokeOnCompletion { synchronized(jobs) { jobs -= job } }
    }

    fun cancelAll() {
        synchronized(jobs) { jobs.toList() }.forEach { it.cancel() }
    }

    /** Streams `tar czf` of [path] from the server into [out]; [onBytes] sees each chunk. */
    private fun packFolder(session: SshManager, path: String, out: java.io.OutputStream, onBytes: (Long) -> Unit) {
        val command = "tar czf - -C ${Transfers.shellQuote(Transfers.parentOf(path))} -- " +
            Transfers.shellQuote(Transfers.nameOf(path))
        val result = session.execStreaming(command) { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                onBytes(n.toLong())
            }
        }
        if (result.exitStatus != 0) {
            throw IOException(result.error.lineSequence().firstOrNull { it.isNotBlank() } ?: "tar failed (${result.exitStatus})")
        }
    }

    private fun notifyProgress(context: Context, id: Int, item: Item, index: Int, count: Int, done: Long, total: Long) {
        val title = if (count == 1) context.getString(R.string.download_progress_title_one, item.name)
        else context.getString(R.string.download_progress_title_many, index + 1, count, item.name)
        Transfers.notify(context, id, Transfers.progress(context, android.R.drawable.stat_sys_download, title, done, total))
    }

    private fun finish(
        context: Context, id: Int, count: Int, saved: List<Saved>, failures: List<String>, cancelled: Boolean,
    ) {
        val where = LocalFiles.downloadsLabel(context)
        val title = when {
            cancelled -> context.getString(R.string.download_cancelled)
            failures.isEmpty() -> context.resources.getQuantityString(R.plurals.download_done, saved.size, saved.size)
            else -> context.getString(R.string.download_failed_count, count - saved.size, count)
        }
        Toast.makeText(
            context, if (failures.isEmpty()) "$title\n$where" else "$title\n${failures.first()}", Toast.LENGTH_LONG
        ).show()
        if (cancelled && saved.isEmpty()) {
            Transfers.cancel(context, id)
            return
        }
        val builder = Transfers.builder(context)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setAutoCancel(true)
        if (failures.isNotEmpty()) {
            builder.setContentText(failures.first())
                .setStyle(NotificationCompat.BigTextStyle().bigText(failures.joinToString("\n")))
        } else {
            builder.setContentText(saved.joinToString { it.name })
        }
        if (saved.isNotEmpty()) {
            // Tap: open the file (one) or the Downloads app (several). Action: share them.
            val open = if (saved.size == 1) {
                LocalFiles.viewIntent(saved[0].uri, saved[0].mime, context.getString(R.string.file_open_with))
            } else {
                Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
            }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val mime = saved.map { it.mime }.distinct().singleOrNull() ?: "*/*"
            val share = LocalFiles.shareIntent(saved.map { it.uri }, mime, context.getString(R.string.file_share))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            builder.setContentIntent(PendingIntent.getActivity(context, id * 2, open, flags))
                .addAction(0, context.getString(R.string.file_share), PendingIntent.getActivity(context, id * 2 + 1, share, flags))
        }
        Transfers.notify(context, id, builder.build())
    }
}
