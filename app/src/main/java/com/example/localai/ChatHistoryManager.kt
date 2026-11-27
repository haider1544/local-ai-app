package com.example.localai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class SavedMessage(
    val text: String,
    val isUser: Boolean,
    val imagePath: String? = null
)

data class ChatSession(
    val id: String,
    val title: String,
    val messages: MutableList<SavedMessage> = mutableListOf()
)

class ChatHistoryManager(context: Context) {
    private val historyDir = File(context.filesDir, "chat_history").apply {
        if (!exists()) mkdirs()
    }

    fun saveSession(session: ChatSession) {
        val file = File(historyDir, "${session.id}.json")
        val root = JSONObject().apply {
            put("id", session.id)
            put("title", session.title)
            val arr = JSONArray()
            for (msg in session.messages) {
                arr.put(JSONObject().apply {
                    put("text", msg.text)
                    put("isUser", msg.isUser)
                    put("imagePath", msg.imagePath ?: JSONObject.NULL)
                })
            }
            put("messages", arr)
        }
        file.writeText(root.toString(), Charsets.UTF_8)
    }

    fun loadAllSessions(): List<ChatSession> {
        val files = historyDir.listFiles { f -> f.extension == "json" }
            ?.sortedByDescending { it.lastModified() }
            ?: return emptyList()

        return files.mapNotNull { file ->
            try {
                val obj = JSONObject(file.readText(Charsets.UTF_8))
                val id = obj.optString("id", file.nameWithoutExtension)
                val title = obj.optString("title", "محادثة بدون عنوان")
                val messages = mutableListOf<SavedMessage>()
                val arr = obj.optJSONArray("messages") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val m = arr.getJSONObject(i)
                    messages.add(
                        SavedMessage(
                            text = m.optString("text", ""),
                            isUser = m.optBoolean("isUser", true),
                            imagePath = if (m.isNull("imagePath")) null else m.optString("imagePath")
                        )
                    )
                }
                ChatSession(id = id, title = title, messages = messages)
            } catch (_: Exception) {
                null
            }
        }
    }

    fun deleteSession(sessionId: String) {
        File(historyDir, "$sessionId.json").delete()
    }
}
