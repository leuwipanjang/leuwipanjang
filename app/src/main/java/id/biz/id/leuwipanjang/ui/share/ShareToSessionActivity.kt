package id.biz.id.leuwipanjang.ui.share

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import id.biz.id.leuwipanjang.R
import id.biz.id.leuwipanjang.data.model.AuthType
import id.biz.id.leuwipanjang.data.model.SshHost
import id.biz.id.leuwipanjang.data.repository.HostRepository
import id.biz.id.leuwipanjang.data.repository.KeyRepository
import id.biz.id.leuwipanjang.ssh.SessionRegistry
import id.biz.id.leuwipanjang.ssh.SshConnectionListener
import id.biz.id.leuwipanjang.ssh.SshManager
import id.biz.id.leuwipanjang.ui.terminal.UploadFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Target of Android's Share menu. Asks which session the shared files go to (connecting
 * first if that host has none open), then uploads them into that shell's current folder.
 * It only shows dialogs, over the app the files were shared from, and closes once the
 * files are opened for uploading: the upload itself carries on in the background.
 *
 * The upload runs from here, not from a terminal screen, because only this activity was
 * given permission to read the files.
 */
class ShareToSessionActivity : AppCompatActivity() {

    /** A session this screen opened, listened to until it connects or fails. */
    private var opened: SshManager? = null
    private var openedListener: SshConnectionListener? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Only content:// URIs: a file:// URI could point into this app's own private files.
        val uris = sharedUris(intent).filter { it.scheme == ContentResolver.SCHEME_CONTENT }
        if (uris.isEmpty()) {
            Toast.makeText(this, R.string.share_no_files, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val hosts = HostRepository(this).getAll()
        if (hosts.isEmpty()) {
            Toast.makeText(this, R.string.share_no_hosts, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // Open sessions first (most recent first), then the other hosts, last used first.
        val open = SessionRegistry.all.filter { !it.isClosed }.map { it.host.id }.reversed()
        val choices = hosts.filter { it.id in open }.sortedBy { open.indexOf(it.id) } +
            hosts.filter { it.id !in open }.sortedByDescending { it.lastConnected ?: 0L }
        val labels = choices.map { host ->
            val label = "${host.alias}  ·  ${host.username}@${host.hostname}"
            if (host.id in open) "● $label  (${getString(R.string.share_session_active)})" else label
        }.toTypedArray()

        var chosen = false
        AlertDialog.Builder(this)
            .setTitle(R.string.share_pick_session)
            .setItems(labels) { _, which ->
                chosen = true
                uploadTo(choices[which], uris)
            }
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener { if (!chosen && !isChangingConfigurations) finish() }
            .show()
    }

    private fun uploadTo(host: SshHost, uris: List<Uri>) {
        val existing = SessionRegistry.get(host.id)
        if (existing != null && existing.isConnected) {
            UploadFlow(this, existing) { finish() }.start(uris)
            return
        }
        // Not connected yet: open the session (or wait for the one already connecting).
        var error: String? = null
        val session = existing ?: openSession(host) { error = it }
        val connecting = AlertDialog.Builder(this)
            .setMessage(getString(R.string.share_connecting, host.alias))
            .setOnCancelListener {
                opened?.let { SessionRegistry.close(it) }
                finish()
            }
            .show()
        lifecycleScope.launch {
            while (!session.isConnected && !session.isClosed) delay(POLL_MS)
            if (!connecting.isShowing) return@launch // cancelled
            connecting.dismiss()
            if (!session.isConnected) {
                Toast.makeText(
                    this@ShareToSessionActivity,
                    getString(R.string.share_connect_failed, error ?: host.hostname),
                    Toast.LENGTH_LONG
                ).show()
                finish()
                return@launch
            }
            stopListening()
            // Let the shell print its first prompt, and so report its folder.
            delay(FIRST_PROMPT_MS)
            UploadFlow(this@ShareToSessionActivity, session) { finish() }.start(uris)
        }
    }

    /** Starts a session for [host] that keeps running after this screen (like the terminal's). */
    private fun openSession(host: SshHost, reportError: (String) -> Unit): SshManager {
        val key = if (host.authType == AuthType.KEY) host.keyId?.let { KeyRepository(this).getById(it) } else null
        val listener = object : SshConnectionListener {
            override fun onConnecting() {}
            override fun onConnected() {}
            override fun onDataReceived(text: String) {}
            override fun onError(errorMessage: String) = reportError(errorMessage)
            override fun onDisconnected() {}
        }
        val session = SessionRegistry.open(this, host, key)
        session.attach(listener)
        opened = session
        openedListener = listener
        return session
    }

    /** A terminal screen opened later replays the session's output; stop listening here. */
    private fun stopListening() {
        val session = opened ?: return
        openedListener?.let { session.detach(it) }
        opened = null
        openedListener = null
    }

    override fun onDestroy() {
        stopListening()
        super.onDestroy()
    }

    private fun sharedUris(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND ->
            listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE ->
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else -> emptyList()
    }

    private companion object {
        const val POLL_MS = 200L
        const val FIRST_PROMPT_MS = 1500L
    }
}
