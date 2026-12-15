package id.biz.id.leuwipanjang.data.security

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.util.PrivateKeyInfoFactory
import org.bouncycastle.util.encoders.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.SecureRandom

class OpenSshKeysTest {

    private fun newKey(): Ed25519PrivateKeyParameters {
        val gen = Ed25519KeyPairGenerator()
        gen.init(Ed25519KeyGenerationParameters(SecureRandom()))
        return gen.generateKeyPair().private as Ed25519PrivateKeyParameters
    }

    /** The PKCS#8 PEM earlier versions stored (Bouncy Castle writes version 2, with the public key). */
    private fun legacyPem(key: Ed25519PrivateKeyParameters): String {
        val der = PrivateKeyInfoFactory.createPrivateKeyInfo(key).encoded
        return "-----BEGIN PRIVATE KEY-----\n" + Base64.toBase64String(der).chunked(64).joinToString("\n") +
            "\n-----END PRIVATE KEY-----\n"
    }

    private fun publicLine(key: Ed25519PrivateKeyParameters) =
        "ssh-ed25519 " + Base64.toBase64String(OpenSshKeys.ed25519Public(key)) + " test@host"

    @Test
    fun jschReadsTheOpenSshFormat() {
        val key = newKey()
        val pem = OpenSshKeys.ed25519PrivatePem(key, "test@host")
        assertTrue(pem.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----\n"))
        // addIdentity is what SshManager does; it threw "invalid privatekey" for the old format.
        JSch().addIdentity("k", pem.toByteArray(), publicLine(key).toByteArray(), null)
        val pair = KeyPair.load(JSch(), pem.toByteArray(), null)
        assertArrayEquals(OpenSshKeys.ed25519Public(key), pair.publicKeyBlob)
    }

    @Test
    fun theOldFormatIsConvertedToTheSameKey() {
        val key = newKey()
        val legacy = legacyPem(key)
        val parsed = OpenSshKeys.pkcs8Ed25519(legacy)!!
        assertArrayEquals(key.encoded, parsed.encoded)
        val pem = OpenSshKeys.ed25519PrivatePem(parsed, "c")
        assertArrayEquals(OpenSshKeys.ed25519Public(key), KeyPair.load(JSch(), pem.toByteArray(), null).publicKeyBlob)
    }

    @Test
    fun otherKeysAreLeftAlone() {
        assertNull(OpenSshKeys.pkcs8Ed25519("-----BEGIN OPENSSH PRIVATE KEY-----\nAAAA\n-----END OPENSSH PRIVATE KEY-----"))
        assertNull(OpenSshKeys.pkcs8Ed25519("-----BEGIN PRIVATE KEY-----\nnot base64!\n-----END PRIVATE KEY-----"))
    }

    @Test
    fun opensshAcceptsTheFile() {
        val keygen = listOf("/usr/bin/ssh-keygen", "/usr/local/bin/ssh-keygen").map(::File).firstOrNull { it.canExecute() }
        assumeTrue("ssh-keygen not installed", keygen != null)
        val key = newKey()
        val file = File.createTempFile("ed25519", "").apply { deleteOnExit() }
        file.writeText(OpenSshKeys.ed25519PrivatePem(key, "test@host"))
        // ssh-keygen refuses a private key others can read or write: make it 0600.
        java.nio.file.Files.setPosixFilePermissions(
            file.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")
        )
        val proc = ProcessBuilder(keygen!!.path, "-y", "-f", file.path).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText().trim()
        assertEquals(out, 0, proc.waitFor())
        assertEquals(publicLine(key).substringBeforeLast(' '), out.split(' ').take(2).joinToString(" "))
    }
}
