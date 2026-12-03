package com.example.localai

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun VoiceLiveOverlay(
    state: ChatUiState,
    tts: TextToSpeech?,
    ttsReady: Boolean,
    onSendVoiceText: (String) -> Unit,
    onStopGeneration: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var phase by remember { mutableStateOf("LISTENING") }
    var liveTranscript by remember { mutableStateOf("") }
    var voiceLevel by remember { mutableFloatStateOf(0f) }
    var autoLoop by remember { mutableStateOf(true) }
    var waitingReply by remember { mutableStateOf(false) }
    var genStarted by remember { mutableStateOf(false) }

    val recognizer = remember {
        if (SpeechRecognizer.isRecognitionAvailable(context)) SpeechRecognizer.createSpeechRecognizer(context) else null
    }

    fun startListening() {
        if (recognizer == null) {
            phase = "IDLE"
            liveTranscript = "التعرف الصوتي غير متاح"
            return
        }
        runCatching { tts?.stop() }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-IQ")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ar-IQ")
            putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayOf("ar-IQ", "ar"))
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        phase = "LISTENING"
        liveTranscript = ""
        voiceLevel = 0f
        runCatching { recognizer.startListening(intent) }.onFailure { phase = "IDLE" }
    }

    DisposableEffect(recognizer) {
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { phase = "LISTENING" }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) { voiceLevel = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { voiceLevel = 0f }
            override fun onError(error: Int) { voiceLevel = 0f; if (phase == "LISTENING") phase = "IDLE" }
            override fun onResults(results: Bundle?) {
                voiceLevel = 0f
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    liveTranscript = text
                    phase = "THINKING"
                    waitingReply = true
                    genStarted = false
                    onSendVoiceText(text)
                } else phase = "IDLE"
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val p = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                if (p.isNotEmpty()) liveTranscript = p
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        mainHandler.postDelayed({ startListening() }, 250)
        onDispose { runCatching { recognizer?.stopListening(); recognizer?.destroy(); tts?.stop() } }
    }

    LaunchedEffect(state.isGenerating) {
        if (waitingReply && state.isGenerating) {
            genStarted = true
            phase = "THINKING"
        } else if (waitingReply && genStarted && !state.isGenerating) {
            waitingReply = false
            genStarted = false
            val reply = state.messages.lastOrNull { !it.isUser }?.text.orEmpty()
            if (reply.isNotBlank() && ttsReady && tts != null) {
                phase = "SPEAKING"
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        mainHandler.post { if (autoLoop) startListening() else phase = "IDLE" }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { mainHandler.post { phase = "IDLE" } }
                })
                VoiceCatalog.speak(context, tts, reply, "voice_live_utterance")
            } else phase = "IDLE"
        }
    }

    val pulse by rememberInfiniteTransition(label = "orb").animateFloat(
        initialValue = 0.96f, targetValue = 1.06f,
        animationSpec = infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "p"
    )
    val orbScale = when (phase) {
        "LISTENING" -> 1f + (voiceLevel * 0.35f)
        "SPEAKING" -> pulse * 1.08f
        "THINKING" -> pulse
        else -> 1f
    }
    val orbColors = when (phase) {
        "LISTENING" -> listOf(Color(0xFF42A5F5), Color(0xFF00E5FF))
        "THINKING" -> listOf(Color(0xFFAB47BC), Color(0xFF7E57C2))
        "SPEAKING" -> listOf(Color(0xFF66BB6A), Color(0xFF26A69A))
        else -> listOf(Color(0xFF455A64), Color(0xFF263238))
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF0B0E14)) {
        Column(
            modifier = Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            var showPicker by remember { mutableStateOf(false) }
            var currentVoice by remember { mutableStateOf(VoiceCatalog.getSelectedProfile(context)) }
            if (showPicker) {
                VoicePickerDialog(tts = tts, ttsReady = ttsReady, onDismiss = { showPicker = false }, onVoiceChanged = { currentVoice = it })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = RoundedCornerShape(20.dp), color = Color(0xFF1A202C), modifier = Modifier.clickable { showPicker = true }) {
                    Text("🎙 ${currentVoice.name} (${currentVoice.group})", Modifier.padding(horizontal = 14.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium, color = Color(0xFF90CAF9), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("رد تلقائي", style = MaterialTheme.typography.labelSmall, color = Color(0xFFB0BEC5))
                    Spacer(Modifier.width(6.dp))
                    Switch(checked = autoLoop, onCheckedChange = { autoLoop = it })
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(230.dp)) {
                    Box(Modifier.size(210.dp).scale(orbScale * 1.12f).clip(CircleShape).background(orbColors.first().copy(alpha = 0.16f)))
                    Box(
                        modifier = Modifier.size(160.dp).scale(orbScale).clip(CircleShape)
                            .background(Brush.radialGradient(orbColors))
                            .border(2.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                            .clickable {
                                when (phase) {
                                    "LISTENING" -> runCatching { recognizer?.stopListening() }
                                    "THINKING" -> { waitingReply = false; onStopGeneration(); phase = "IDLE" }
                                    "SPEAKING" -> { runCatching { tts?.stop() }; phase = "IDLE" }
                                    else -> startListening()
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(if (phase == "THINKING" || phase == "SPEAKING") Icons.Default.Stop else Icons.Default.Mic, null, tint = Color.White, modifier = Modifier.size(48.dp))
                    }
                }
                Spacer(Modifier.height(24.dp))
                val statusLabel = when (phase) {
                    "LISTENING" -> "أسمعك الآن... تحدث"
                    "THINKING" -> "جاري التفكير..."
                    "SPEAKING" -> "يتحدث الآن..."
                    else -> "اضغط على الدائرة للتحدث"
                }
                Text(statusLabel, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color.White)
                Spacer(Modifier.height(14.dp))
                val caption = if (phase == "SPEAKING" || (phase == "THINKING" && state.isGenerating))
                    state.messages.lastOrNull { !it.isUser }?.text.orEmpty() else liveTranscript
                if (caption.isNotEmpty()) {
                    Text(caption, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFCFD8DC), textAlign = TextAlign.Center, maxLines = 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }

            FilledTonalIconButton(
                onClick = { runCatching { recognizer?.stopListening(); tts?.stop() }; onClose() },
                modifier = Modifier.size(60.dp),
                colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Color(0xFF2D1B1E))
            ) { Icon(Icons.Default.Close, "إغلاق", tint = Color(0xFFEF5350), modifier = Modifier.size(28.dp)) }
        }
    }
}
