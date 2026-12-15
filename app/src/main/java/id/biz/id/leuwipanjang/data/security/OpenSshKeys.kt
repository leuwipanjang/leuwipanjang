package id.biz.id.leuwipanjang.data.security

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.util.PrivateKeyFactory
import org.bouncycastle.util.encoders.Base64
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.SecureRandom

/**
 * Ed25519 keys in OpenSSH's own private key format ("-----BEGIN OPENSSH PRIVATE KEY-----"),
 * which JSch reads. The PKCS#8 form Bouncy Castle writes ("BEGIN PRIVATE KEY", version 2
 * with the public key inside) is rejected by JSch as "invalid privatekey".
 */
object OpenSshKeys {

    private const val PKCS8_HEADER = "-----BEGIN PRIVATE KEY-----"

    /** The unencrypted OpenSSH private key file for [key]. */
    fun ed25519PrivatePem(key: Ed25519PrivateKeyParameters, comment: String): String {
        val seed = key.encoded // 32 bytes
        val pub = key.generatePublicKey().encoded // 32 bytes
        val publicBlob = blob { string("ssh-ed25519"); bytes(pub) }

        val check = SecureRandom().nextInt()
        val private = ByteArrayOutputStream()
        DataOutputStream(private).apply {
            writeInt(check)
            writeInt(check)
            string("ssh-ed25519")
            bytes(pub)
            bytes(seed + pub) // OpenSSH keeps the 64-byte form: seed then public key
            string(comment)
        }
        // Pad to the "none" cipher's block size with 1, 2, 3, …
        var pad = 1
        while (private.size() % 8 != 0) private.write(pad++)

        val file = ByteArrayOutputStream()
        DataOutputStream(file).apply {
            write("openssh-key-v1".toByteArray(Charsets.US_ASCII))
            write(0)
            string("none") // cipher
            string("none") // kdf
            bytes(ByteArray(0)) // kdf options
            writeInt(1) // number of keys
            bytes(publicBlob)
            bytes(private.toByteArray())
        }
        return pem("OPENSSH PRIVATE KEY", file.toByteArray(), lineLength = 70)
    }

    /** The public key line ("ssh-ed25519 AAAA… comment") and its wire bytes, for [key]. */
    fun ed25519Public(key: Ed25519PrivateKeyParameters): ByteArray =
        blob { string("ssh-ed25519"); bytes(key.generatePublicKey().encoded) }

    /**
     * If [pem] is an Ed25519 key in PKCS#8 form, the key itself; null for anything else
     * (OpenSSH format, RSA, encrypted keys, …).
     */
    fun pkcs8Ed25519(pem: String): Ed25519PrivateKeyParameters? {
        val text = pem.trim()
        if (!text.startsWith(PKCS8_HEADER)) return null
        val body = text.lineSequence().filterNot { it.startsWith("-----") }.joinToString("")
        return runCatching { PrivateKeyFactory.createKey(Base64.decode(body)) }
            .getOrNull() as? Ed25519PrivateKeyParameters
    }

    private fun pem(type: String, data: ByteArray, lineLength: Int): String {
        val b64 = Base64.toBase64String(data)
        return buildString {
            append("-----BEGIN $type-----\n")
            b64.chunked(lineLength).forEach { append(it).append('\n') }
            append("-----END $type-----\n")
        }
    }

    private fun blob(write: DataOutputStream.() -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).write()
        return out.toByteArray()
    }

    private fun DataOutputStream.string(s: String) = bytes(s.toByteArray(Charsets.UTF_8))

    private fun DataOutputStream.bytes(b: ByteArray) {
        writeInt(b.size)
        write(b)
    }
}
