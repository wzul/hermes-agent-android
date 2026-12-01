package com.wanzul.hermesagent

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.wanzul.hermesagent.databinding.ActivityPanelBinding
import kotlinx.coroutines.launch

/**
 * Read-only surface for the webapp's secondary panes (Kanban, Capabilities).
 * Each chip is one CLI subcommand; the output is shown verbatim, so nothing is
 * invented when a command has no data.
 */
class PanelActivity : AppCompatActivity() {

    private lateinit var b: ActivityPanelBinding
    private lateinit var labels: Array<String>
    private lateinit var commands: Array<String>
    private lateinit var promptLabels: Array<String>
    private lateinit var promptTemplates: Array<String>
    private var selected = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityPanelBinding.inflate(layoutInflater)
        setContentView(b.root)

        labels = intent.getStringArrayExtra(EXTRA_LABELS) ?: arrayOf()
        commands = intent.getStringArrayExtra(EXTRA_COMMANDS) ?: arrayOf()
        promptLabels = intent.getStringArrayExtra(EXTRA_PROMPT_LABELS) ?: arrayOf()
        promptTemplates = intent.getStringArrayExtra(EXTRA_PROMPT_COMMANDS) ?: arrayOf()
        b.panelToolbar.title = intent.getStringExtra(EXTRA_TITLE) ?: "Hermes"
        b.panelToolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
        b.panelToolbar.setNavigationOnClickListener { finish() }

        buildChips()
        if (commands.isNotEmpty()) run(0)
    }

    private fun buildChips() {
        b.chips.removeAllViews()
        labels.forEachIndexed { index, label ->
            val chip = TextView(this).apply {
                text = label
                textSize = 12f
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setTextColor(getColor(if (index == selected) R.color.gold else R.color.muted))
                setTypeface(typeface, if (index == selected) Typeface.BOLD else Typeface.NORMAL)
                setOnClickListener { run(index) }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = dp(14)
            b.chips.addView(chip, lp)
        }
        promptLabels.forEachIndexed { index, label ->
            val chip = TextView(this).apply {
                text = "+ $label"
                textSize = 12f
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setTextColor(getColor(R.color.gold))
                setOnClickListener { prompt(promptTemplates.getOrNull(index) ?: return@setOnClickListener) }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = dp(14)
            b.chips.addView(chip, lp)
        }
    }

    /** A template with %s (one field) or %s and %s2 (id + text). */
    private fun prompt(template: String) {
        val two = template.contains("%s2")
        val first = android.widget.EditText(this).apply {
            hint = if (two) "task id" else "value"
            setSingleLine(true)
        }
        val second = android.widget.EditText(this).apply { hint = "text" }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(first)
            if (two) addView(second)
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(template)
            .setView(box)
            .setPositiveButton("Run") { _, _ ->
                val a = first.text?.toString()?.trim().orEmpty()
                val bText = second.text?.toString()?.trim().orEmpty()
                if (a.isBlank() || (two && bText.isBlank())) return@setPositiveButton
                val command = template
                    .replace("%s2", com.wanzul.hermesagent.SshClient.q(bText))
                    .replace("%s", com.wanzul.hermesagent.SshClient.q(a))
                execute(command)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun execute(command: String) {
        b.panelProgress.visibility = View.VISIBLE
        b.panelStatus.text = "$ hermes $command"
        lifecycleScope.launch {
            val (ok, text) = AgentController.runPanel(command)
            b.panelProgress.visibility = View.GONE
            b.panelText.text = text
            b.panelStatus.text = if (ok) "$ hermes $command" else "$ hermes $command  (failed)"
        }
    }

    private fun run(index: Int) {
        selected = index
        buildChips()
        val command = commands.getOrNull(index) ?: return
        b.panelProgress.visibility = View.VISIBLE
        b.panelText.text = ""
        b.panelStatus.text = "$ ${Prefs.config.user}@${Prefs.config.host}: hermes $command"
        lifecycleScope.launch {
            val (ok, text) = AgentController.runPanel(command)
            b.panelProgress.visibility = View.GONE
            b.panelText.text = text
            b.panelStatus.text = if (ok) {
                "$ hermes $command"
            } else {
                "$ hermes $command  (failed)"
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val EXTRA_TITLE = "panel_title"
        private const val EXTRA_LABELS = "panel_labels"
        private const val EXTRA_COMMANDS = "panel_commands"
        private const val EXTRA_PROMPT_LABELS = "panel_prompt_labels"
        private const val EXTRA_PROMPT_COMMANDS = "panel_prompt_commands"

        fun intent(
            ctx: Context,
            title: String,
            labels: List<String>,
            commands: List<String>,
            promptLabels: List<String> = emptyList(),
            promptCommands: List<String> = emptyList()
        ): Intent = Intent(ctx, PanelActivity::class.java)
            .putExtra(EXTRA_TITLE, title)
            .putExtra(EXTRA_LABELS, labels.toTypedArray())
            .putExtra(EXTRA_COMMANDS, commands.toTypedArray())
            .putExtra(EXTRA_PROMPT_LABELS, promptLabels.toTypedArray())
            .putExtra(EXTRA_PROMPT_COMMANDS, promptCommands.toTypedArray())
    }
}