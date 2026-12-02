package com.wanzul.hermesagent

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.wanzul.hermesagent.databinding.ItemMsgAgentBinding
import com.wanzul.hermesagent.databinding.ItemMsgApprovalBinding
import com.wanzul.hermesagent.databinding.ItemMsgNoteBinding
import com.wanzul.hermesagent.databinding.ItemMsgRuleBinding
import com.wanzul.hermesagent.databinding.ItemMsgToolBinding
import com.wanzul.hermesagent.databinding.ItemMsgUserBinding
import io.noties.markwon.Markwon

class ChatAdapter(
    private val onApproval: (UiMsg, String) -> Unit,
    private val onLongPress: (UiMsg) -> Unit = {},
    private val onTap: (UiMsg) -> Unit = {}
) : ListAdapter<UiMsg, RecyclerView.ViewHolder>(DIFF) {

    override fun getItemViewType(position: Int): Int = getItem(position).kind.ordinal

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (MsgKind.entries[viewType]) {
            MsgKind.USER -> UserVH(ItemMsgUserBinding.inflate(inflater, parent, false))
            MsgKind.AGENT -> AgentVH(ItemMsgAgentBinding.inflate(inflater, parent, false), parent)
            MsgKind.TOOL -> ToolVH(ItemMsgToolBinding.inflate(inflater, parent, false))
            MsgKind.NOTE -> NoteVH(ItemMsgNoteBinding.inflate(inflater, parent, false))
            MsgKind.APPROVAL -> ApprovalVH(ItemMsgApprovalBinding.inflate(inflater, parent, false))
            MsgKind.RULE -> RuleVH(ItemMsgRuleBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is UserVH -> {
                holder.bind(getItem(position))
                holder.b.root.setOnClickListener { onTap(getItem(position)) }
                holder.b.root.setOnLongClickListener { onLongPress(getItem(position)); true }
            }
            is AgentVH -> {
                holder.bind(getItem(position))
                holder.b.text.setOnLongClickListener { onLongPress(getItem(position)); true }
            }
            is ToolVH -> holder.bind(getItem(position))
            is NoteVH -> holder.bind(getItem(position))
            is ApprovalVH -> holder.bind(getItem(position), onApproval)
            is RuleVH -> holder.b.label.text = getItem(position).text
        }
    }

    class UserVH(val b: ItemMsgUserBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(m: UiMsg) {
            b.text.text = when (m.state) {
                1 -> m.text + "\n\n⏳ waiting for network…"
                2 -> m.text + "\n\n⚠ not sent — tap to retry"
                else -> m.text
            }
        }
    }

    class AgentVH(val b: ItemMsgAgentBinding, parent: ViewGroup) : RecyclerView.ViewHolder(b.root) {
        private val markwon = Markwon.builder(parent.context).build()

        fun bind(m: UiMsg) {
            if (m.streaming || m.text.length > 20_000) {
                b.text.text = if (m.streaming) m.text + " ▍" else m.text
            } else {
                runCatching { markwon.setMarkdown(b.text, m.text) }
                    .onFailure { b.text.text = m.text }
            }
        }
    }

    class ToolVH(val b: ItemMsgToolBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(m: UiMsg) {
            val ctx = b.root.context
            b.toolName.text = m.tool
            b.toolPreview.text = m.preview.ifBlank {
                when (m.state) {
                    0 -> "running…"
                    2 -> "failed"
                    else -> "done"
                }
            }
            b.toolPreview.visibility = if (b.toolPreview.text.isBlank()) View.GONE else View.VISIBLE
            b.toolIcon.text = when (m.state) {
                0 -> "●"
                2 -> "✕"
                else -> "✓"
            }
            b.toolIcon.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    when (m.state) {
                        0 -> R.color.gold
                        2 -> R.color.red
                        else -> R.color.green
                    }
                )
            )
        }
    }

    class RuleVH(val b: ItemMsgRuleBinding) : RecyclerView.ViewHolder(b.root)

    class NoteVH(val b: ItemMsgNoteBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(m: UiMsg) {
            b.text.text = m.text
            b.text.setTextColor(ContextCompat.getColor(b.root.context, R.color.muted))
        }
    }

    class ApprovalVH(val b: ItemMsgApprovalBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(m: UiMsg, onApproval: (UiMsg, String) -> Unit) {
            b.text.text = m.text
            b.buttons.removeAllViews()
            if (m.choices.isEmpty() || m.state != 0) {
                b.text.append(if (m.state == 0) "" else "\n\n(answered)")
                return
            }
            for (choice in m.choices) {
                val label = when (choice) {
                    "once" -> "Allow once"
                    "session" -> "Allow session"
                    "always" -> "Always"
                    "deny" -> "Deny"
                    else -> choice
                }
                val btn = Button(b.root.context).apply {
                    text = label
                    isAllCaps = false
                    textSize = 12f
                    setOnClickListener { onApproval(m, choice) }
                }
                val lp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                lp.marginEnd = 6
                b.buttons.addView(btn, lp)
            }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<UiMsg>() {
            override fun areItemsTheSame(a: UiMsg, b: UiMsg) = a.key == b.key
            override fun areContentsTheSame(a: UiMsg, b: UiMsg) =
                a.text == b.text && a.state == b.state && a.streaming == b.streaming &&
                    a.preview == b.preview && a.choices == b.choices
        }
    }
}