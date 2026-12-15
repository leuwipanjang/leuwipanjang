package id.biz.id.leuwipanjang.files

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** How a file can be shown inside the app. */
enum class FileKind { IMAGE, PDF, MARKDOWN, TEXT, OTHER }

object FileKinds {

    private val IMAGE = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif")
    private val MARKDOWN = setOf("md", "markdown", "mdown", "mkd")
    private val TEXT = setOf(
        "txt", "log", "csv", "tsv", "json", "jsonl", "yaml", "yml", "toml", "ini", "conf", "cfg", "env",
        "xml", "html", "htm", "css", "scss", "js", "mjs", "cjs", "ts", "tsx", "jsx", "vue", "svelte",
        "py", "rb", "php", "java", "kt", "kts", "gradle", "go", "rs", "c", "h", "cpp", "hpp", "cc",
        "cs", "swift", "dart", "lua", "pl", "r", "sh", "bash", "zsh", "fish", "ps1", "bat", "sql",
        "properties", "lock", "gitignore", "dockerignore", "editorconfig", "svg", "tex", "rst", "org",
        "diff", "patch", "srt", "vtt", "service", "nginx", "pem", "pub", "crt", "csr",
    )

    fun of(name: String): FileKind {
        val ext = name.lowercase().substringAfterLast('.', "")
        return when {
            ext in IMAGE -> FileKind.IMAGE
            ext == "pdf" -> FileKind.PDF
            ext in MARKDOWN -> FileKind.MARKDOWN
            ext in TEXT -> FileKind.TEXT
            else -> FileKind.OTHER
        }
    }

    /** True if the start of [file] is valid UTF-8 without NUL bytes (README, Makefile, …). */
    fun looksLikeText(file: File): Boolean {
        val head = ByteArray(8192)
        val n = file.inputStream().use { it.read(head) }
        if (n <= 0) return true
        if ((0 until n).any { head[it] == 0.toByte() }) return false
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        // The buffer may end inside a multi-byte character: allow up to 3 bytes cut off.
        for (cut in 0..3) {
            if (n - cut <= 0) break
            if (runCatching { decoder.reset().decode(ByteBuffer.wrap(head, 0, n - cut)) }.isSuccess) return true
        }
        return false
    }
}
