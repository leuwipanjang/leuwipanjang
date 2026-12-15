package id.biz.id.leuwipanjang.ssh

import java.io.ByteArrayOutputStream

/**
 * Finds OSC sequences that start with [start] (e.g. `ESC ] 7 ;`) in terminal output and
 * passes each body (up to BEL or `ESC \`) to [onBody]. Output arrives in chunks, so a
 * sequence split across two chunks is completed by the next one.
 */
class OscScanner(private val start: String, private val onBody: (String) -> Unit) {

    /** Start of a sequence whose end has not arrived yet. */
    private var pending = ""

    fun feed(text: String) {
        val window = if (pending.isEmpty()) text else pending + text
        pending = ""
        var from = 0
        while (true) {
            val begin = window.indexOf(start, from)
            if (begin < 0) {
                pending = partialStartAtEnd(window)
                return
            }
            val body = begin + start.length
            val bel = window.indexOf(BEL, body)
            val st = window.indexOf(ST, body)
            val end = if (bel < 0) st else if (st < 0) bel else minOf(bel, st)
            if (end < 0) {
                // Not finished yet; drop it if it grows past any sensible length.
                if (window.length - begin <= MAX_SEQUENCE) pending = window.substring(begin)
                return
            }
            onBody(window.substring(body, end))
            from = end + 1
        }
    }

    /** The longest proper prefix of [start] that [window] ends with, so it can be completed. */
    private fun partialStartAtEnd(window: String): String {
        for (n in start.length - 1 downTo 1) {
            if (window.endsWith(start.substring(0, n))) return start.substring(0, n)
        }
        return ""
    }

    private companion object {
        const val BEL = '\u0007'
        const val ST = "\u001B\\"
        const val MAX_SEQUENCE = 8192
    }
}

/**
 * Follows the folder the remote shell reports with OSC 7 (`ESC ] 7 ; file://host/path`).
 * Shells set up for it send this at every prompt.
 */
class CwdTracker {

    /** Last folder the shell reported, or null if it never reported one. */
    @Volatile
    var dir: String? = null
        private set

    private val scanner = OscScanner("\u001B]7;") { body -> parse(body)?.let { dir = it } }

    fun feed(text: String) = scanner.feed(text)

    companion object {
        /** The path of a `file://host/path` URL, percent-decoded; null if it is not one. */
        fun parse(value: String): String? {
            if (!value.startsWith("file://")) return null
            val slash = value.indexOf('/', "file://".length)
            if (slash < 0) return null
            return percentDecode(value.substring(slash)).takeIf { it.startsWith("/") }
        }

        /** Decodes %XX as UTF-8 bytes; other characters (already decoded text) stay as they are. */
        private fun percentDecode(s: String): String {
            if (!s.contains('%')) return s
            val out = ByteArrayOutputStream(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                val hi = if (c == '%' && i + 2 < s.length) Character.digit(s[i + 1], 16) else -1
                val lo = if (hi >= 0) Character.digit(s[i + 2], 16) else -1
                if (lo >= 0) {
                    out.write(hi * 16 + lo)
                    i += 3
                } else {
                    // Keep surrogate pairs together so they encode as one character.
                    val len = if (Character.isHighSurrogate(c) && i + 1 < s.length) 2 else 1
                    out.write(s.substring(i, i + len).toByteArray(Charsets.UTF_8))
                    i += len
                }
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        }
    }
}

/**
 * Requests printed by the `lpget` / `lpview` shell functions:
 * `ESC ] 1337 ; LeuwiPanjang=<get|view>;<unix time>;file://host/path BEL`.
 * The time lets output that is shown again later (a session keeper replaying its log on
 * re-attach) be told apart from a command just run; the same request is passed on once.
 */
class FileRequestScanner(
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    private val onRequest: (FileRequest) -> Unit,
) {
    private val seen = LinkedHashSet<String>()

    private val scanner = OscScanner("\u001B]1337;LeuwiPanjang=") { body ->
        val parts = body.split(';', limit = 3)
        if (parts.size != 3) return@OscScanner
        val mode = when (parts[0]) {
            "get" -> FileRequest.Mode.GET
            "view" -> FileRequest.Mode.VIEW
            else -> return@OscScanner
        }
        val time = parts[1].toLongOrNull() ?: return@OscScanner
        val path = CwdTracker.parse(parts[2]) ?: return@OscScanner
        if (kotlin.math.abs(now() - time) > MAX_AGE_SECONDS) return@OscScanner
        if (!seen.add(body)) return@OscScanner
        if (seen.size > MAX_SEEN) seen.remove(seen.first())
        onRequest(FileRequest(mode, normalize(path)))
    }

    fun feed(text: String) = scanner.feed(text)

    companion object {
        /** Requests older (or further ahead, clocks differ) than this are output being replayed. */
        const val MAX_AGE_SECONDS = 300L
        private const val MAX_SEEN = 200

        /** Removes `.` and `..` segments and doubled slashes from an absolute path. */
        fun normalize(path: String): String {
            val out = ArrayDeque<String>()
            for (segment in path.split('/')) {
                when (segment) {
                    "", "." -> {}
                    ".." -> out.removeLastOrNull()
                    else -> out.addLast(segment)
                }
            }
            return "/" + out.joinToString("/")
        }
    }
}

class FileRequest(val mode: Mode, val path: String) {
    enum class Mode { GET, VIEW }
}
