package com.wanzul.hermesagent

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.wanzul.hermesagent.databinding.ItemSessionBinding

/**
 * The sidebar mirrors the desktop/webapp list: folder headers (the session's
 * workspace) with its sessions underneath, newest first.
 */
class SessionAdapter(
    private val onClick: (SessionInfo) -> Unit,
    private val onLongClick: (SessionInfo) -> Unit = {}
) : ListAdapter<SideRow, RecyclerView.ViewHolder>(DIFF) {

    class FolderVH(val text: TextView) : RecyclerView.ViewHolder(text)
    class RowVH(val b: ItemSessionBinding) : RecyclerView.ViewHolder(b.root)

    override fun getItemViewType(position: Int): Int =
        if (getItem(position) is SideRow.Header) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 0) {
            FolderVH(inflater.inflate(R.layout.item_session_folder, parent, false) as TextView)
        } else {
            RowVH(ItemSessionBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is SideRow.Header -> (holder as FolderVH).text.text = row.title
            is SideRow.Session -> {
                val h = holder as RowVH
                h.b.title.text = row.info.title
                h.b.subtitle.text = row.info.preview.ifBlank { row.info.subtitle }
                h.b.root.setOnClickListener { onClick(row.info) }
                h.b.root.setOnLongClickListener { onLongClick(row.info); true }
            }
        }
    }

    companion object {
        fun build(sessions: List<SessionInfo>): List<SideRow> {
            val out = ArrayList<SideRow>()
            var current: String? = null
            for (s in sessions) {
                val group = s.group.ifBlank { "Sessions" }.uppercase()
                if (group != current) {
                    current = group
                    out.add(SideRow.Header(group))
                }
                out.add(SideRow.Session(s))
            }
            return out
        }

        private val DIFF = object : DiffUtil.ItemCallback<SideRow>() {
            override fun areItemsTheSame(a: SideRow, b: SideRow): Boolean = when {
                a is SideRow.Header && b is SideRow.Header -> a.title == b.title
                a is SideRow.Session && b is SideRow.Session -> a.info.id == b.info.id
                else -> false
            }

            override fun areContentsTheSame(a: SideRow, b: SideRow): Boolean = a == b
        }
    }
}