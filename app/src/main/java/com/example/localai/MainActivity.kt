package com.example.localai

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.UUID

class MainActivity : ComponentActivity() {
    private val nativeEngine = NativeEngine()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(
                    colorScheme = darkColorScheme(
                        primary = Color(0xFFA8C7FA),
                        background = Color(0xFF131314),
                        surface = Color(0xFF1E1F20)
                    )
                ) {
                    LocalAiScreen(nativeEngine = nativeEngine)
                }
            }
        }
    }

    override fun onDestroy() {
        nativeEngine.unloadModel()
        super.onDestroy()
    }
}

fun getAvailableRamMb(context: Context): Long {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val info = ActivityManager.MemoryInfo()
    am.getMemoryInfo(info)
    return info.availMem / (1024 * 1024)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalAiScreen(nativeEngine: NativeEngine) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val historyManager = remember { ChatHistoryManager(context) }

    var sessions by remember { mutableStateOf(historyManager.loadAllSessions()) }
    var currentSession by remember {
        mutableStateOf(
            sessions.firstOrNull() ?: ChatSession(
                id = UUID.randomUUID().toString(),
                title = "New Chat"
            )
        )
    }
    val messages = remember(currentSession.id) {
        mutableStateListOf<SavedMessage>().apply { addAll(currentSession.messages) }
    }

    var inputText by remember { mutableStateOf("") }
    var selectedImageUri by remember { mutableStateOf<Uri?>(null) }
    var isGenerating by remember { mutableStateOf(false) }
    var generationJob by remember { mutableStateOf<Job?>(null) }

    // إعدادات الأداء والذاكرة
    var cpuThreads by remember { mutableIntStateOf(4) }
    var maxTokens by remember { mutableIntStateOf(220) }
    var showSettings by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }

    val availableRamMb = remember(isGenerating, showSettings) {
        getAvailableRamMb(context)
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        selectedImageUri = uri
    }

    fun persistCurrentSession() {
        if (currentSession.title.isBlank() || currentSession.title == "New Chat") {
            val firstPrompt = messages.firstOrNull { it.isUser && it.text.isNotBlank() }?.text
            if (!firstPrompt.isNullOrBlank()) {
                currentSession = currentSession.copy(title = firstPrompt.take(28))
            }
        }
        currentSession.messages.clear()
        currentSession.messages.addAll(messages)
        historyManager.saveSession(currentSession)
        sessions = historyManager.loadAllSessions()
    }

    fun startNewChat() {
        val fresh = ChatSession(
            id = UUID.randomUUID().toString(),
            title = "New Chat"
        )
        currentSession = fresh
        messages.clear()
        selectedImageUri = null
        showHistory = false
    }

    fun stopCurrentGeneration() {
        nativeEngine.stopGeneration()
        generationJob?.cancel()
        generationJob = null
        isGenerating = false
        messages.add(SavedMessage(text = "تم إيقاف التوليد.", isUser = false))
        persistCurrentSession()
    }

    fun sendMessage() {
        val trimmed = inputText.trim()
        val imgPath = selectedImageUri?.toString()
        if (trimmed.isEmpty() && imgPath == null) return

        val promptToSend = trimmed.ifEmpty { "تحليل الصورة المرفقة" }
        messages.add(
            SavedMessage(
                text = promptToSend,
                isUser = true,
                imagePath = imgPath
            )
        )
        inputText = ""
        selectedImageUri = null
        isGenerating = true
        persistCurrentSession()

        val activeThreads = cpuThreads
        val activeMaxTokens = maxTokens

        generationJob = scope.launch(Dispatchers.IO) {
            try {
                val reply = nativeEngine.generateReply(
                    prompt = promptToSend,
                    imagePath = imgPath ?: "",
                    threads = activeThreads,
                    maxTokens = activeMaxTokens
                )
                launch(Dispatchers.Main) {
                    messages.add(SavedMessage(text = reply, isUser = false))
                    isGenerating = false
                    persistCurrentSession()
                }
            } catch (e: Exception) {
                isGenerating = false
            }
        }
    }
}
