package id.biz.id.leuwipanjang.ssh

/**
 * Works out which folder the shell of a session is in, so uploads can go there, and sets
 * up the shell to report it (OSC 7) when the user agrees.
 */
object RemoteFolder {

    enum class Source {
        /** Reported by the shell at its last prompt (OSC 7). */
        PROMPT,
        /** Read from the program running in the terminal (Linux /proc). */
        PROCESS,
        /** Neither worked: the home folder. */
        HOME,
    }

    class Probe(
        val path: String,
        val source: Source,
        /** Login shell name, e.g. "bash", or "" if unknown. */
        val shell: String,
        /** True if the OSC 7 lines are already in ~/.bashrc. */
        val bashHookInstalled: Boolean,
    )

    /** Marker line written above the lines, also used to see whether they are already there. */
    private const val HOOK_MARKER = "LeuwiPanjang shell integration"

    /** Shared by bash and zsh: report the folder (OSC 7), and lpget / lpview FILE... */
    private val COMMON = """
        |# $HOOK_MARKER: tells the app which folder this shell is in (uploads go there),
        |# and adds lpget FILE... (download to the phone) and lpview FILE (open it there).
        |__leuwipanjang_osc7() { printf '\033]7;file://%s%s\033\\' "${'$'}{HOSTNAME:-${'$'}{HOST:-}}" "${'$'}{PWD//\%/%25}"; }
        |__leuwipanjang_req() { local m=${'$'}1 f p t; shift; [ ${'$'}# -gt 0 ] || { echo "usage: lp${'$'}m FILE..." >&2; return 2; }; t=${'$'}(date +%s); for f in "${'$'}@"; do [ -e "${'$'}f" ] || { echo "lp${'$'}m: ${'$'}f: No such file or directory" >&2; continue; }; case ${'$'}f in /*) p=${'$'}f ;; *) p=${'$'}PWD/${'$'}f ;; esac; printf '\033]1337;LeuwiPanjang=%s;%s;file://%s%s\a' "${'$'}m" "${'$'}t" "${'$'}{HOSTNAME:-${'$'}{HOST:-}}" "${'$'}{p//\%/%25}"; done; }
        |lpget() { __leuwipanjang_req get "${'$'}@"; }
        |lpview() { __leuwipanjang_req view "${'$'}@"; }
        |""".trimMargin()

    /** Lines for ~/.bashrc. */
    val BASH_HOOK = COMMON + """
        |case ";${'$'}{PROMPT_COMMAND:-};" in *";__leuwipanjang_osc7;"*) ;; *) PROMPT_COMMAND="__leuwipanjang_osc7${'$'}{PROMPT_COMMAND:+;${'$'}PROMPT_COMMAND}" ;; esac
        |""".trimMargin()

    /** Lines for ~/.zshrc. */
    val ZSH_HOOK = COMMON + """
        |autoload -Uz add-zsh-hook && add-zsh-hook precmd __leuwipanjang_osc7
        |""".trimMargin()

    /**
     * Prints home, shell and whether the hook is installed, then looks for the interactive
     * shell of this same connection: the exec channel shares the connection, so it has the
     * same SSH_CONNECTION as the shell. Of that shell's terminal it reads the folder of the
     * foreground program (the shell itself at a prompt). Needs Linux /proc; elsewhere the
     * cwd line is just missing.
     */
    private val PROBE_SCRIPT = """
        printf 'home=%s\n' "${'$'}HOME"
        printf 'shell=%s\n' "${'$'}{SHELL##*/}"
        if grep -qF '$HOOK_MARKER' "${'$'}HOME/.bashrc" 2>/dev/null; then echo hook=1; else echo hook=0; fi
        c=${'$'}SSH_CONNECTION
        [ -n "${'$'}c" ] && [ -r /proc/self/environ ] || exit 0
        for p in /proc/[0-9]*; do
          [ -O "${'$'}p" ] && [ "${'$'}{p#/proc/}" != "${'$'}${'$'}" ] || continue
          case ${'$'}(readlink "${'$'}p/fd/0" 2>/dev/null) in /dev/pts/*|/dev/tty*) ;; *) continue ;; esac
          tr '\0' '\n' < "${'$'}p/environ" 2>/dev/null | grep -qxF "SSH_CONNECTION=${'$'}c" || continue
          fg=${'$'}(sed 's/^.*) //' "${'$'}p/stat" 2>/dev/null | cut -d' ' -f6)
          d=${'$'}(readlink "/proc/${'$'}fg/cwd" 2>/dev/null) || d=${'$'}(readlink "${'$'}p/cwd" 2>/dev/null) || continue
          printf 'cwd=%s\n' "${'$'}d"
          exit 0
        done
    """.trimIndent()

    /** Blocks: call off the main thread. */
    fun probe(session: SshManager): Probe {
        val fields = try {
            session.exec("sh -s", PROBE_SCRIPT.toByteArray()).output.lineSequence()
                .mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 } }
                .associate { (k, v) -> k to v }
        } catch (e: Exception) {
            emptyMap()
        }
        val home = fields["home"].orEmpty()
        val shell = fields["shell"].orEmpty()
        val hook = fields["hook"] == "1"
        val reported = session.cwd.dir
        val process = fields["cwd"]?.takeIf { it.startsWith("/") }
        return when {
            reported != null -> Probe(reported, Source.PROMPT, shell, hook)
            process != null -> Probe(process, Source.PROCESS, shell, hook)
            else -> Probe(home.ifEmpty { "~" }, Source.HOME, shell, hook)
        }
    }

    /**
     * Appends [BASH_HOOK] to ~/.bashrc unless it is already there. Returns null on success,
     * else the server's error. Blocks: call off the main thread.
     */
    fun installBashHook(session: SshManager): String? {
        val command = "grep -qF '$HOOK_MARKER' ~/.bashrc 2>/dev/null || " +
            "{ [ ! -s ~/.bashrc ] || [ -z \"$(tail -c 1 ~/.bashrc)\" ] || echo; echo; cat; } >> ~/.bashrc"
        return try {
            val result = session.exec(command, BASH_HOOK.toByteArray())
            if (result.exitStatus == 0) null else result.error.trim().ifEmpty { "exit ${result.exitStatus}" }
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
    }
}
