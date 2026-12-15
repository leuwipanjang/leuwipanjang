package id.biz.id.leuwipanjang.ui.files

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.jcraft.jsch.ChannelSftp
import id.biz.id.leuwipanjang.R
import id.biz.id.leuwipanjang.databinding.ActivityRemoteBrowserBinding
import id.biz.id.leuwipanjang.databinding.ItemRemoteFileBinding
import id.biz.id.leuwipanjang.files.FileKind
import id.biz.id.leuwipanjang.files.FileKinds
import id.biz.id.leuwipanjang.files.LocalFiles
import id.biz.id.leuwipanjang.ssh.FileDownloader
import id.biz.id.leuwipanjang.ssh.RemoteFiles
import id.biz.id.leuwipanjang.ssh.RemoteFolder
import id.biz.id.leuwipanjang.ssh.SessionRegistry
import id.biz.id.leuwipanjang.ssh.SshManager
import id.biz.id.leuwipanjang.ssh.SshSessionService
import id.biz.id.leuwipanjang.ssh.Transfers
import id.biz.id.leuwipanjang.utils.setupEdgeToEdge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/**
 * The server's files, starting in the folder the session's shell is in. Tap a folder to
 * open it, a file to look at it ([PreviewActivity]); long-press to select files or folders
 * and download them (folders as .tar.gz) into Download/LeuwiPanjang.
 */
class RemoteBrowserActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_HOST_ID = "host_id"
        private const val EXTRA_DIR = "dir"
        private const val PREF_SHOW_HIDDEN = "browser_show_hidden"

        /** Opens the browser for the session of [hostId], in [dir] or else the shell's folder. */
        fun intent(context: Context, hostId: String, dir: String? = null): Intent =
            Intent(context, RemoteBrowserActivity::class.java)
                .putExtra(EXTRA_HOST_ID, hostId)
                .putExtra(EXTRA_DIR, dir)
    }

    private lateinit var binding: ActivityRemoteBrowserBinding
    private lateinit var session: SshManager
    private val prefs by lazy { getSharedPreferences(SshSessionService.PREFS, MODE_PRIVATE) }

    /** One SFTP channel for listings; JSch channels are not safe to share between threads. */
    private var sftp: ChannelSftp? = null
    private val sftpLock = Mutex()

    private var dir = ""
    private val history = ArrayDeque<String>()
    private var entries: List<RemoteFiles.Entry> = emptyList()
    private val selected = linkedMapOf<String, RemoteFiles.Entry>()
    private var showHidden = false
    private var loadJob: Job? = null
    private val adapter = Adapter()
    private val dateFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRemoteBrowserBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupEdgeToEdge(binding.root)

        val found = intent.getStringExtra(EXTRA_HOST_ID)?.let { SessionRegistry.get(it) }
        if (found == null || !found.isConnected) {
            Toast.makeText(this, R.string.terminal_paste_not_connected, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        session = found
        showHidden = prefs.getBoolean(PREF_SHOW_HIDDEN, false)
        binding.tvTitle.text = "${session.host.username}@${session.host.hostname}"
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter

        binding.btnBack.setOnClickListener { finish() }
        binding.btnUp.setOnClickListener { open(Transfers.parentOf(dir)) }
        binding.btnRefresh.setOnClickListener { load(dir) }
        binding.btnHidden.setOnClickListener {
            showHidden = !showHidden
            prefs.edit { putBoolean(PREF_SHOW_HIDDEN, showHidden) }
            updateHiddenButton()
            showEntries()
        }
        binding.btnClearSelection.setOnClickListener { clearSelection() }
        binding.btnDownload.setOnClickListener { downloadSelected() }
        updateHiddenButton()

        onBackPressedDispatcher.addCallback(this) {
            when {
                selected.isNotEmpty() -> clearSelection()
                history.isNotEmpty() -> load(history.removeLast())
                else -> finish()
            }
        }

        val start = intent.getStringExtra(EXTRA_DIR)
        binding.progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            val first = start ?: session.cwd.dir
                ?: withContext(Dispatchers.IO) { RemoteFolder.probe(session).path }
            load(first)
        }
    }

    private fun updateHiddenButton() {
        binding.btnHidden.alpha = if (showHidden) 1f else 0.45f
        binding.btnHidden.contentDescription =
            getString(if (showHidden) R.string.browser_hide_hidden else R.string.browser_show_hidden)
    }

    /** Goes to [path], remembering the current folder for Back. */
    private fun open(path: String) {
        if (path == dir) return
        if (dir.isNotEmpty()) history.addLast(dir)
        load(path)
    }

    private fun load(path: String) {
        loadJob?.cancel()
        clearSelection()
        binding.progress.visibility = View.VISIBLE
        binding.tvEmpty.visibility = View.GONE
        loadJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    withSftp { channel ->
                        val abs = RemoteFiles.absolute(channel, path)
                        abs to RemoteFiles.list(channel, abs)
                    }
                }
            }
            binding.progress.visibility = View.GONE
            result.onSuccess { (abs, list) ->
                dir = abs
                entries = list
                binding.tvPath.text = abs
                binding.btnUp.isEnabled = abs != "/"
                showEntries()
                binding.list.scrollToPosition(0)
            }.onFailure { e ->
                if (dir.isEmpty()) dir = path
                binding.tvPath.text = path
                entries = emptyList()
                adapter.submit(emptyList())
                binding.tvEmpty.text = getString(R.string.browser_cannot_open, Transfers.describe(e))
                binding.tvEmpty.visibility = View.VISIBLE
            }
        }
    }

    private fun showEntries() {
        val shown = if (showHidden) entries else entries.filter { !it.name.startsWith(".") }
        adapter.submit(shown)
        binding.tvEmpty.text = getString(R.string.browser_empty)
        binding.tvEmpty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
    }

    /** Runs [block] with the listing channel, reopening it if the connection dropped it. */
    private suspend fun <T> withSftp(block: (ChannelSftp) -> T): T = sftpLock.withLock {
        val channel = sftp?.takeIf { it.isConnected } ?: session.openSftp().also { sftp = it }
        block(channel)
    }

    // ------------------------------------------------------------------ actions

    private fun onTap(entry: RemoteFiles.Entry) {
        when {
            selected.isNotEmpty() -> toggle(entry)
            entry.isDir -> open(entry.path)
            else -> preview(entry)
        }
    }

    private fun preview(entry: RemoteFiles.Entry) {
        val start = { startActivity(PreviewActivity.intent(this, session.host.id, entry.path, entry.size)) }
        if (entry.size <= PreviewActivity.LARGE_FILE_BYTES) return start()
        AlertDialog.Builder(this)
            .setTitle(entry.name)
            .setMessage(getString(R.string.browser_large_preview, Formatter.formatShortFileSize(this, entry.size)))
            .setPositiveButton(R.string.browser_view) { _, _ -> start() }
            .setNeutralButton(R.string.browser_download) { _, _ -> download(listOf(entry)) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun toggle(entry: RemoteFiles.Entry) {
        if (selected.remove(entry.path) == null) selected[entry.path] = entry
        updateSelectionBar()
        adapter.notifyDataSetChanged()
    }

    private fun clearSelection() {
        if (selected.isEmpty()) return
        selected.clear()
        updateSelectionBar()
        adapter.notifyDataSetChanged()
    }

    private fun updateSelectionBar() {
        binding.layoutSelection.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        binding.tvSelected.text = resources.getQuantityString(R.plurals.browser_selected, selected.size, selected.size)
    }

    private fun downloadSelected() {
        download(selected.values.toList())
        clearSelection()
    }

    private fun download(list: List<RemoteFiles.Entry>) {
        FileDownloader.start(this, session, list.map { FileDownloader.Item(it.path, it.name, it.isDir, it.size) })
        Toast.makeText(
            this,
            resources.getQuantityString(R.plurals.browser_downloading, list.size, list.size, LocalFiles.downloadsLabel(this)),
            Toast.LENGTH_SHORT
        ).show()
    }

    override fun onDestroy() {
        val channel = sftp
        sftp = null
        // Disconnecting talks to the server: not on the main thread.
        if (channel != null) Thread { channel.disconnect() }.start()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ list

    private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
        private var items: List<RemoteFiles.Entry> = emptyList()

        inner class Holder(val b: ItemRemoteFileBinding) : RecyclerView.ViewHolder(b.root)

        fun submit(list: List<RemoteFiles.Entry>) {
            items = list
            notifyDataSetChanged()
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemRemoteFileBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = items[position]
            val b = holder.b
            val context = b.root.context
            b.tvName.text = if (entry.isLink) "${entry.name}  →" else entry.name
            val date = if (entry.modified > 0) dateFormat.format(Date(entry.modified * 1000)) else ""
            b.tvMeta.text = if (entry.isDir) {
                listOf(getString(R.string.browser_folder), date).filter { it.isNotEmpty() }.joinToString(" · ")
            } else {
                listOf(Formatter.formatShortFileSize(context, entry.size), date).filter { it.isNotEmpty() }.joinToString(" · ")
            }
            b.icon.setImageResource(
                when {
                    entry.isDir -> R.drawable.ic_folder
                    else -> when (FileKinds.of(entry.name)) {
                        FileKind.IMAGE -> R.drawable.ic_image
                        FileKind.PDF, FileKind.MARKDOWN, FileKind.TEXT -> R.drawable.ic_description
                        FileKind.OTHER -> R.drawable.ic_file
                    }
                }
            )
            b.icon.imageTintList = ContextCompat.getColorStateList(
                context, if (entry.isDir) R.color.primary else R.color.text_secondary
            )
            b.root.isActivated = entry.path in selected
            b.root.setOnClickListener { onTap(entry) }
            b.root.setOnLongClickListener {
                toggle(entry)
                true
            }
        }
    }
}
