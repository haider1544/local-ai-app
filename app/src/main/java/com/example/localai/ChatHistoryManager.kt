package com.example.localai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class SavedMessage(val text: String, val isUser: Boolean, val imagePath: String? = null, val stats: String = "")
data class ChatSession(val id: String, val title: String, val messages: MutableList<SavedMessage> = mutableListOf())

class ChatHistoryManager(context: Context) {
    private val historyDir = File(context.filesDir, "chat_history").apply { if (!exists()) mkdirs() }

    fun saveSession(session: ChatSession) {
        val root = JSONObject().apply {
            put("id", session.id)
            put("title", session.title)
            val arr = JSONArray()
            for (msg in session.messages) {
                arr.put(JSONObject().apply {
                    put("text", msg.text)
                    put("isUser", msg.isUser)
                    put("imagePath", msg.imagePath ?: JSONObject.NULL)
                    put("stats", msg.stats)
                })
            }
            put("messages", arr)
        }
        File(historyDir, "${session.id}.json").writeText(root.toString(), Charsets.UTF_8)
    }

    fun loadAllSessions(): List<ChatSession> {
        val files = historyDir.listFiles { f -> f.extension == "json" }?.sortedByDescending { it.lastModified() } ?: return emptyList()
        return files.mapNotNull { file ->
            runCatching {
                val obj = JSONObject(file.readText(Charsets.UTF_8))
                val arr = obj.optJSONArray("messages") ?: JSONArray()
                val msgs = mutableListOf<SavedMessage>()
                for (i in 0 until arr.length()) {
                    val m = arr.getJSONObject(i)
                    msgs.add(SavedMessage(m.optString("text", ""), m.optBoolean("isUser", true), if (m.isNull("imagePath")) null else m.optString("imagePath"), m.optString("stats", "")))
                }
                ChatSession(obj.optString("id", file.nameWithoutExtension), obj.optString("title", "محادثة جديدة"), msgs)
            }.getOrNull()
        }
    }

    fun deleteSession(sessionId: String) { File(historyDir, "$sessionId.json").delete() }
}
