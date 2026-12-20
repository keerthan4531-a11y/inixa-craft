package com.skyfall.agent.ui

import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.skyfall.agent.R
import com.skyfall.agent.agent.ChatItem
import com.skyfall.agent.databinding.ItemMessageBinding

/**
 * Chat + activity feed in one list: user tasks, streamed agent text,
 * per-line execution logs, errors and system notes.
 */
class ChatAdapter : ListAdapter<ChatItem, ChatAdapter.VH>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemMessageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(getItem(position))
    }

    class VH(private val binding: ItemMessageBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: ChatItem) {
            val ctx = binding.root.context
            binding.msgBubble.text = when (item.kind) {
                ChatItem.Kind.USER -> item.text
                ChatItem.Kind.AGENT -> item.text
                ChatItem.Kind.LOG -> item.text
                ChatItem.Kind.ERROR -> item.text
                ChatItem.Kind.SYSTEM -> item.text
            }

            // Alignment: my words right, everything else left.
            binding.root.gravity =
                if (item.kind == ChatItem.Kind.USER) Gravity.END else Gravity.START

            val (bg, color, size, typeface) = when (item.kind) {
                ChatItem.Kind.USER ->
                    Quad(R.drawable.bg_bubble_user, R.color.white, 15f, android.graphics.Typeface.NORMAL)
                ChatItem.Kind.AGENT ->
                    Quad(R.drawable.bg_bubble_agent, R.color.text, 15f, android.graphics.Typeface.NORMAL)
                ChatItem.Kind.LOG ->
                    Quad(R.drawable.bg_chip, R.color.muted, 12f, android.graphics.Typeface.MONOSPACE)
                ChatItem.Kind.ERROR ->
                    Quad(R.drawable.bg_chip, R.color.err, 13f, android.graphics.Typeface.NORMAL)
                ChatItem.Kind.SYSTEM ->
                    Quad(R.drawable.bg_chip, R.color.ok, 13f, android.graphics.Typeface.ITALIC)
            }

            binding.msgBubble.setBackgroundResource(bg)
            binding.msgBubble.setTextColor(ContextCompat.getColor(ctx, color))
            binding.msgBubble.textSize = size
            binding.msgBubble.typeface = when (item.kind) {
                ChatItem.Kind.LOG -> android.graphics.Typeface.MONOSPACE
                ChatItem.Kind.SYSTEM ->
                    android.graphics.Typeface.create(
                        android.graphics.Typeface.DEFAULT, android.graphics.Typeface.ITALIC
                    )
                else -> android.graphics.Typeface.DEFAULT
            }
            binding.msgBubble.alpha = if (item.kind == ChatItem.Kind.LOG) 0.9f else 1f
        }

        private data class Quad(val bg: Int, val color: Int, val size: Float, val style: Int)
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<ChatItem>() {
            override fun areItemsTheSame(a: ChatItem, b: ChatItem) = a.id == b.id
            override fun areContentsTheSame(a: ChatItem, b: ChatItem) = a == b
        }
    }
}
