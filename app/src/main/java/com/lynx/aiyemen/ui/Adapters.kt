package com.lynx.aiyemen.ui

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RemoteViews
import androidx.recyclerview.widget.RecyclerView
import com.lynx.aiyemen.MainActivity
import com.lynx.aiyemen.R
import com.lynx.aiyemen.databinding.ItemChatMessageBinding
import com.lynx.aiyemen.databinding.ItemHfModelBinding
import com.lynx.aiyemen.model.ChatMessage
import com.lynx.aiyemen.model.HfModelInfo

class AiYemenWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_ai_yemen)
            val intent = Intent(context, MainActivity::class.java)
            val pi = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(R.id.widgetRoot, pi)
            appWidgetManager.updateAppWidget(id, views)
        }
    }
}

class ChatAdapter(
    private val items: List<ChatMessage>,
    private val onCopy: (ChatMessage) -> Unit,
    private val onSpeak: (ChatMessage) -> Unit,
    private val onRegenerate: (ChatMessage) -> Unit,
    private val onPreviewHtml: (ChatMessage) -> Unit
) : RecyclerView.Adapter<ChatAdapter.VH>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemChatMessageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])
    override fun getItemCount(): Int = items.size

    inner class VH(private val b: ItemChatMessageBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(m: ChatMessage) {
            b.tvSenderLabel.text = m.sender
            b.tvMessageBody.text = formatMarkdown(m.text)
            b.tvMessageMeta.text = m.meta
            b.bubbleContainer.setBackgroundResource(if (m.isUser) R.drawable.bg_bubble_user else R.drawable.bg_bubble_ai)
            (b.root as LinearLayout).gravity = if (m.isUser) Gravity.END else Gravity.START
            b.layoutMsgActions.visibility = if (!m.isUser && m.text.isNotBlank()) View.VISIBLE else View.GONE
            b.btnMsgCopy.setOnClickListener { onCopy(m) }
            b.btnMsgSpeak.setOnClickListener { onSpeak(m) }
            b.btnMsgRegenerate.setOnClickListener { onRegenerate(m) }
            val hasHtml = m.text.contains("<html", true) || m.text.contains("<div", true) || m.text.contains("<body", true)
            b.btnMsgPreviewHtml.visibility = if (hasHtml) View.VISIBLE else View.GONE
            b.btnMsgPreviewHtml.setOnClickListener { onPreviewHtml(m) }
        }

        private fun formatMarkdown(raw: String): CharSequence {
            val ssb = android.text.SpannableStringBuilder(raw)
            val boldRegex = Regex("\\*\\*(.+?)\\*\\*")
            val matches = boldRegex.findAll(raw).toList().reversed()
            for (match in matches) {
                val inner = match.groupValues[1]
                ssb.replace(match.range.first, match.range.last + 1, inner)
                ssb.setSpan(
                    android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                    match.range.first,
                    match.range.first + inner.length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            return ssb
        }
    }
}

class HubModelAdapter(
    private val onUseModel: (HfModelInfo) -> Unit
) : RecyclerView.Adapter<HubModelAdapter.VH>() {

    private val items = mutableListOf<HfModelInfo>()

    fun submit(list: List<HfModelInfo>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemHfModelBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])
    override fun getItemCount(): Int = items.size

    inner class VH(private val b: ItemHfModelBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(m: HfModelInfo) {
            b.tvModelId.text = m.id
            b.tvModelTask.text = m.task
            b.tvModelStats.text = "⬇ ${m.downloads}   ❤️ ${m.likes}"
            b.btnUseModel.setOnClickListener { onUseModel(m) }
        }
    }
}
