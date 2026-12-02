package com.cogopro.v2.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.cogopro.v2.databinding.ItemChatMessageBinding

class ChatAdapter : ListAdapter<ChatMessage, ChatAdapter.MessageViewHolder>(DiffCallback) {

    private var lastAnimatedPosition = -1

    companion object {
        private const val PAYLOAD_TEXT_UPDATE = "payload_text_update"

        private val DiffCallback = object : DiffUtil.ItemCallback<ChatMessage>() {
            override fun areItemsTheSame(oldItem: ChatMessage, newItem: ChatMessage): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: ChatMessage, newItem: ChatMessage): Boolean =
                oldItem == newItem

            override fun getChangePayload(oldItem: ChatMessage, newItem: ChatMessage): Any? {
                return if (oldItem.isUser == newItem.isUser &&
                    oldItem.imagePath == newItem.imagePath &&
                    oldItem.badgeText == newItem.badgeText &&
                    oldItem.metaText == newItem.metaText
                ) {
                    PAYLOAD_TEXT_UPDATE
                } else null
            }
        }
    }

    fun resetAnimations() {
        lastAnimatedPosition = -1
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MessageViewHolder {
        val binding = ItemChatMessageBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return MessageViewHolder(binding)
    }

    override fun onBindViewHolder(holder: MessageViewHolder, position: Int) {
        holder.bind(getItem(position))
        if (position > lastAnimatedPosition) {
            lastAnimatedPosition = position
            holder.itemView.alpha = 0f
            holder.itemView.translationY = 26f
            holder.itemView.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(240L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    override fun onBindViewHolder(holder: MessageViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_TEXT_UPDATE)) {
            holder.updateTextOnly(getItem(position))
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    class MessageViewHolder(private val binding: ItemChatMessageBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ChatMessage) {
            if (item.isUser) {
                binding.userCard.visibility = View.VISIBLE
                binding.aiContainer.visibility = View.GONE
                binding.userText.text = item.text
                if (!item.imagePath.isNullOrBlank()) {
                    binding.userImageBadge.visibility = View.VISIBLE
                } else {
                    binding.userImageBadge.visibility = View.GONE
                }
            } else {
                binding.userCard.visibility = View.GONE
                binding.aiContainer.visibility = View.VISIBLE

                if (!item.badgeText.isNullOrBlank()) {
                    binding.aiSourceBadge.visibility = View.VISIBLE
                    binding.aiSourceBadge.text = item.badgeText
                } else {
                    binding.aiSourceBadge.visibility = View.GONE
                }

                binding.aiNoteText.text = MarkdownNoteRenderer.render(item.text)

                if (!item.metaText.isNullOrBlank()) {
                    binding.aiFooterRow.visibility = View.VISIBLE
                    binding.aiMetaText.text = item.metaText
                    binding.copyResponseBtn.text = "Copy"
                    binding.copyResponseBtn.setOnClickListener { view ->
                        view.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80L).withEndAction {
                            view.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                        }.start()
                        val ctx = view.context
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("CogoPro Response", item.text))
                        binding.copyResponseBtn.text = "Copied ✓"
                        Toast.makeText(ctx, "Response copied", Toast.LENGTH_SHORT).show()
                        view.postDelayed({ binding.copyResponseBtn.text = "Copy" }, 1500L)
                    }
                } else {
                    binding.aiFooterRow.visibility = View.GONE
                }
            }
        }

        fun updateTextOnly(item: ChatMessage) {
            if (item.isUser) {
                binding.userText.text = item.text
            } else {
                binding.aiNoteText.text = MarkdownNoteRenderer.render(item.text)
            }
        }
    }
}
