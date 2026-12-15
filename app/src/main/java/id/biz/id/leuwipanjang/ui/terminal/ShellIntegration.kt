package id.biz.id.leuwipanjang.ui.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import id.biz.id.leuwipanjang.R
import id.biz.id.leuwipanjang.ssh.RemoteFolder
import id.biz.id.leuwipanjang.ssh.SshManager
import id.biz.id.leuwipanjang.ssh.SshSessionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The shell lines that report the current folder and add `lpget` / `lpview`: offered for
 * ~/.bashrc (added by the app if the user agrees), otherwise shown to copy by hand.
 */
class ShellIntegration(private val activity: AppCompatActivity, private val session: SshManager) {

    private val prefs = activity.getSharedPreferences(SshSessionService.PREFS, Context.MODE_PRIVATE)
    private val declinedKey = "osc7_hook_declined_${session.host.id}"

    /**
     * Before an upload: offers the lines once per host if the shell does not report its
     * folder yet (bash: offer to add them; zsh: show them). Then runs [then].
     */
    fun offerIfUseful(probe: RemoteFolder.Probe, then: () -> Unit) {
        val useful = probe.source != RemoteFolder.Source.PROMPT && !prefs.getBoolean(declinedKey, false)
        when {
            useful && probe.shell == "bash" && !probe.bashHookInstalled -> offer(then)
            useful && probe.shell == "zsh" -> hint(probe.shell, then)
            else -> then()
        }
    }

    /** From the menu: checks the server, then offers the lines or shows them (or says they are there). */
    fun showSetup() {
        activity.lifecycleScope.launch {
            val probe = withContext(Dispatchers.IO) { RemoteFolder.probe(session) }
            when {
                probe.shell == "bash" && probe.bashHookInstalled ->
                    AlertDialog.Builder(activity)
                        .setTitle(R.string.upload_hook_title)
                        .setMessage(R.string.shell_integration_installed)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                probe.shell == "bash" -> offer { }
                else -> hint(probe.shell) { }
            }
        }
    }

    /** Asks to add the lines to ~/.bashrc; "No" shows how to do it by hand instead. */
    private fun offer(then: () -> Unit) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.upload_hook_title)
            .setMessage(R.string.upload_hook_offer)
            .setPositiveButton(R.string.upload_hook_add) { _, _ ->
                activity.lifecycleScope.launch {
                    val error = withContext(Dispatchers.IO) { RemoteFolder.installBashHook(session) }
                    val message = if (error == null) activity.getString(R.string.upload_hook_added)
                    else activity.getString(R.string.upload_hook_failed, error)
                    Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
                    then()
                }
            }
            .setNegativeButton(R.string.upload_hook_no) { _, _ -> hint("bash", then) }
            .setOnCancelListener { then() }
            .show()
    }

    /** Shows the lines to add to the shell's startup file, with a Copy button. */
    private fun hint(shell: String, then: () -> Unit) {
        prefs.edit { putBoolean(declinedKey, true) }
        val isZsh = shell == "zsh"
        val snippet = if (isZsh) RemoteFolder.ZSH_HOOK else RemoteFolder.BASH_HOOK
        val file = if (isZsh) "~/.zshrc" else "~/.bashrc"
        val pad = dp(24)
        val intro = TextView(activity).apply {
            text = activity.getString(R.string.upload_hook_hint, file)
            setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
        }
        val code = TextView(activity).apply {
            text = snippet
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextIsSelectable(true)
            setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
            setBackgroundColor(ContextCompat.getColor(activity, R.color.surface_card))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8), pad, 0)
            addView(intro)
            addView(code, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.upload_hook_title)
            .setView(ScrollView(activity).apply { addView(content) })
            .setPositiveButton(R.string.upload_continue) { _, _ -> then() }
            .setNeutralButton(R.string.terminal_copy) { _, _ ->
                activity.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("LeuwiPanjang shell integration", snippet))
                Toast.makeText(activity, R.string.terminal_selection_copied, Toast.LENGTH_SHORT).show()
                then()
            }
            .setOnCancelListener { then() }
            .show()
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
}
