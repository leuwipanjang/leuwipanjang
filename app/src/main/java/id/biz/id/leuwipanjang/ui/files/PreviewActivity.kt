package id.biz.id.leuwipanjang.ui.files

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.format.Formatter
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.jcraft.jsch.SftpProgressMonitor
import id.biz.id.leuwipanjang.R
import id.biz.id.leuwipanjang.databinding.ActivityPreviewBinding
import id.biz.id.leuwipanjang.files.FileKind
import id.biz.id.leuwipanjang.files.FileKinds
import id.biz.id.leuwipanjang.files.LocalFiles
import id.biz.id.leuwipanjang.ssh.SessionRegistry
import id.biz.id.leuwipanjang.ssh.Transfers
import id.biz.id.leuwipanjang.utils.setupEdgeToEdge
import io.noties.markwon.Markwon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Shows a file from the server without saving it: it is fetched into the app's cache and
 * shown here (images, PDF, Markdown, text), or handed to another app ("Open with").
 * Save copies it into Download/LeuwiPanjang. The cached copy is removed when this screen
 * closes, unless another app was given it, then on a later visit.
 */
class PreviewActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_HOST_ID = "host_id"
        private const val EXTRA_PATH = "path"
        private const val EXTRA_SIZE = "size"

        /** Text beyond this many characters is not shown (the whole file can still be saved). */
        private const val MAX_TEXT_CHARS = 300_000
        /** Cached previews older than this are removed when a new one opens. */
        private const val CACHE_MAX_AGE_MS = 60 * 60 * 1000L
        private const val PROGRESS_EVERY_MS = 150L

        /** Above this, ask before fetching a file just to look at it. */
        const val LARGE_FILE_BYTES = 25L * 1024 * 1024

        fun intent(context: Context, hostId: String, path: String, size: Long): Intent =
            Intent(context, PreviewActivity::class.java)
                .putExtra(EXTRA_HOST_ID, hostId)
                .putExtra(EXTRA_PATH, path)
                .putExtra(EXTRA_SIZE, size)
    }

    private lateinit var binding: ActivityPreviewBinding
    private lateinit var remotePath: String
    private lateinit var name: String
    private var file: File? = null
    private var mime = "application/octet-stream"
    private var fetchJob: Job? = null
    /** Another app was given the cached copy: keep it for now. */
    private var handedOut = false

    private var pdf: PdfPages? = null
    private var markdown: CharSequence? = null
    private var plainText: String? = null
    private var showingSource = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPreviewBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupEdgeToEdge(binding.root)

        val session = intent.getStringExtra(EXTRA_HOST_ID)?.let { SessionRegistry.get(it) }
        remotePath = intent.getStringExtra(EXTRA_PATH).orEmpty()
        name = Transfers.nameOf(remotePath)
        mime = LocalFiles.mimeOf(name)
        val size = intent.getLongExtra(EXTRA_SIZE, -1)

        binding.tvTitle.text = name
        binding.tvSubtitle.text = if (size >= 0) "${Formatter.formatShortFileSize(this, size)} · $remotePath" else remotePath
        binding.btnBack.setOnClickListener { finish() }
        binding.btnSave.setOnClickListener { save() }
        binding.btnShare.setOnClickListener { share() }
        binding.btnOpenWith.setOnClickListener { openWith() }
        binding.btnMessageOpenWith.setOnClickListener { openWith() }
        binding.btnSource.setOnClickListener { toggleSource() }
        binding.pageZoom.setOnClickListener { }
        onBackPressedDispatcher.addCallback(this) {
            if (binding.pageZoom.visibility == View.VISIBLE) closePage() else finish()
        }

        if (session == null || !session.isConnected || remotePath.isEmpty()) {
            showMessage(getString(R.string.terminal_paste_not_connected), canOpen = false)
            return
        }
        purgeOldPreviews()
        fetch(session, size)
    }

    // ------------------------------------------------------------------ fetching

    private fun fetch(session: id.biz.id.leuwipanjang.ssh.SshManager, size: Long) {
        val dir = File(LocalFiles.previewRoot(this), UUID.randomUUID().toString()).apply { mkdirs() }
        val target = File(dir, name)
        binding.tvLoading.text = getString(R.string.preview_fetching)
        binding.progress.isIndeterminate = size <= 0
        fetchJob = lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val sftp = session.openSftp()
                    try {
                        var got = 0L
                        var lastShown = 0L
                        target.outputStream().use { out ->
                            sftp.get(Transfers.quote(remotePath), out, object : SftpProgressMonitor {
                                override fun init(op: Int, src: String?, dest: String?, max: Long) {}
                                override fun count(count: Long): Boolean {
                                    got += count
                                    val now = System.currentTimeMillis()
                                    if (size > 0 && now - lastShown >= PROGRESS_EVERY_MS) {
                                        lastShown = now
                                        val done = got
                                        binding.progress.post { showProgress(done, size) }
                                    }
                                    return isActive
                                }
                                override fun end() {}
                            })
                        }
                        if (!isActive) throw IOException("Cancelled")
                    } finally {
                        sftp.disconnect()
                    }
                }
                file = target
                binding.btnSave.isEnabled = true
                binding.btnShare.isEnabled = true
                binding.btnOpenWith.isEnabled = true
                show(target)
            } catch (e: Exception) {
                target.delete()
                if (isActive) showMessage(getString(R.string.preview_failed, Transfers.describe(e)), canOpen = false)
            }
        }
    }

    private fun showProgress(done: Long, total: Long) {
        val percent = (done * 100 / total).toInt().coerceIn(0, 100)
        binding.progress.progress = percent
        binding.tvLoading.text = getString(
            R.string.preview_fetching_progress,
            Formatter.formatShortFileSize(this, done),
            Formatter.formatShortFileSize(this, total),
        )
    }

    // ------------------------------------------------------------------ showing

    private suspend fun show(file: File) {
        var kind = FileKinds.of(name)
        if (kind == FileKind.OTHER && withContext(Dispatchers.IO) { FileKinds.looksLikeText(file) }) {
            kind = FileKind.TEXT
        }
        try {
            when (kind) {
                FileKind.IMAGE -> showImage(file)
                FileKind.PDF -> showPdf(file)
                FileKind.MARKDOWN -> showMarkdown(file)
                FileKind.TEXT -> showText(file)
                FileKind.OTHER -> showMessage(getString(R.string.preview_unsupported), canOpen = true)
            }
        } catch (e: Exception) {
            showMessage(getString(R.string.preview_cannot_show, Transfers.describe(e)), canOpen = true)
        }
    }

    private suspend fun showImage(file: File) {
        val metrics = resources.displayMetrics
        // Decode at about twice the screen size: sharp when zoomed in, light on memory.
        val maxSide = (maxOf(metrics.widthPixels, metrics.heightPixels) * 2).coerceAtMost(4096)
        val drawable = withContext(Dispatchers.IO) { decodeImage(file, maxSide) }
            ?: throw IOException(getString(R.string.preview_bad_image))
        binding.layoutLoading.visibility = View.GONE
        binding.image.visibility = View.VISIBLE
        binding.image.setImageDrawable(drawable)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && drawable is AnimatedImageDrawable) drawable.start()
    }

    private fun decodeImage(file: File, maxSide: Int): Drawable? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // ImageDecoder also plays animated GIF/WebP and reads HEIF.
            return runCatching {
                ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val side = maxOf(info.size.width, info.size.height)
                    if (side > maxSide) decoder.setTargetSampleSize(Integer.highestOneBit(side / maxSide).coerceAtLeast(1) * 2)
                }
            }.getOrNull()
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        return BitmapDrawable(resources, bitmap)
    }

    private suspend fun showText(file: File) {
        val (text, cut) = withContext(Dispatchers.IO) { readText(file) }
        plainText = text
        setText(text, monospace = true, cut = cut)
    }

    private suspend fun showMarkdown(file: File) {
        val (text, cut) = withContext(Dispatchers.IO) { readText(file) }
        plainText = text
        val markwon = Markwon.create(this)
        markdown = withContext(Dispatchers.Default) { markwon.toMarkdown(text) }
        binding.btnSource.visibility = View.VISIBLE
        setText(markdown!!, monospace = false, cut = cut)
        markwon.setParsedMarkdown(binding.tvText, markdown as android.text.Spanned)
    }

    private fun toggleSource() {
        val rendered = markdown ?: return
        showingSource = !showingSource
        if (showingSource) {
            setText(plainText.orEmpty(), monospace = true, cut = false)
        } else {
            setText(rendered, monospace = false, cut = false)
            Markwon.create(this).setParsedMarkdown(binding.tvText, rendered as android.text.Spanned)
        }
        binding.btnSource.contentDescription =
            getString(if (showingSource) R.string.preview_show_rendered else R.string.preview_show_source)
    }

    private fun setText(text: CharSequence, monospace: Boolean, cut: Boolean) {
        binding.layoutLoading.visibility = View.GONE
        binding.scrollText.visibility = View.VISIBLE
        binding.tvText.typeface = if (monospace) Typeface.MONOSPACE else Typeface.DEFAULT
        binding.tvText.text = text
        if (cut) Toast.makeText(this, R.string.preview_text_cut, Toast.LENGTH_LONG).show()
    }

    /** The file as UTF-8 text, at most [MAX_TEXT_CHARS]; the flag says whether it was cut. */
    private fun readText(file: File): Pair<String, Boolean> {
        file.reader(Charsets.UTF_8).use { reader ->
            val buffer = CharArray(MAX_TEXT_CHARS + 1)
            var n = 0
            while (n < buffer.size) {
                val r = reader.read(buffer, n, buffer.size - n)
                if (r < 0) break
                n += r
            }
            val cut = n > MAX_TEXT_CHARS
            return String(buffer, 0, minOf(n, MAX_TEXT_CHARS)) to cut
        }
    }

    private suspend fun showPdf(file: File) {
        val pages = PdfPages.open(file) // throws for damaged or password-protected files
        pdf = pages
        val count = pages.count
        binding.layoutLoading.visibility = View.GONE
        binding.pdfPages.visibility = View.VISIBLE
        binding.pdfPages.layoutManager = LinearLayoutManager(this)
        binding.pdfPages.adapter = PdfAdapter(pages)
        binding.tvPageNumber.visibility = View.VISIBLE
        binding.tvPageNumber.text = getString(R.string.preview_page, 1, count)
        binding.pdfPages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val lm = recyclerView.layoutManager as LinearLayoutManager
                val first = lm.findFirstVisibleItemPosition().coerceAtLeast(0)
                binding.tvPageNumber.text = getString(R.string.preview_page, first + 1, count)
            }
        })
    }

    /** Shows page [index] full screen, rendered sharper, to zoom into. */
    private fun openPage(index: Int) {
        val pages = pdf ?: return
        val width = (resources.displayMetrics.widthPixels * 2.5f).toInt()
        lifecycleScope.launch {
            val bitmap = runCatching { pages.render(index, width) }.getOrNull() ?: return@launch
            binding.pageZoom.setImageBitmap(bitmap)
            binding.pageZoom.visibility = View.VISIBLE
            binding.tvPageNumber.text = getString(R.string.preview_page, index + 1, pages.count)
        }
    }

    private fun closePage() {
        binding.pageZoom.visibility = View.GONE
        binding.pageZoom.setImageDrawable(null)
    }

    private fun showMessage(text: String, canOpen: Boolean) {
        binding.layoutLoading.visibility = View.GONE
        binding.layoutMessage.visibility = View.VISIBLE
        binding.tvMessage.text = text
        binding.btnMessageOpenWith.visibility = if (canOpen && file != null) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------------ actions

    private fun save() {
        val source = file ?: return
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { LocalFiles.saveCopy(this@PreviewActivity, source, name) } }
            val message = result.fold(
                { getString(R.string.preview_saved, it.name, LocalFiles.downloadsLabel(this@PreviewActivity)) },
                { getString(R.string.preview_save_failed, Transfers.describe(it)) },
            )
            Toast.makeText(this@PreviewActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun share() {
        val source = file ?: return
        handedOut = true
        startActivity(LocalFiles.shareIntent(listOf(LocalFiles.uriFor(this, source)), mime, getString(R.string.file_share)))
    }

    private fun openWith() {
        val source = file ?: return
        handedOut = true
        try {
            startActivity(LocalFiles.viewIntent(LocalFiles.uriFor(this, source), mime, getString(R.string.file_open_with)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.preview_no_app, Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------------ cache

    private fun purgeOldPreviews() {
        val cutoff = System.currentTimeMillis() - CACHE_MAX_AGE_MS
        LocalFiles.previewRoot(this).listFiles()?.forEach { dir ->
            if (dir.lastModified() < cutoff) dir.deleteRecursively()
        }
    }

    override fun onDestroy() {
        fetchJob?.cancel()
        pdf?.close()
        if (isFinishing && !handedOut) file?.parentFile?.deleteRecursively()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ PDF

    /** A PDF's pages, rendered on one thread (PdfRenderer allows no more). */
    private class PdfPages private constructor(
        private val fd: ParcelFileDescriptor,
        private val renderer: PdfRenderer,
        private val sizes: List<Pair<Int, Int>>,
        private val thread: java.util.concurrent.ExecutorService,
    ) {
        private val dispatcher = thread.asCoroutineDispatcher()
        val count get() = sizes.size

        /** Height for [width] pixels, keeping the page's shape. */
        fun heightFor(index: Int, width: Int): Int = sizes[index].let { (w, h) -> width * h / w }

        suspend fun render(index: Int, width: Int): Bitmap = withContext(dispatcher) {
            val page = renderer.openPage(index)
            try {
                val w = width.coerceIn(1, 4096)
                val h = (w.toLong() * page.height / page.width).toInt().coerceIn(1, 8192)
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            } finally {
                page.close()
            }
        }

        fun close() {
            thread.execute {
                runCatching { renderer.close() }
                runCatching { fd.close() }
            }
            thread.shutdown()
        }

        companion object {
            suspend fun open(file: File): PdfPages {
                val thread = Executors.newSingleThreadExecutor()
                return withContext(thread.asCoroutineDispatcher()) {
                    val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    try {
                        val renderer = PdfRenderer(fd)
                        val sizes = (0 until renderer.pageCount).map { i ->
                            renderer.openPage(i).use { it.width to it.height }
                        }
                        PdfPages(fd, renderer, sizes, thread)
                    } catch (e: Exception) {
                        fd.close()
                        thread.shutdown()
                        throw e
                    }
                }
            }
        }
    }

    private inner class PdfAdapter(private val pages: PdfPages) : RecyclerView.Adapter<PdfAdapter.Holder>() {
        private val cache = object : LruCache<Int, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
            override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
        }

        inner class Holder(val view: ImageView) : RecyclerView.ViewHolder(view) {
            var job: Job? = null
        }

        override fun getItemCount() = pages.count

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.FIT_XY
                setBackgroundColor(Color.WHITE)
                contentDescription = null
            }
            return Holder(view)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val margin = (8 * resources.displayMetrics.density).toInt()
            val width = binding.pdfPages.width - 2 * margin
            holder.view.layoutParams = RecyclerView.LayoutParams(width, pages.heightFor(position, width)).apply {
                setMargins(margin, margin / 2, margin, margin / 2)
            }
            holder.view.setOnClickListener { openPage(holder.bindingAdapterPosition) }
            holder.job?.cancel()
            val cached = cache.get(position)
            holder.view.setImageBitmap(cached)
            if (cached != null) return
            holder.job = lifecycleScope.launch {
                val bitmap = runCatching { pages.render(position, width) }.getOrNull() ?: return@launch
                cache.put(position, bitmap)
                if (holder.bindingAdapterPosition == position) holder.view.setImageBitmap(bitmap)
            }
        }

        override fun onViewRecycled(holder: Holder) {
            holder.job?.cancel()
            holder.view.setImageBitmap(null)
        }
    }
}
