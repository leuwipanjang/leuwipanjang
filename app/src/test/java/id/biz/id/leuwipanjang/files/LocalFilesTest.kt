package id.biz.id.leuwipanjang.files

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalFilesTest {

    private fun free(name: String, vararg taken: String) = LocalFiles.freeName(name) { it in taken }

    @Test
    fun keepsAFreeName() = assertEquals("a.pdf", free("a.pdf"))

    @Test
    fun numbersBeforeTheExtension() = assertEquals("a (2).pdf", free("a.pdf", "a.pdf", "a (1).pdf"))

    @Test
    fun keepsTarGzTogether() = assertEquals("src (1).tar.gz", free("src.tar.gz", "src.tar.gz"))

    @Test
    fun handlesNamesWithoutExtensionAndDotfiles() {
        assertEquals("Makefile (1)", free("Makefile", "Makefile"))
        assertEquals(".env (1)", free(".env", ".env"))
    }
}
