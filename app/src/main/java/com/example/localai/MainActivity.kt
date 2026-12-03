package com.example.localai

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val darkColors = darkColorScheme(
                primary = Color(0xFF64B5F6),
                secondary = Color(0xFF81C784),
                background = Color(0xFF0F1115),
                surface = Color(0xFF181B20),
                surfaceVariant = Color(0xFF23272F)
            )
            MaterialTheme(colorScheme = darkColors) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    LocalAiAppScreen()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalAiAppScreen(vm: ChatViewModel = viewModel()) {
    val state by vm.uiState.collectAsState()
    var inputText by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    val modelPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) vm.loadModelFromUri(uri, persist = true) }

    LaunchedEffect(state.messages.size, state.messages.lastOrNull()?.text?.length) {
        if (state.messages.isNotEmpty()) listState.animateScrollToItem(state.messages.lastIndex)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Local AI", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            text = if (state.isModelLoaded) "${state.modelName} (${state.modelSize})" else "لم يتم تحميل نموذج",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.isModelLoaded) Color(0xFF81C784) else Color(0xFF9E9E9E),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { modelPickerLauncher.launch(arrayOf("*/*")) },
                        enabled = !state.isLoadingModel && !state.isGenerating
                    ) { Icon(Icons.Default.FolderOpen, contentDescription = "اختيار نموذج") }
                    if (state.messages.isNotEmpty()) {
                        IconButton(onClick = { vm.clearChat() }) {
                            Icon(Icons.Default.Delete, contentDescription = "مسح المحادثة")
                        }
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Default.Settings, contentDescription = "الإعدادات")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 4.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text(if (state.isModelLoaded) "اكتب رسالتك هنا..." else "اختر ملف نموذج GGUF أولاً...") },
                        enabled = state.isModelLoaded && !state.isLoadingModel,
                        maxLines = 4,
                        shape = RoundedCornerShape(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    if (state.isGenerating) {
                        FilledIconButton(
                            onClick = { vm.stopGeneration() },
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFFE53935))
                        ) { Icon(Icons.Default.Stop, contentDescription = "إيقاف") }
                    } else {
                        FilledIconButton(
                            onClick = { val msg = inputText; inputText = ""; vm.sendMessage(msg) },
                            enabled = state.isModelLoaded && inputText.isNotBlank()
                        ) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "إرسال") }
                    }
                }
            }
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (state.isLoadingModel) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text("جاري تهيئة النموذج في الذاكرة...", modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            state.errorMessage?.let { err ->
                Card(modifier = Modifier.fillMaxWidth().padding(12.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF3B1818))) {
                    Text(err, modifier = Modifier.padding(12.dp), color = Color(0xFFFFCDD2), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (!state.isModelLoaded && !state.isLoadingModel) {
                Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(modifier = Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.Memory, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.height(12.dp))
                            Text("تشغيل نماذج الذكاء الاصطناعي محلياً", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("اختر أي ملف نموذج بصيغة .gguf من ذاكرة جهازك وسيتم تشغيله مباشرة دون نسخ الملف.", style = MaterialTheme.typography.bodyMedium, color = Color(0xFFB0BEC5))
                            Spacer(modifier = Modifier.height(20.dp))
                            Button(onClick = { modelPickerLauncher.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("اختيار ملف النموذج (.gguf)")
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                    contentPadding = PaddingValues(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(state.messages, key = { it.id }) { msg ->
                        MessageBubble(msg) {
                            clipboard.setText(AnnotatedString(msg.text))
                            Toast.makeText(context, "تم نسخ النص", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }

    if (showSettings) {
        SettingsDialog(
            state = state,
            onDismiss = { showSettings = false },
            onSave = { threads, maxTokens, temp, sysPrompt -> vm.updateSettings(threads, maxTokens, temp, sysPrompt); showSettings = false },
            onUnload = { vm.unloadCurrentModel(); showSettings = false }
        )
    }
}

@Composable
private fun MessageBubble(message: ChatMessage, onCopy: () -> Unit) {
    val alignment = if (message.isUser) Alignment.CenterEnd else Alignment.CenterStart
    val bubbleColor = if (message.isUser) Color(0xFF1E3A5F) else MaterialTheme.colorScheme.surfaceVariant
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = alignment) {
        Column(modifier = Modifier.widthIn(max = 320.dp).background(bubbleColor, RoundedCornerShape(16.dp)).padding(12.dp)) {
            Text(message.text.ifEmpty { "..." }, style = MaterialTheme.typography.bodyMedium, color = Color.White)
            if (!message.isUser && message.text.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(message.stats, style = MaterialTheme.typography.labelSmall, color = Color(0xFF90A4AE))
                    IconButton(onClick = onCopy, modifier = Modifier.size(20.dp)) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "نسخ", modifier = Modifier.size(14.dp), tint = Color(0xFF90A4AE))
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsDialog(state: ChatUiState, onDismiss: () -> Unit, onSave: (Int, Int, Float, String) -> Unit, onUnload: () -> Unit) {
    var threads by remember { mutableFloatStateOf(state.threads.toFloat()) }
    var maxTokens by remember { mutableFloatStateOf(state.maxTokens.toFloat()) }
    var temp by remember { mutableFloatStateOf(state.temperature) }
    var sysPrompt by remember { mutableStateOf(state.systemPrompt) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("إعدادات المحرك") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("عدد أنوية المعالج (Threads): ${threads.toInt()}")
                Slider(value = threads, onValueChange = { threads = it }, valueRange = 1f..8f, steps = 6)
                Text("الحد الأقصى للتوكنات: ${maxTokens.toInt()}")
                Slider(value = maxTokens, onValueChange = { maxTokens = it }, valueRange = 128f..2048f, steps = 14)
                Text("درجة الإبداع (Temperature): ${String.format("%.2f", temp)}")
                Slider(value = temp, onValueChange = { temp = it }, valueRange = 0f..1.5f)
                OutlinedTextField(value = sysPrompt, onValueChange = { sysPrompt = it }, label = { Text("تعليمات النظام (System Prompt)") }, maxLines = 3)
                if (state.isModelLoaded) {
                    OutlinedButton(onClick = onUnload, modifier = Modifier.fillMaxWidth()) {
                        Text("إغلاق النموذج الحالي من الذاكرة", color = Color(0xFFEF5350))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(threads.toInt(), maxTokens.toInt(), temp, sysPrompt) }) { Text("حفظ") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}
