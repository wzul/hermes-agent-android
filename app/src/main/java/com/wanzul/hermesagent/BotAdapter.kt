package com.wanzul.hermesagent

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.core.content.ContextCompat
import com.wanzul.hermesagent.databinding.ItemBotBinding

/** The webapp's BOTS tab: one row per Hermes profile. */
class BotAdapter(
    private val onClick: (ProfileInfo) -> Unit
) : ListAdapter<ProfileInfo, BotAdapter.VH>(DIFF) {

    class VH(val b: ItemBotBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemBotBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val p = getItem(position)
        holder.b.name.text = p.name
        holder.b.model.text = p.model
        holder.b.dot.setTextColor(
            ContextCompat.getColor(
                holder.b.root.context,
                if (p.running) R.color.green else R.color.muted
            )
        )
        holder.b.root.setOnClickListener { onClick(p) }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<ProfileInfo>() {
            override fun areItemsTheSame(a: ProfileInfo, b: ProfileInfo) = a.name == b.name
            override fun areContentsTheSame(a: ProfileInfo, b: ProfileInfo) = a == b
        }
    }
}
