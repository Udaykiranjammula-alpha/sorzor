package com.uday.phoneai.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.uday.phoneai.R

data class ChatEntry(
    val isUser: Boolean,
    val text: String,
    val timeLabel: String
)

class ChatAdapter : RecyclerView.Adapter<ChatAdapter.Holder>() {
    private val items = mutableListOf<ChatEntry>()

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val meta: TextView = view.findViewById(R.id.tvMeta)
        val body: TextView = view.findViewById(R.id.tvBody)
    }

    override fun getItemViewType(position: Int): Int = if (items[position].isUser) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val layout = if (viewType == 1) R.layout.item_chat_user else R.layout.item_chat_ai
        return Holder(LayoutInflater.from(parent.context).inflate(layout, parent, false))
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.meta.text = if (item.isUser) "YOU • ${item.timeLabel}" else "SORZOR • ${item.timeLabel}"
        holder.body.text = item.text
    }

    override fun getItemCount(): Int = items.size

    fun add(entry: ChatEntry) {
        items.add(entry)
        notifyItemInserted(items.lastIndex)
    }

    fun resetWith(entries: List<ChatEntry>) {
        items.clear()
        items.addAll(entries)
        notifyDataSetChanged()
    }
}
