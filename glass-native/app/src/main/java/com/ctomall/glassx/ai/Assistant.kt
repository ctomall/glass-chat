package com.ctomall.glassx.ai

import com.ctomall.glassx.data.Message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Summary / quick replies / translation for the AI panel.
 *
 * Without an endpoint it falls back to deterministic local rules so the panel
 * always does something useful; translation needs a real model.
 */
class Assistant(prefs: Map<String, Any?>) {
    val base = (prefs["ai_base"] as? String)?.trim()?.trimEnd('/').orEmpty()
    private val key = prefs["ai_key"] as? String ?: ""
    private val model = prefs["ai_model"] as? String ?: "gpt-4o-mini"
    val configured: Boolean get() = base.isNotBlank()
    val engine: String get() = if (configured) model else "本地规则"

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    suspend fun summarize(messages: List<Message>): String {
        val recent = messages.takeLast(30)
        if (recent.size < 6) return "这段对话只有 ${recent.size} 条消息，直接看一遍更快。"
        if (!configured) return withContext(Dispatchers.Default) { localSummary(recent) }
        val transcript = recent.joinToString("\n") { "${if (it.fromMe) "我" else it.senderLabel}：${it.text}" }
        return complete("你是一个聊天记录摘要助手。用中文给出 3 到 5 条要点，每条不超过 25 个字，不要寒暄。", transcript)
    }

    suspend fun replies(messages: List<Message>): List<String> {
        val last = messages.lastOrNull { !it.fromMe }
        if (last == null) return listOf("收到 👍", "好的", "稍后回复你")
        if (!configured) return withContext(Dispatchers.Default) { localReplies(last.text) }
        val recent = messages.takeLast(12)
        val transcript = recent.joinToString("\n") { "${if (it.fromMe) "我" else it.senderLabel}：${it.text}" }
        val text = complete(
            "根据最后一条消息，替我写出 3 条可以直接发送的简短中文回复，每条不超过 20 个字，只输出回复，每行一条，不要编号和引号。",
            "$transcript\n\n需要回复的是最后一句：${last.text}",
        )
        return text.lines().map { it.replace(Regex("^\\s*(?:[-–•\\d.、)）:：\"“]+\\s*)"), "") }
            .map { it.trim().trim('"', '“', '”') }.filter { it.isNotBlank() }.take(4)
            .ifEmpty { localReplies(last.text) }
    }

    suspend fun translate(text: String): String {
        if (!configured) throw IOException("翻译需要先在设置里配置 AI 接口")
        return complete(
            "你是翻译助手。如果原文是中文就译成英文，否则译成简体中文。只输出译文。",
            text,
        )
    }

    @Throws(IOException::class)
    private fun complete(system: String, user: String): String {
        val body = JSONObject()
            .put("model", model)
            .put("temperature", 0.4)
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", user)),
            )
        val builder = Request.Builder().url("$base/chat/completions")
            .post(body.toString().toRequestBody(JSON))
        if (key.isNotBlank()) builder.header("Authorization", "Bearer $key")
        client.newCall(builder.build()).execute().use { response ->
            val text = response.body.string()
            if (!response.isSuccessful) throw IOException("接口返回 HTTP ${response.code}：${text.take(120)}")
            return JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        }
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        private fun terms(text: String): List<String> {
            val out = ArrayList<String>()
            val latin = Regex("[A-Za-z]{3,}").findAll(text.lowercase()).map { it.value }.toList()
            out.addAll(latin)
            for (run in Regex("[\\u4e00-\\u9fa5]+").findAll(text)) {
                val s = run.value
                if (s.length == 1) out.add(s) else for (i in 0 until s.length - 1) out.add(s.substring(i, i + 2))
            }
            return out
        }

        /** Extractive summary: the messages carrying the most repeated terms, in order. */
        fun localSummary(messages: List<Message>): String {
            val freq = HashMap<String, Int>()
            for (m in messages) for (t in terms(m.text)) freq[t] = (freq[t] ?: 0) + 1
            val picked = messages
                .filter { it.text.isNotBlank() }
                .map { m -> m to terms(m.text).sumOf { (freq[it] ?: 0) }.toDouble() / Math.sqrt(m.text.length.toDouble() + 4) }
                .sortedByDescending { it.second }
                .take(4)
                .map { it.first }
                .sortedBy { it.ts }
            return buildString {
                appendLine("共 ${messages.size} 条消息，${messages.count { !it.fromMe }} 条来自对方。要点：")
                for (m in picked) {
                    append("• ").append(if (m.fromMe) "我" else m.senderLabel).append("：")
                    appendLine(m.text.replace('\n', ' ').let { if (it.length > 40) it.take(40) + "…" else it })
                }
            }.trim()
        }

        fun localReplies(last: String?): List<String> {
            val text = last ?: return emptyList()
            return when {
                text.contains("谢谢") || text.contains("thank", true) -> listOf("不客气！", "应该的 😊", "有需要再找我")
                text.contains("几点") || text.contains("时间") -> listOf("我看下安排再告诉你", "稍后给你准确时间", "你说个时间，我配合")
                text.contains('?') || text.contains('？') -> listOf("可以的", "稍等，我确认一下", "你觉得呢？")
                text.contains("好的") || text.contains("ok", true) -> listOf("好的，那就这么定了 👌", "收到，保持联系")
                else -> listOf("收到 👍", "好的，我了解一下", "稍后回复你", "没问题")
            }
        }
    }
}
