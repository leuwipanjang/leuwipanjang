package id.biz.id.leuwipanjang.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileRequestScannerTest {

    private val now = 1_800_000_000L

    private fun scan(vararg chunks: String): List<FileRequest> {
        val out = mutableListOf<FileRequest>()
        val scanner = FileRequestScanner(now = { now }) { out += it }
        chunks.forEach { scanner.feed(it) }
        return out
    }

    private fun seq(mode: String, time: Long, url: String) = "\u001B]1337;LeuwiPanjang=$mode;$time;$url\u0007"

    @Test
    fun readsGetAndView() {
        val got = scan(seq("get", now, "file://h/srv/a%20b.pdf") + "x" + seq("view", now - 5, "file://h/tmp/c.png"))
        assertEquals(listOf(FileRequest.Mode.GET, FileRequest.Mode.VIEW), got.map { it.mode })
        assertEquals(listOf("/srv/a b.pdf", "/tmp/c.png"), got.map { it.path })
    }

    @Test
    fun completesASplitSequence() {
        val s = seq("get", now, "file://h/x/y.txt")
        val got = scan(s.substring(0, 9), s.substring(9, 30), s.substring(30))
        assertEquals(listOf("/x/y.txt"), got.map { it.path })
    }

    @Test
    fun ignoresOldRequestsBeingReplayed() {
        assertTrue(scan(seq("get", now - 3600, "file://h/a")).isEmpty())
    }

    @Test
    fun passesTheSameRequestOnOnce() {
        val s = seq("get", now, "file://h/a")
        assertEquals(1, scan(s, s).size)
    }

    @Test
    fun ignoresUnknownModesAndBadUrls() {
        assertTrue(scan(seq("rm", now, "file://h/a"), seq("get", now, "http://h/a"), seq("get", now, "file://h")).isEmpty())
    }

    @Test
    fun normalizesDotSegments() {
        assertEquals("/srv/b", FileRequestScanner.normalize("/srv/./a/../b"))
        assertEquals("/", FileRequestScanner.normalize("/.."))
        assertEquals("/a/b", FileRequestScanner.normalize("//a//b/"))
    }
}
