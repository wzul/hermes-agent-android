package com.wanzul.hermesagent

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.wanzul.hermesagent.databinding.ItemSessionBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SessionAdapter(
    private val onClick: (SessionInfo) -> Unit
) : ListAdapter<SessionInfo, SessionAdapter.VH>(DIFF) {

    class VH(val b: ItemSessionBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemSessionBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val s = getItem(position)
        holder.b.title.text = s.title
        val whenText = if (s.lastActive > 0) {
            SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()).format(Date((s.lastActive * 1000).toLong()))
        } else ""
        holder.b.subtitle.text = listOf(s.subtitle, whenText).filter { it.isNotBlank() }.joinToString(" · ")
        holder.b.root.setOnClickListener { onClick(s) }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<SessionInfo>() {
            override fun areItemsTheSame(a: SessionInfo, b: SessionInfo) = a.id == b.id
            override fun areContentsTheSame(a: SessionInfo, b: SessionInfo) =
                a.title == b.title && a.subtitle == b.subtitle
        }
    }
}
