package id.biz.id.leuwipanjang.ui.terminal

import android.net.Uri
import android.text.format.Formatter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import id.biz.id.leuwipanjang.R
import id.biz.id.leuwipanjang.databinding.DialogUploadBinding
import id.biz.id.leuwipanjang.ssh.FileUploader
import id.biz.id.leuwipanjang.ssh.RemoteFolder
import id.biz.id.leuwipanjang.ssh.SshManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sends files from the phone to the folder the session's shell is in: finds that folder,
 * offers once per host to set up the shell integration ([ShellIntegration]), lets the user check or
 * change the folder, then hands the files to [FileUploader]. [onDone] runs once, when the
 * user cancels or once the files are opened for uploading (the caller may then close).
 */
class UploadFlow(
    private val activity: AppCompatActivity,
    private val session: SshManager,
    private val onDone: () -> Unit = {},
) {

    private var finished = false

    private fun done() {
        if (finished) return
        finished = true
        onDone()
    }

    fun start(uris: List<Uri>) {
        if (uris.isEmpty() || !session.isConnected) {
            if (uris.isNotEmpty()) {
                Toast.makeText(activity, R.string.terminal_paste_not_connected, Toast.LENGTH_SHORT).show()
            }
            done()
            return
        }
        val finding = AlertDialog.Builder(activity)
            .setMessage(R.string.upload_finding_folder)
            .setOnCancelListener { done() }
            .show()
        activity.lifecycleScope.launch {
            val (items, probe) = withContext(Dispatchers.IO) {
                FileUploader.describe(activity, uris) to RemoteFolder.probe(session)
            }
            if (!finding.isShowing || activity.isFinishing) return@launch // cancelled
            finding.dismiss()
            ShellIntegration(activity, session).offerIfUseful(probe) { confirm(items, probe) }
        }
    }

    /** Shows the files and the destination folder (editable), then starts the upload. */
    private fun confirm(items: List<FileUploader.Item>, probe: RemoteFolder.Probe) {
        if (activity.isFinishing) return done()
        val binding = DialogUploadBinding.inflate(activity.layoutInflater)
        val shown = items.take(MAX_LISTED).joinToString("\n") { item ->
            if (item.size >= 0) "${item.name}  (${Formatter.formatShortFileSize(activity, item.size)})" else item.name
        }
        binding.tvUploadFiles.text = if (items.size > MAX_LISTED) {
            shown + "\n" + activity.getString(R.string.upload_more_files, items.size - MAX_LISTED)
        } else {
            shown
        }
        binding.etUploadDir.setText(probe.path)
        binding.etUploadDir.setSelection(probe.path.length) // long paths: show the end
        val source = activity.getString(
            when (probe.source) {
                RemoteFolder.Source.PROMPT -> R.string.upload_source_prompt
                RemoteFolder.Source.PROCESS -> R.string.upload_source_process
                RemoteFolder.Source.HOME -> R.string.upload_source_home
            }
        )
        // Installed but this shell started before it: it reports nothing until reloaded.
        val reload = probe.bashHookInstalled && probe.source != RemoteFolder.Source.PROMPT
        binding.tvUploadDirSource.text =
            if (reload) source + "\n" + activity.getString(R.string.upload_hook_reload) else source
        AlertDialog.Builder(activity)
            .setTitle(activity.resources.getQuantityString(R.plurals.upload_title, items.size, items.size))
            .setView(binding.root)
            .setPositiveButton(R.string.upload_action) { _, _ ->
                val dir = binding.etUploadDir.text?.toString().orEmpty().trim().ifEmpty { "~" }
                FileUploader.start(activity, session, dir, items, onOpened = ::done) // progress: notification
            }
            .setNegativeButton(R.string.cancel) { _, _ -> done() }
            .setOnCancelListener { done() }
            .show()
    }

    private companion object {
        const val MAX_LISTED = 5
    }
}
