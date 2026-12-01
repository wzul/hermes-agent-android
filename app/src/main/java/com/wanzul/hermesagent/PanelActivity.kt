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
    private var selected = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityPanelBinding.inflate(layoutInflater)
        setContentView(b.root)

        labels = intent.getStringArrayExtra(EXTRA_LABELS) ?: arrayOf()
        commands = intent.getStringArrayExtra(EXTRA_COMMANDS) ?: arrayOf()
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

        fun intent(
            ctx: Context,
            title: String,
            labels: List<String>,
            commands: List<String>
        ): Intent = Intent(ctx, PanelActivity::class.java)
            .putExtra(EXTRA_TITLE, title)
            .putExtra(EXTRA_LABELS, labels.toTypedArray())
            .putExtra(EXTRA_COMMANDS, commands.toTypedArray())
    }
}
