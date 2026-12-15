package id.biz.id.leuwipanjang.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CwdTrackerTest {

    @Test
    fun readsPathEndedByBel() {
        val t = CwdTracker()
        t.feed("prompt\u001B]7;file://server/home/me/project\u0007$ ")
        assertEquals("/home/me/project", t.dir)
    }

    @Test
    fun readsPathEndedByStringTerminator() {
        val t = CwdTracker()
        t.feed("\u001B]7;file:///var/www\u001B\\")
        assertEquals("/var/www", t.dir)
    }

    @Test
    fun keepsTheLatestOfSeveral() {
        val t = CwdTracker()
        t.feed("\u001B]7;file://h/a\u0007x\u001B]7;file://h/b\u0007")
        assertEquals("/b", t.dir)
    }

    @Test
    fun completesASequenceSplitAcrossChunks() {
        val t = CwdTracker()
        t.feed("output\u001B")
        t.feed("]7;file://h/tm")
        assertNull(t.dir)
        t.feed("p/x\u0007more")
        assertEquals("/tmp/x", t.dir)
    }

    @Test
    fun decodesPercentEscapesAsUtf8() {
        val t = CwdTracker()
        t.feed("\u001B]7;file://h/a%20b%25c/%C3%A9/é\u0007")
        assertEquals("/a b%c/é/é", t.dir)
    }

    @Test
    fun leavesABrokenEscapeAlone() {
        assertEquals("/50%/x%zz", CwdTracker.parse("file://h/50%/x%zz"))
    }

    @Test
    fun ignoresOtherSequences() {
        val t = CwdTracker()
        t.feed("\u001B]0;title\u0007\u001B]7;http://h/x\u0007\u001B]7;file://nohost\u0007")
        assertNull(t.dir)
    }
}
