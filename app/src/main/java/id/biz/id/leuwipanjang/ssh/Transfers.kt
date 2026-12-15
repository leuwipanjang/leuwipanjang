package id.biz.id.leuwipanjang.ssh

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpException
import id.biz.id.leuwipanjang.R
import java.util.concurrent.atomic.AtomicInteger

/** What uploads and downloads share: SFTP path quoting, error text and notifications. */
object Transfers {

    private const val CHANNEL_ID = "file_transfers"
    private val nextNotificationId = AtomicInteger(1000)

    /** How often a transfer may update its progress notification. */
    const val PROGRESS_EVERY_MS = 500L

    fun newNotificationId(): Int = nextNotificationId.getAndIncrement()

    /** JSch treats * ? and \ in paths as glob syntax; escape them to mean themselves. */
    fun quote(path: String): String =
        path.replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?")

    /** Shell single-quoting, for paths put into a command line. */
    fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    fun describe(e: Throwable): String = when {
        e is SftpException && e.id == ChannelSftp.SSH_FX_PERMISSION_DENIED -> "Permission denied"
        e is SftpException && e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE -> "No such file or folder"
        else -> e.message ?: e.toString()
    }

    fun parentOf(path: String): String = path.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" }

    fun nameOf(path: String): String = path.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }

    // ------------------------------------------------------------------ notifications

    private fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.transfer_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply { setShowBadge(false) }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun canNotify(context: Context): Boolean =
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun builder(context: Context): NotificationCompat.Builder {
        createChannel(context)
        return NotificationCompat.Builder(context, CHANNEL_ID).setSilent(true)
    }

    /** An ongoing notification with a progress bar (or a spinner if [total] is unknown) and Cancel. */
    fun progress(context: Context, icon: Int, title: String, done: Long, total: Long): Notification {
        val cancel = PendingIntent.getService(
            context, 2, SshSessionService.cancelTransfersIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = builder(context)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, context.getString(R.string.cancel), cancel)
        if (total > 0) {
            val percent = (done * 100 / total).toInt().coerceIn(0, 100)
            b.setProgress(100, percent, false).setContentText(
                "${Formatter.formatShortFileSize(context, done)} / ${Formatter.formatShortFileSize(context, total)}"
            )
        } else {
            b.setProgress(0, 0, true)
            if (done > 0) b.setContentText(Formatter.formatShortFileSize(context, done))
        }
        return b.build()
    }

    @SuppressLint("MissingPermission") // checked in canNotify
    fun notify(context: Context, id: Int, notification: Notification) {
        if (canNotify(context)) NotificationManagerCompat.from(context).notify(id, notification)
    }

    fun cancel(context: Context, id: Int) {
        NotificationManagerCompat.from(context).cancel(id)
    }
}
