package com.ahmedgpt.matrix

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

enum class AppMode(val label: String) {
    CHAT("Chat"), PPT("PPT Maker"), WORD("Word"), PDF("PDF"), EXCEL("Excel"), IMAGE("Image Studio")
}

data class ChatMsg(
    val isUser: Boolean,
    val text: String,
    val rawPromptText: String = text,
    val imageBytes: ByteArray? = null,
    val pptSlides: List<SlideItem>? = null,
    val pptTitle: String = "",
    val pptTheme: PptTheme = PPT_THEMES.first(),
    val docPayload: DocPayload? = null,
    val docIsPdf: Boolean = false,
    val excelPayload: ExcelPayload? = null
)

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {
    private lateinit var tts: TextToSpeech
    private var ttsReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        setContent {
            AhmedGptApp(speak = { txt ->
                if (ttsReady) tts.speak(txt.take(2500), TextToSpeech.QUEUE_FLUSH, null, null)
            })
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.US
            ttsReady = true
        }
    }

    override fun onDestroy() {
        tts.stop()
        tts.shutdown()
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AhmedGptApp(speak: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)

    val bgCore = Color(0xFF040810)
    val bgCard = Color(0xFF081224)
    val cyan = Color(0xFF00F0FF)
    val emerald = Color(0xFF10F0A0)

    var mode by remember { mutableStateOf(AppMode.CHAT) }
    var webSearch by remember { mutableStateOf(false) }
    var inputText by remember { mutableStateOf("") }
    var searchHistory by remember { mutableStateOf("") }
    var slideCount by remember { mutableStateOf("5") }
    var pptThemeIdx by remember { mutableStateOf(0) }
    var pptWebImages by remember { mutableStateOf(true) }
    var imgStyle by remember { mutableStateOf("Photorealistic DSLR") }
    var imgPreset by remember { mutableStateOf("Custom") }
    var imgRatio by remember { mutableStateOf("1:1") }
    var imgModel by remember { mutableStateOf("auto") }
    var lastImgTime by remember { mutableStateOf(ctx.getSharedPreferences("agpt", 0).getLong("last_img", 0L)) }

    val messages = remember { mutableStateListOf<ChatMsg>() }
    val attachments = remember { mutableStateListOf<StagedAttachment>() }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var htmlPreviewCode by remember { mutableStateOf<String?>(null) }
    var showUrlDialog by remember { mutableStateOf(false) }
    var urlInput by remember { mutableStateOf("") }

    val historyFile = remember { File(ctx.filesDir, "history.json") }
    LaunchedEffect(Unit) {
        if (historyFile.exists()) {
            runCatching {
                val arr = JSONArray(historyFile.readText())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    messages.add(ChatMsg(o.getBoolean("u"), o.getString("t")))
                }
            }
        }
    }

    fun persistChat() {
        val arr = JSONArray()
        messages.takeLast(40).forEach { arr.put(JSONObject().put("u", it.isUser).put("t", it.text)) }
        historyFile.writeText(arr.toString())
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { uri ->
            val name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
            runCatching { attachments.add(OfficeBuilders.readUriAttachment(ctx, uri, name)) }
                .onFailure { Toast.makeText(ctx, "Read error: ${it.message}", Toast.LENGTH_SHORT).show() }
        }
    }

    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) inputText = if (inputText.isBlank()) spoken else "$inputText $spoken"
        }
    }

    fun sendPrompt(overridePrompt: String? = null) {
        val raw = (overridePrompt ?: inputText).trim()
        if (raw.isEmpty() && attachments.isEmpty()) return
        val staged = attachments.toList()
        attachments.clear()
        if (overridePrompt == null) inputText = ""

        val fileText = staged.filter { !it.isImage }.joinToString("\n\n") { "=== FILE: ${it.name} ===\n${it.textContent}" }
        val imgUrls = staged.filter { it.isImage }.map { it.imageDataUrl }
        val userLabel = (staged.map { "[${it.name}]" } + listOf(raw)).filter { it.isNotBlank() }.joinToString("\n")
        val fullForAi = listOf(
            if (fileText.isNotBlank()) "[ATTACHED FILES]:\n$fileText" else "",
            raw.ifBlank { "Analyze attached files." }
        ).filter { it.isNotBlank() }.joinToString("\n\n")

        messages.add(ChatMsg(true, userLabel, fullForAi))
        persistChat()

        activeJob = scope.launch {
            try {
                when (mode) {
                    AppMode.PPT -> {
                        val count = slideCount.toIntOrNull()?.coerceAtLeast(1) ?: 5
                        val theme = PPT_THEMES[pptThemeIdx]
                        messages.add(ChatMsg(false, "📊 Synthesizing $count slides (${theme.name})..."))
                        val idx = messages.lastIndex
                        val p = AiClients.askJson(
                            """Create $count slides about "$raw". ${fileText.take(2500)} Return JSON: {"title":"Deck Title","slides":[{"tag":"TAG","title":"Slide Title","imageQuery":"2 word photo query","bullets":["Point 1","Point 2","Point 3"],"kpi":"95%","kpiLabel":"KPI","takeaway":"Key takeaway","notes":"Speaker notes."}]}""",
                            webSearch
                        )
                        val slides = mutableListOf<SlideItem>()
                        val arr = p?.optJSONArray("slides")
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val s = arr.getJSONObject(i)
                                val bList = mutableListOf<String>()
                                s.optJSONArray("bullets")?.let { ba -> for (j in 0 until ba.length()) bList.add(ba.getString(j)) }
                                slides.add(
                                    SlideItem(
                                        s.optString("tag", "SLIDE ${i + 1}"),
                                        s.optString("title", raw),
                                        bList,
                                        s.optString("kpi", "98%"),
                                        s.optString("kpiLabel", "IMPACT"),
                                        s.optString("takeaway", ""),
                                        s.optString("notes", ""),
                                        s.optString("imageQuery", raw)
                                    )
                                )
                            }
                        }
                        while (slides.size < count) {
                            slides.add(
                                SlideItem(
                                    "DOMAIN ${slides.size + 1}", "$raw (${slides.size + 1})",
                                    listOf("Core strategy", "Execution pillar", "Key outcome"),
                                    "98%", "FIDELITY", "Automated workflows scale reliably.", "Key talking points.", raw
                                )
                            )
                        }
                        if (pptWebImages) {
                            slides.forEach { s ->
                                s.imageCandidates = AiClients.fetchInternetImageCandidates(s.imageQuery)
                                s.imageCandidates.firstOrNull()?.let { s.imageBytes = AiClients.downloadBytes(it) }
                            }
                        }
                        messages[idx] = ChatMsg(
                            false, "✅ ${slides.size} Slides Ready",
                            pptSlides = slides.take(count),
                            pptTitle = p?.optString("title", raw) ?: raw,
                            pptTheme = theme
                        )
                    }
                    AppMode.WORD, AppMode.PDF -> {
                        val isPdf = mode == AppMode.PDF
                        messages.add(ChatMsg(false, "📄 Writing ${mode.label} document..."))
                        val idx = messages.lastIndex
                        val p = AiClients.askJson(
                            """Write a detailed document about "$raw". ${fileText.take(3000)} Return JSON: {"title":"Title","subtitle":"Subtitle","sections":[{"heading":"1. Intro","paragraphs":["Paragraph."],"bullets":["Bullet 1"]}]}""",
                            webSearch
                        )
                        val secs = mutableListOf<DocSection>()
                        p?.optJSONArray("sections")?.let { sa ->
                            for (i in 0 until sa.length()) {
                                val o = sa.getJSONObject(i)
                                val ps = mutableListOf<String>()
                                val bs = mutableListOf<String>()
                                o.optJSONArray("paragraphs")?.let { a -> for (j in 0 until a.length()) ps.add(a.getString(j)) }
                                o.optJSONArray("bullets")?.let { a -> for (j in 0 until a.length()) bs.add(a.getString(j)) }
                                secs.add(DocSection(o.optString("heading", "Section"), ps, bs))
                            }
                        }
                        val payload = DocPayload(
                            p?.optString("title", raw) ?: raw,
                            p?.optString("subtitle", "Executive Report") ?: "Report",
                            secs.ifEmpty { listOf(DocSection("1. Overview", listOf("Comprehensive overview of $raw."), listOf("Key strategic takeaway."))) }
                        )
                        messages[idx] = ChatMsg(false, "✅ ${mode.label} Ready: ${payload.title}", docPayload = payload, docIsPdf = isPdf)
                    }
                    AppMode.EXCEL -> {
                        messages.add(ChatMsg(false, "📈 Building Excel spreadsheet..."))
                        val idx = messages.lastIndex
                        val p = AiClients.askJson(
                            """Create a spreadsheet for "$raw". ${fileText.take(2500)} Return JSON: {"title":"Sheet Title","columns":["Item","Q1","Q2","Q3"],"rows":[["Row 1","100","150","200"]]}""",
                            webSearch
                        )
                        val cols = mutableListOf<String>()
                        val rows = mutableListOf<List<String>>()
                        p?.optJSONArray("columns")?.let { a -> for (i in 0 until a.length()) cols.add(a.getString(i)) }
                        p?.optJSONArray("rows")?.let { a ->
                            for (i in 0 until a.length()) {
                                val r = mutableListOf<String>()
                                val ra = a.getJSONArray(i)
                                for (j in 0 until ra.length()) r.add(ra.getString(j))
                                rows.add(r)
                            }
                        }
                        val payload = ExcelPayload(
                            p?.optString("title", raw) ?: raw,
                            cols.ifEmpty { listOf("Item", "Value") },
                            rows.ifEmpty { listOf(listOf(raw, "100")) }
                        )
                        messages[idx] = ChatMsg(false, "✅ Excel Ready: ${payload.title}", excelPayload = payload)
                    }
                    AppMode.IMAGE -> {
                        val elapsed = System.currentTimeMillis() - lastImgTime
                        if (elapsed < 45000L) {
                            messages.add(ChatMsg(false, "⏳ Cooldown active: wait ${(45000L - elapsed) / 1000 + 1}s before generating another photo."))
                            return@launch
                        }
                        lastImgTime = System.currentTimeMillis()
                        ctx.getSharedPreferences("agpt", 0).edit().putLong("last_img", lastImgTime).apply()
                        messages.add(ChatMsg(false, "📸 Optimizing prompt & rendering HD photo..."))
                        val idx = messages.lastIndex
                        val enhanced = AiClients.enhanceImagePrompt(raw, imgStyle, imgPreset)
                        val (w, h) = when (imgRatio) { "16:9" -> 1344 to 768; "9:16" -> 768 to 1344; else -> 1024 to 1024 }
                        val bytes = AiClients.generateStudioImage(enhanced, imgModel, w, h)
                        messages[idx] = ChatMsg(false, "Prompt: $enhanced", imageBytes = bytes)
                    }
                    AppMode.CHAT -> {
                        messages.add(ChatMsg(false, "..."))
                        val idx = messages.lastIndex
                        val hist = messages.dropLast(2).filter { it.pptSlides == null && it.imageBytes == null }
                            .map { (if (it.isUser) "user" else "bot") to it.rawPromptText }
                        val reply = AiClients.streamChat(hist, fullForAi, imgUrls, webSearch) { partial ->
                            messages[idx] = ChatMsg(false, partial)
                        }
                        messages[idx] = ChatMsg(false, reply)
                        persistChat()
                    }
                }
            } catch (e: Exception) {
                messages.add(ChatMsg(false, "⚠️ Error: ${e.message}"))
            } finally {
                activeJob = null
            }
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(drawerContainerColor = Color(0xFF070D18)) {
                Column(Modifier.padding(16.dp).fillMaxHeight()) {
                    Text("AHMED GPT", color = cyan, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text("Created by Muhammad Ahmed", color = Color.Gray, fontSize = 11.sp)
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { messages.clear(); persistChat(); scope.launch { drawerState.close() } },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = cyan, contentColor = bgCore)
                    ) { Text("+ New Chat", fontWeight = FontWeight.Bold) }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = searchHistory, onValueChange = { searchHistory = it },
                        placeholder = { Text("Search messages...", fontSize = 12.sp) },
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    AppMode.entries.forEach { m ->
                        NavigationDrawerItem(
                            label = { Text(m.label) },
                            selected = mode == m,
                            onClick = { mode = m; scope.launch { drawerState.close() } }
                        )
                    }
                }
            }
        }
    ) {
        Scaffold(
            containerColor = bgCore,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF080E18)),
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Default.Menu, "Menu", tint = cyan)
                        }
                    },
                    title = {
                        Column {
                            Text("Ahmed GPT", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Text(mode.label, color = emerald, fontSize = 11.sp)
                        }
                    },
                    actions = {
                        FilterChip(
                            selected = webSearch,
                            onClick = { webSearch = !webSearch },
                            label = { Text(if (webSearch) "🌐 Web ON" else "🌐 Web") }
                        )
                    }
                )
            }
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AppMode.entries.forEach { m ->
                        FilterChip(selected = mode == m, onClick = { mode = m }, label = { Text(m.label, fontSize = 11.sp) })
                    }
                }

                if (mode == AppMode.PPT) {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = slideCount,
                            onValueChange = { slideCount = it.filter(Char::isDigit) },
                            label = { Text("Slides", fontSize = 10.sp) },
                            modifier = Modifier.width(72.dp),
                            singleLine = true
                        )
                        FilterChip(selected = true, onClick = { pptThemeIdx = (pptThemeIdx + 1) % PPT_THEMES.size }, label = { Text("🎨 ${PPT_THEMES[pptThemeIdx].name}") })
                        FilterChip(selected = pptWebImages, onClick = { pptWebImages = !pptWebImages }, label = { Text("🌐 Photos: ${if (pptWebImages) "ON" else "OFF"}") })
                    }
                }

                if (mode == AppMode.IMAGE) {
                    val ratios = listOf("1:1", "16:9", "9:16")
                    val presets = listOf("Custom", "Brand Logo", "YouTube Thumbnail", "Product Ad")
                    val models = listOf("auto", "seedream", "flux", "zimage")
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = true, onClick = { imgPreset = presets[(presets.indexOf(imgPreset) + 1) % presets.size] }, label = { Text("Preset: $imgPreset") })
                        FilterChip(selected = true, onClick = { imgRatio = ratios[(ratios.indexOf(imgRatio) + 1) % ratios.size] }, label = { Text("Ratio: $imgRatio") })
                        FilterChip(selected = true, onClick = { imgModel = models[(models.indexOf(imgModel) + 1) % models.size] }, label = { Text("Model: $imgModel") })
                    }
                }

                val filtered = if (searchHistory.isBlank()) messages else messages.filter { it.text.contains(searchHistory, ignoreCase = true) }
                LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(filtered) { idx, msg ->
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = if (msg.isUser) Alignment.End else Alignment.Start) {
                            Surface(
                                color = if (msg.isUser) Color(0xFF0F4C45) else bgCard,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, if (msg.isUser) emerald.copy(alpha = 0.4f) else cyan.copy(alpha = 0.25f))
                            ) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(msg.text, color = Color.White, fontSize = 13.5.sp)

                                    if (!msg.isUser && (msg.text.contains("```html") || msg.text.contains("<!DOCTYPE html", true))) {
                                        val htmlBlock = Regex("```(?:html)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE).find(msg.text)?.groupValues?.get(1) ?: msg.text
                                        Spacer(Modifier.height(6.dp))
                                        Button(onClick = { htmlPreviewCode = htmlBlock }, colors = ButtonDefaults.buttonColors(containerColor = cyan, contentColor = bgCore)) {
                                            Text("▶ Run Live Preview", fontWeight = FontWeight.Bold)
                                        }
                                    }

                                    msg.imageBytes?.let { bytes ->
                                        val bmp = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                                        bmp?.let {
                                            Spacer(Modifier.height(8.dp))
                                            Image(bitmap = it.asImageBitmap(), contentDescription = "Generated", modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Fit)
                                            Spacer(Modifier.height(6.dp))
                                            Button(onClick = {
                                                val path = OfficeBuilders.saveToDownloads(ctx, "AhmedGPT_${System.currentTimeMillis()}.jpg", "image/jpeg", bytes)
                                                Toast.makeText(ctx, "Saved to $path", Toast.LENGTH_LONG).show()
                                            }) { Text("📥 Save HD Image") }
                                        }
                                    }

                                    msg.pptSlides?.let { slides ->
                                        var slideIdx by remember { mutableStateOf(0) }
                                        val s = slides[slideIdx]
                                        var editTitle by remember(slideIdx, slides) { mutableStateOf(s.title) }
                                        var editNotes by remember(slideIdx, slides) { mutableStateOf(s.notes) }
                                        Spacer(Modifier.height(8.dp))
                                        Text("${s.tag} (Slide ${slideIdx + 1}/${slides.size})", color = emerald, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        OutlinedTextField(value = editTitle, onValueChange = { editTitle = it; s.title = it }, label = { Text("Editable Title") }, modifier = Modifier.fillMaxWidth())
                                        s.bullets.forEach { Text("• $it", color = Color(0xFFCBD5E1), fontSize = 12.sp, modifier = Modifier.padding(top = 3.dp)) }
                                        s.imageBytes?.let { ib ->
                                            val sbmp = remember(ib) { BitmapFactory.decodeByteArray(ib, 0, ib.size) }
                                            sbmp?.let { Spacer(Modifier.height(6.dp)); Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().height(130.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop) }
                                        }
                                        OutlinedTextField(value = editNotes, onValueChange = { editNotes = it; s.notes = it }, label = { Text("🎤 Speaker Notes") }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                            OutlinedButton(onClick = { if (slideIdx > 0) slideIdx-- }, enabled = slideIdx > 0) { Text("◀") }
                                            if (s.imageCandidates.size > 1) {
                                                OutlinedButton(onClick = {
                                                    scope.launch {
                                                        s.imageIndex = (s.imageIndex + 1) % s.imageCandidates.size
                                                        s.imageBytes = AiClients.downloadBytes(s.imageCandidates[s.imageIndex])
                                                        val realIdx = messages.indexOf(msg)
                                                        if (realIdx >= 0) messages[realIdx] = msg.copy(pptSlides = slides.toList())
                                                    }
                                                }) { Text("🔄 Swap Photo") }
                                            }
                                            OutlinedButton(onClick = { if (slideIdx < slides.size - 1) slideIdx++ }, enabled = slideIdx < slides.size - 1) { Text("▶") }
                                        }
                                        Button(onClick = {
                                            val bytes = OfficeBuilders.buildPptxBytes(msg.pptTitle, slides, msg.pptTheme)
                                            val path = OfficeBuilders.saveToDownloads(ctx, "AhmedGPT_${System.currentTimeMillis()}.pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation", bytes)
                                            Toast.makeText(ctx, "Saved to $path", Toast.LENGTH_LONG).show()
                                        }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp), colors = ButtonDefaults.buttonColors(containerColor = cyan, contentColor = bgCore)) {
                                            Text("📥 Download .PPTX", fontWeight = FontWeight.Bold)
                                        }
                                    }

                                    msg.docPayload?.let { doc ->
                                        Spacer(Modifier.height(8.dp))
                                        Button(onClick = {
                                            val bytes = if (msg.docIsPdf) OfficeBuilders.buildPdfBytes(doc) else OfficeBuilders.buildDocxBytes(doc)
                                            val ext = if (msg.docIsPdf) "pdf" else "docx"
                                            val mime = if (msg.docIsPdf) "application/pdf" else "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                                            val path = OfficeBuilders.saveToDownloads(ctx, "AhmedGPT_${System.currentTimeMillis()}.$ext", mime, bytes)
                                            Toast.makeText(ctx, "Saved to $path", Toast.LENGTH_LONG).show()
                                        }, colors = ButtonDefaults.buttonColors(containerColor = cyan, contentColor = bgCore)) {
                                            Text("📥 Download .${if (msg.docIsPdf) "PDF" else "DOCX"}", fontWeight = FontWeight.Bold)
                                        }
                                    }

                                    msg.excelPayload?.let { ex ->
                                        Spacer(Modifier.height(6.dp))
                                        ex.rows.take(5).forEach { r -> Text(r.joinToString("  |  "), color = Color(0xFF94A3B8), fontSize = 11.5.sp) }
                                        Spacer(Modifier.height(6.dp))
                                        Button(onClick = {
                                            val bytes = OfficeBuilders.buildXlsxBytes(ex)
                                            val path = OfficeBuilders.saveToDownloads(ctx, "AhmedGPT_${System.currentTimeMillis()}.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bytes)
                                            Toast.makeText(ctx, "Saved to $path", Toast.LENGTH_LONG).show()
                                        }, colors = ButtonDefaults.buttonColors(containerColor = emerald, contentColor = bgCore)) {
                                            Text("📥 Download .XLSX", fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                            if (!msg.isUser) {
                                Row {
                                    TextButton(onClick = { speak(msg.text) }) { Text("🔊 Speak", fontSize = 11.sp, color = Color.Gray) }
                                    TextButton(onClick = {
                                        val realIdx = messages.indexOf(msg).takeIf { it >= 0 } ?: idx
                                        val prev = messages.take(realIdx).lastOrNull { it.isUser }?.rawPromptText
                                        if (prev != null) sendPrompt(prev)
                                    }) { Text("🔄 Retry", fontSize = 11.sp, color = Color.Gray) }
                                }
                            }
                        }
                    }
                }

                if (attachments.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        attachments.forEachIndexed { i, f ->
                            InputChip(selected = true, onClick = { attachments.removeAt(i) }, label = { Text("${f.name} ✕", fontSize = 11.sp) })
                        }
                    }
                }

                Row(Modifier.fillMaxWidth().background(Color(0xFF060B14)).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { filePicker.launch(arrayOf("*/*")) }) { Icon(Icons.Default.AttachFile, "Attach", tint = cyan) }
                    IconButton(onClick = { showUrlDialog = true }) { Icon(Icons.Default.Link, "URL", tint = cyan) }
                    IconButton(onClick = {
                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply { putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM) }
                        runCatching { voiceLauncher.launch(intent) }.onFailure { Toast.makeText(ctx, "Voice recognizer unavailable", Toast.LENGTH_SHORT).show() }
                    }) { Icon(Icons.Default.Mic, "Voice", tint = cyan) }
                    OutlinedTextField(value = inputText, onValueChange = { inputText = it }, placeholder = { Text("Ask Ahmed GPT...", fontSize = 13.sp) }, modifier = Modifier.weight(1f), maxLines = 4)
                    Spacer(Modifier.width(6.dp))
                    FloatingActionButton(
                        onClick = { if (activeJob != null) { activeJob?.cancel(); activeJob = null } else sendPrompt() },
                        containerColor = if (activeJob != null) Color(0xFFFF4D6D) else cyan,
                        contentColor = bgCore,
                        modifier = Modifier.size(44.dp)
                    ) { Icon(if (activeJob != null) Icons.Default.Stop else Icons.Default.ArrowUpward, "Send") }
                }
            }
        }
    }

    if (showUrlDialog) {
        AlertDialog(
            onDismissRequest = { showUrlDialog = false },
            title = { Text("Read Webpage URL") },
            text = { OutlinedTextField(value = urlInput, onValueChange = { urlInput = it }, placeholder = { Text("https://...") }) },
            confirmButton = {
                Button(onClick = {
                    val u = urlInput.trim(); showUrlDialog = false; urlInput = ""
                    if (u.isNotEmpty()) scope.launch {
                        runCatching { attachments.add(StagedAttachment(u.take(28), false, textContent = AiClients.fetchUrlText(u))) }
                            .onFailure { Toast.makeText(ctx, "URL error: ${it.message}", Toast.LENGTH_SHORT).show() }
                    }
                }) { Text("Fetch") }
            }
        )
    }

    htmlPreviewCode?.let { code ->
        Dialog(onDismissRequest = { htmlPreviewCode = null }) {
            Surface(Modifier.fillMaxWidth().fillMaxHeight(0.85f), shape = RoundedCornerShape(14.dp)) {
                Column {
                    Row(Modifier.fillMaxWidth().background(bgCore).padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("⚡ Live Preview", color = cyan, fontWeight = FontWeight.Bold)
                        TextButton(onClick = { htmlPreviewCode = null }) { Text("Close ✕", color = Color.White) }
                    }
                    AndroidView(factory = { c ->
                        WebView(c).apply { settings.javaScriptEnabled = true; loadDataWithBaseURL(null, code, "text/html", "UTF-8", null) }
                    }, modifier = Modifier.fillMaxSize())
                }
            }
        }
    }
}