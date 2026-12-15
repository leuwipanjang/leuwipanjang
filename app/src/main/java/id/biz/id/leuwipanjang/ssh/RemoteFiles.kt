package id.biz.id.leuwipanjang.ssh

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpException
import java.io.IOException

/** Folder listings and path handling on the server, over SFTP. All functions block. */
object RemoteFiles {

    class Entry(
        val name: String,
        val path: String,
        val isDir: Boolean,
        val isLink: Boolean,
        /** Bytes; -1 for folders. */
        val size: Long,
        /** Seconds since 1970. */
        val modified: Long,
    )

    /**
     * Absolute form of [path]: `~` is the home folder, a relative path is taken from [base]
     * (home if null), and `.` / `..` are resolved.
     */
    fun absolute(sftp: ChannelSftp, path: String, base: String? = null): String {
        val raw = path.trim().ifEmpty { "~" }
        val home by lazy { sftp.home.trimEnd('/').ifEmpty { "/" } }
        val abs = when {
            raw == "~" -> home
            raw.startsWith("~/") -> home.trimEnd('/') + raw.substring(1)
            raw.startsWith("/") -> raw
            else -> (base ?: home).trimEnd('/') + "/" + raw
        }
        return FileRequestScanner.normalize(abs)
    }

    /** Details of [path], following a symbolic link; throws if it does not exist. */
    fun stat(sftp: ChannelSftp, path: String): Entry {
        val attrs = sftp.stat(Transfers.quote(path))
        val link = runCatching { sftp.lstat(Transfers.quote(path)).isLink }.getOrDefault(false)
        return entry(Transfers.nameOf(path), path, attrs, link)
    }

    /** The folder [dir] must exist and be one. */
    fun requireDir(sftp: ChannelSftp, dir: String) {
        val attrs = try {
            sftp.stat(Transfers.quote(dir))
        } catch (e: SftpException) {
            throw IOException("Folder not found: $dir")
        }
        if (!attrs.isDir) throw IOException("Not a folder: $dir")
    }

    /** Contents of [dir]: folders first, then files, each by name. Links are followed. */
    fun list(sftp: ChannelSftp, dir: String): List<Entry> {
        val base = if (dir.endsWith("/")) dir else "$dir/"
        val entries = sftp.ls(Transfers.quote(dir)).mapNotNull { e ->
            if (e.filename == "." || e.filename == "..") return@mapNotNull null
            val path = base + e.filename
            val attrs = e.attrs
            if (attrs.isLink) {
                // Show a link as what it points to (a broken link as a plain file).
                val target = runCatching { sftp.stat(Transfers.quote(path)) }.getOrNull()
                entry(e.filename, path, target ?: attrs, true)
            } else {
                entry(e.filename, path, attrs, false)
            }
        }
        return entries.sortedWith(compareBy<Entry>({ !it.isDir }, { it.name.lowercase() }, { it.name }))
    }

    private fun entry(name: String, path: String, attrs: SftpATTRS, link: Boolean) = Entry(
        name = name,
        path = path,
        isDir = attrs.isDir,
        isLink = link,
        size = if (attrs.isDir) -1 else attrs.size,
        modified = attrs.mTime.toLong(),
    )
}
