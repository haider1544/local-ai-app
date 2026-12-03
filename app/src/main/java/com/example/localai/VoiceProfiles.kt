package com.example.localai

import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale

data class AiVoiceProfile(
    val id: String,
    val name: String,
    val group: String,
    val desc: String,
    val pitch: Float,
    val rate: Float,
    val preferFemale: Boolean
)

object VoiceCatalog {
    val allVoices = listOf(
        // Gemini Voices
        AiVoiceProfile("kore", "Kore", "Gemini", "دافئ وواضح ومتزن", 1.08f, 1.00f, true),
        AiVoiceProfile("aoede", "Aoede", "Gemini", "ناعم ومريح وهادئ", 1.16f, 0.94f, true),
        AiVoiceProfile("leda", "Leda", "Gemini", "شبابي وحيوي", 1.24f, 1.06f, true),
        AiVoiceProfile("zephyr", "Zephyr", "Gemini", "مشرق وسريع الإيقاع", 1.18f, 1.12f, true),
        AiVoiceProfile("puck", "Puck", "Gemini", "مرح وسريع البديهة", 1.05f, 1.08f, false),
        AiVoiceProfile("charon", "Charon", "Gemini", "عميق ورزين ووقور", 0.76f, 0.93f, false),
        AiVoiceProfile("fenrir", "Fenrir", "Gemini", "قوي وحماسي وواثق", 0.85f, 1.05f, false),
        AiVoiceProfile("orus", "Orus", "Gemini", "هادئ ورصين", 0.92f, 0.96f, false),
        // ChatGPT Voices
        AiVoiceProfile("sky", "Sky", "ChatGPT", "ودود ومنطلق وطبيعي", 1.14f, 1.03f, true),
        AiVoiceProfile("breeze", "Breeze", "ChatGPT", "خفيف وسلس في الحديث", 1.10f, 1.01f, true),
        AiVoiceProfile("juniper", "Juniper", "ChatGPT", "دافئ ومعبّر", 1.04f, 0.98f, true),
        AiVoiceProfile("maple", "Maple", "ChatGPT", "مشرق وواضح النبرة", 1.20f, 1.04f, true),
        AiVoiceProfile("sol", "Sol", "ChatGPT", "واثق ونشيط", 1.12f, 1.07f, true),
        AiVoiceProfile("cove", "Cove", "ChatGPT", "هادئ ومريح للأعصاب", 0.88f, 0.95f, false),
        AiVoiceProfile("ember", "Ember", "ChatGPT", "واثق ودافئ", 0.95f, 1.02f, false),
        AiVoiceProfile("arbor", "Arbor", "ChatGPT", "عميق جداً وفخم", 0.72f, 0.91f, false),
        AiVoiceProfile("spruce", "Spruce", "ChatGPT", "متزن وواضح", 0.83f, 0.98f, false),
        AiVoiceProfile("vale", "Vale", "ChatGPT", "ناعم وهادئ النبرة", 0.98f, 0.94f, false)
    )

    fun getSelectedId(ctx: Context): String =
        ctx.getSharedPreferences("ai_voice_prefs", Context.MODE_PRIVATE).getString("voice_id", "kore") ?: "kore"

    fun setSelectedId(ctx: Context, id: String) {
        ctx.getSharedPreferences("ai_voice_prefs", Context.MODE_PRIVATE).edit().putString("voice_id", id).apply()
    }

    fun getSelectedProfile(ctx: Context): AiVoiceProfile =
        allVoices.find { it.id == getSelectedId(ctx) } ?: allVoices.first()

    fun applyProfile(ctx: Context, tts: TextToSpeech?, override: AiVoiceProfile? = null) {
        if (tts == null) return
        val p = override ?: getSelectedProfile(ctx)
        runCatching {
            val arVoices = tts.voices?.filter { it.locale.language == "ar" }.orEmpty()
            if (arVoices.isNotEmpty()) {
                val chosen = if (p.preferFemale) {
                    arVoices.firstOrNull { it.name.contains("female", true) || it.name.contains("arc") || it.name.contains("arz") || it.name.contains("f0") }
                } else {
                    arVoices.firstOrNull { it.name.contains("male", true) || it.name.contains("are") || it.name.contains("arm") || it.name.contains("m0") }
                } ?: arVoices.first()
                tts.voice = chosen
            } else {
                tts.language = Locale("ar")
            }
            tts.setPitch(p.pitch)
            tts.setSpeechRate(p.rate)
        }
    }

    fun speak(ctx: Context, tts: TextToSpeech?, text: String, id: String, override: AiVoiceProfile? = null) {
        if (tts == null || text.isBlank()) return
        applyProfile(ctx, tts, override)
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
    }
}

@Composable
fun VoicePickerDialog(
    tts: TextToSpeech?,
    ttsReady: Boolean,
    onDismiss: () -> Unit,
    onVoiceChanged: (AiVoiceProfile) -> Unit
) {
    val ctx = LocalContext.current
    var selectedId by remember { mutableStateOf(VoiceCatalog.getSelectedId(ctx)) }
    var filter by remember { mutableStateOf("ALL") } // ALL, Gemini, ChatGPT

    val filtered = remember(filter) {
        if (filter == "ALL") VoiceCatalog.allVoices else VoiceCatalog.allVoices.filter { it.group == filter }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.RecordVoiceOver, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("أصوات Gemini و ChatGPT")
            }
        },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 430.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                    FilterChip(selected = filter == "ALL", onClick = { filter = "ALL" }, label = { Text("الكل (18)") })
                    FilterChip(selected = filter == "Gemini", onClick = { filter = "Gemini" }, label = { Text("Gemini") })
                    FilterChip(selected = filter == "ChatGPT", onClick = { filter = "ChatGPT" }, label = { Text("ChatGPT") })
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                    items(filtered, key = { it.id }) { voice ->
                        val isSelected = voice.id == selectedId
                        val badgeColor = if (voice.group == "Gemini") Color(0xFF42A5F5) else Color(0xFF66BB6A)
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.surfaceVariant else Color(0xFF161920),
                            border = if (isSelected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
                            modifier = Modifier.fillMaxWidth().clickable {
                                selectedId = voice.id
                                VoiceCatalog.setSelectedId(ctx, voice.id)
                                VoiceCatalog.applyProfile(ctx, tts, voice)
                                onVoiceChanged(voice)
                            }
                        ) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                    null,
                                    tint = if (isSelected) MaterialTheme.colorScheme.primary else Color(0xFF78909C),
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(voice.name, fontWeight = FontWeight.Bold, color = Color.White)
                                        Spacer(Modifier.width(6.dp))
                                        Surface(shape = RoundedCornerShape(6.dp), color = badgeColor.copy(alpha = 0.2f)) {
                                            Text(voice.group, Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = badgeColor)
                                        }
                                    }
                                    Text(voice.desc, style = MaterialTheme.typography.labelSmall, color = Color(0xFFB0BEC5))
                                }
                                IconButton(
                                    onClick = {
                                        if (ttsReady) {
                                            VoiceCatalog.speak(ctx, tts, "هلا بيك، هذا صوت ${voice.name}، شلون أگدر أساعدك اليوم؟", "preview_${voice.id}", voice)
                                        }
                                    },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.VolumeUp, "تجربة", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                TextButton(
                    onClick = { runCatching { ctx.startActivity(Intent("com.android.settings.TTS_SETTINGS")) } },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("تنزيل حزم أصوات إضافية من إعدادات الهاتف") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("تم") } }
    )
}
