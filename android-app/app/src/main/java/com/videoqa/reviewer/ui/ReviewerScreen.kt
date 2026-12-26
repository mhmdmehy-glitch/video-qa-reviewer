package com.videoqa.reviewer.ui

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.getSystemService
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.videoqa.reviewer.data.*
import com.videoqa.reviewer.util.AutoReviewer
import com.videoqa.reviewer.util.FileHasher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil

private const val PREFS_NAME = "video_qa_prefs"
private const val KEY_GEMINI_API = "gemini_api_key"
private const val KEY_GEMINI_MODEL = "gemini_model"
private const val KEY_AUTO_RUN = "auto_run_on_pick"

@Composable
fun ReviewerScreen(initialVideoUri: Uri?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { ReviewDatabase(context) }
    val prefs = remember { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    val audioManager = remember { context.getSystemService<AudioManager>() }

    var geminiApiKey by remember { mutableStateOf(prefs.getString(KEY_GEMINI_API, "") ?: "") }
    var geminiModel by remember { mutableStateOf(prefs.getString(KEY_GEMINI_MODEL, "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite") }
    var autoRunOnPick by remember { mutableStateOf(prefs.getBoolean(KEY_AUTO_RUN, true)) }

    var selectedTab by remember { mutableIntStateOf(0) } // 0 Review, 1 Checklist, 2 Issues, 3 History
    val channels = remember { QAData.defaultChannels }
    var selectedChannel by remember { mutableStateOf(channels.first()) }
    var format by remember { mutableStateOf(VideoFormat.SHORT) }
    var currentVideoUri by remember { mutableStateOf<Uri?>(null) }
    var videoMeta by remember { mutableStateOf<VideoMetadata?>(null) }
    var duplicateWarning by remember { mutableStateOf<String?>(null) }
    var captionText by remember { mutableStateOf("") }
    var medicalSource by remember { mutableStateOf("") }
    var medicalWaiting by remember { mutableStateOf(true) }
    var showOverlays by remember { mutableStateOf(true) }

    // Auto-review state
    var isAnalyzing by remember { mutableStateOf(false) }
    var analyzeProgress by remember { mutableIntStateOf(0) }
    var analyzeStage by remember { mutableStateOf("") }
    var autoReviewSummary by remember { mutableStateOf<String?>(null) }
    var autoReviewError by remember { mutableStateOf<String?>(null) }
    var aiReviewCompleted by remember { mutableStateOf(false) }
    var localScanSummary by remember { mutableStateOf<List<String>>(emptyList()) }
    var aiMissingItems by remember { mutableStateOf<List<String>>(emptyList()) }

    val checks = remember { mutableStateMapOf<String, CheckState>() }
    val issues = remember { mutableStateListOf<ReviewIssue>() }
    var savedReviews by remember { mutableStateOf(db.getAllReviews()) }

    // 0 unwatched, 1 muted, 2 watched with sound
    var buckets by remember { mutableStateOf(IntArray(0)) }
    var currentPosSec by remember { mutableIntStateOf(0) }

    var showIssueDialog by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var draftIssueSeverity by remember { mutableStateOf(IssueSeverity.FIX) }
    var draftIssueText by remember { mutableStateOf("") }
    var draftIssueCheckId by remember { mutableStateOf<String?>(null) }

    val exoPlayer = remember { ExoPlayer.Builder(context).build() }
    DisposableEffect(Unit) {
        onDispose { exoPlayer.release() }
    }

    val watchPercent = remember(buckets) {
        if (buckets.isEmpty()) 0 else (buckets.count { it == 2 } * 100) / buckets.size
    }
    val hookWatched = remember(buckets) {
        if (buckets.isEmpty()) false else {
            val need = minOf(3, buckets.size)
            (0 until need).all { buckets[it] == 2 }
        }
    }

    // If AI completed full video+audio review, satisfy the watch-gate automatically
    val effectiveWatchPercent = if (aiReviewCompleted) 100 else watchPercent
    val effectiveHookWatched = if (aiReviewCompleted) true else hookWatched

    val verdict = remember(
        videoMeta, selectedChannel, format, effectiveWatchPercent, effectiveHookWatched,
        medicalWaiting, checks.toMap(), issues.toList(), aiMissingItems
    ) {
        val base = QAData.computeVerdict(
            video = videoMeta,
            channel = selectedChannel,
            format = format,
            watchPercent = effectiveWatchPercent,
            hookWatchedWithSound = effectiveHookWatched,
            medicalWaitingSource = medicalWaiting,
            checks = checks.toMap(),
            issues = issues.toList()
        )
        if (aiMissingItems.isEmpty()) {
            base
        } else {
            val mergedMissing = (base.missing + aiMissingItems).distinct()
            val newCode = when {
                base.fixes.isNotEmpty() -> VerdictCode.NEEDS_FIX
                mergedMissing.isNotEmpty() -> VerdictCode.INCOMPLETE
                else -> VerdictCode.PASS
            }
            val newSub = when (newCode) {
                VerdictCode.NEEDS_FIX -> "يوجد ${base.fixes.size} عيب مؤثر يحتاج تعديل."
                VerdictCode.INCOMPLETE -> "يوجد ${mergedMissing.size} بند أساسي ناقص أو لم يُفحص خارجياً."
                VerdictCode.PASS -> base.subtitle
            }
            base.copy(code = newCode, subtitle = newSub, missing = mergedMissing)
        }
    }

    fun runFullAutoReview(uri: Uri, meta: VideoMetadata) {
        if (isAnalyzing) return
        scope.launch {
            isAnalyzing = true
            analyzeProgress = 8
            analyzeStage = "جاري الفحص التقني المحلي (المقاس، الصوت، الحركة)..."
            autoReviewError = null
            autoReviewSummary = null
            aiMissingItems = emptyList()
            localScanSummary = emptyList()
            checks.clear()
            issues.clear()
            aiReviewCompleted = false

            try {
                // Step 1: Always run offline local checks first
                val localRes = AutoReviewer.runLocalScan(context, uri, meta, format)
                localScanSummary = localRes.summaryNotes
                localRes.autoChecks.forEach { (k, v) -> checks[k] = v }
                issues.addAll(localRes.issues)

                // Step 2: If Gemini API key is configured, run full video+audio review
                val key = geminiApiKey.trim()
                if (key.isNotEmpty()) {
                    val aiRes = AutoReviewer.runGeminiFullVideoReview(
                        context = context,
                        uri = uri,
                        video = meta,
                        channel = selectedChannel,
                        format = format,
                        apiKey = key,
                        modelName = geminiModel
                    ) { pct, stage ->
                        analyzeProgress = pct
                        analyzeStage = stage
                    }

                    // Apply AI results cleanly while preserving local hard tech failures
                    aiRes.checks.forEach { (k, v) ->
                        if (k == "v_fullscreen_spec" && localRes.autoChecks[k] == CheckState.FAIL) {
                            checks[k] = CheckState.FAIL
                        } else if (k == "a_pronunciation" && !localRes.hasAudioTrack) {
                            checks[k] = CheckState.FAIL
                        } else {
                            checks[k] = v
                        }
                    }

                    // Deduplicate and merge AI issues
                    val existingKeys = issues.map { "${it.timeSec}:${it.text}" }.toMutableSet()
                    aiRes.issues.forEach { iss ->
                        val k = "${iss.timeSec}:${iss.text}"
                        if (existingKeys.add(k)) issues.add(iss)
                    }

                    medicalWaiting = aiRes.medicalWaitingSource
                    if (aiRes.medicalNote.isNotBlank()) medicalSource = aiRes.medicalNote
                    autoReviewSummary = aiRes.summary
                    aiMissingItems = aiRes.missingItems
                    aiReviewCompleted = true
                    analyzeProgress = 100
                    analyzeStage = "تمت المراجعة الشاملة بنجاح ✓"

                    // Auto-save result to SQLite history
                    val baseVerdict = QAData.computeVerdict(
                        video = meta,
                        channel = selectedChannel,
                        format = format,
                        watchPercent = 100,
                        hookWatchedWithSound = true,
                        medicalWaitingSource = aiRes.medicalWaitingSource,
                        checks = checks.toMap(),
                        issues = issues.toList()
                    )
                    val mergedMissing = (baseVerdict.missing + aiRes.missingItems).distinct()
                    val mergedCode = when {
                        baseVerdict.fixes.isNotEmpty() -> VerdictCode.NEEDS_FIX
                        mergedMissing.isNotEmpty() -> VerdictCode.INCOMPLETE
                        else -> VerdictCode.PASS
                    }
                    val finalVerdict = baseVerdict.copy(code = mergedCode, missing = mergedMissing)
                    val report = buildString {
                        appendLine("ملخص تلقائي: ${aiRes.summary}")
                        appendLine()
                        append(QAData.buildReport(meta, selectedChannel, format, 100, medicalSource, captionText, finalVerdict))
                    }
                    db.saveReview(
                        SavedReview(
                            id = "${System.currentTimeMillis()}",
                            createdAtMs = System.currentTimeMillis(),
                            channelName = selectedChannel.name,
                            format = format,
                            fileName = meta.fileName,
                            sha256 = meta.sha256,
                            watchPercent = 100,
                            verdict = finalVerdict.code,
                            reportText = report
                        )
                    )
                    savedReviews = db.getAllReviews()
                    showReportDialog = true
                } else {
                    analyzeProgress = 100
                    analyzeStage = "اكتمل الفحص المحلي (أضف Gemini API Key من ⚙️ للمراجعة التلقائية بالصوت والصورة)."
                    autoReviewSummary = "تم فحص المقاس والبصمة وتراك الصوت والحركة البصرية محلياً. لمراجعة الكلام والنطق والمحتوى والكتابة تلقائياً وإخراج النتيجة جاهزة، أضف مفتاح Gemini المجاني مرة واحدة من ⚙️ فوق."
                }
            } catch (e: Exception) {
                autoReviewError = "تعذر إكمال المراجعة بالذكاء الاصطناعي: ${e.message ?: "خطأ غير متوقع"}"
                analyzeStage = "اكتمل الفحص المحلي فقط."
            } finally {
                isAnalyzing = false
            }
        }
    }

    fun loadVideo(uri: Uri) {
        scope.launch {
            currentVideoUri = uri
            checks.clear()
            issues.clear()
            medicalWaiting = true
            medicalSource = ""
            duplicateWarning = null
            autoReviewSummary = null
            autoReviewError = null
            aiReviewCompleted = false
            localScanSummary = emptyList()
            aiMissingItems = emptyList()

            val meta = FileHasher.inspectVideo(context, uri)
            videoMeta = meta
            val secs = ceil(meta.durationMs / 1000.0).toInt().coerceAtLeast(1)
            buckets = IntArray(secs)
            db.findBySha(meta.sha256)?.let { prev ->
                duplicateWarning = "تنبيه تكرار: نفس الملف ده بالضبط (SHA-256 مطابق) اتراجع قبل كده بحكم: ${prev.verdict.label}"
            }
            exoPlayer.setMediaItem(MediaItem.fromUri(uri))
            exoPlayer.prepare()

            if (autoRunOnPick) {
                runFullAutoReview(uri, meta)
            }
        }
    }

    LaunchedEffect(initialVideoUri) {
        if (initialVideoUri != null) loadVideo(initialVideoUri)
    }

    // Track manual watched seconds with sound
    LaunchedEffect(videoMeta) {
        var lastPosMs = 0L
        while (videoMeta != null) {
            if (exoPlayer.isPlaying) {
                val curMs = exoPlayer.currentPosition
                currentPosSec = (curMs / 1000L).toInt()
                val mediaVol = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 1
                val audible = exoPlayer.volume > 0.01f && mediaVol > 0
                if (curMs >= lastPosMs && (curMs - lastPosMs) <= 2500L && buckets.isNotEmpty()) {
                    val s = (lastPosMs / 1000L).toInt().coerceIn(0, buckets.lastIndex)
                    val e = (curMs / 1000L).toInt().coerceIn(0, buckets.lastIndex)
                    val next = buckets.copyOf()
                    for (i in s..e) {
                        if (audible) next[i] = 2 else if (next[i] == 0) next[i] = 1
                    }
                    buckets = next
                }
                lastPosMs = curMs
            } else {
                lastPosMs = exoPlayer.currentPosition
                currentPosSec = (lastPosMs / 1000L).toInt()
            }
            delay(350)
        }
    }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) loadVideo(uri)
    }

    Scaffold(
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0B1018))
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("مراجع الفيديو التلقائي", fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                        Text(
                            "${selectedChannel.name} • ${selectedChannel.languageLabel} • ${format.label}",
                            fontSize = 11.5.sp,
                            color = Color(0xFF94A3B8),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = { showSettingsDialog = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text(
                            if (geminiApiKey.isBlank()) "⚙️ إضافة Key" else "⚙️ AI جاهز",
                            fontSize = 11.5.sp,
                            color = if (geminiApiKey.isBlank()) Color(0xFFFBBF24) else Color(0xFF34D399)
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                val vColor = when (verdict.code) {
                    VerdictCode.PASS -> Color(0xFF10B981)
                    VerdictCode.NEEDS_FIX -> Color(0xFFEF4444)
                    VerdictCode.INCOMPLETE -> Color(0xFFF59E0B)
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = vColor.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, vColor.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth().clickable { showReportDialog = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(verdict.code.label, color = vColor, fontWeight = FontWeight.Black, fontSize = 15.sp)
                            Text(verdict.subtitle, fontSize = 11.5.sp, maxLines = 2)
                        }
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            color = vColor.copy(alpha = 0.25f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                "التقرير",
                                fontWeight = FontWeight.Bold,
                                color = vColor,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
            }
        },
        bottomBar = {
            NavigationBar(
                containerColor = Color(0xFF0B1018),
                modifier = Modifier.navigationBarsPadding()
            ) {
                val tabs = listOf("المراجعة", "الفحص (5)", "الملاحظات", "السجل")
                tabs.forEachIndexed { idx, label ->
                    NavigationBarItem(
                        selected = selectedTab == idx,
                        onClick = {
                            selectedTab = idx
                            if (idx == 3) savedReviews = db.getAllReviews()
                        },
                        icon = { Text(if (idx == 0) "🤖" else if (idx == 1) "✅" else if (idx == 2) "⏱" else "🗂") },
                        label = { Text(label, fontSize = 11.sp, maxLines = 1) }
                    )
                }
            }
        }
    ) { pad ->
        when (selectedTab) {
            0 -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(pad).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    ) {
                        channels.forEach { ch ->
                            FilterChip(
                                selected = selectedChannel.id == ch.id,
                                onClick = { selectedChannel = ch },
                                label = { Text(ch.name, fontSize = 11.5.sp) }
                            )
                        }
                    }
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        VideoFormat.entries.forEach { f ->
                            FilterChip(
                                selected = format == f,
                                onClick = { format = f },
                                label = { Text(f.label, fontSize = 11.5.sp) }
                            )
                        }
                    }
                }
                item {
                    Button(
                        onClick = { videoPicker.launch("video/*") },
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Text(
                            if (videoMeta == null) "📁 اختر الفيديو ليراجعه تلقائياً" else "📁 اختر فيديو آخر للمراجعة",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.5.sp
                        )
                    }
                }

                if (geminiApiKey.isBlank()) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0x28F59E0B)),
                            border = BorderStroke(1.dp, Color(0x66F59E0B)),
                            modifier = Modifier.fillMaxWidth().clickable { showSettingsDialog = true }
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "⚙️ فعّل المراجعة التلقائية الكاملة بالصوت والصورة",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.5.sp,
                                    color = Color(0xFFFDE68A)
                                )
                                Text(
                                    "اضغط هنا لإضافة Gemini API Key مجاني مرة واحدة — بعدها أول ما ترفع أي فيديو التطبيق هيسمعه ويشوفه كله لوحده ويطلعلك النتيجة جاهزة!",
                                    fontSize = 11.5.sp,
                                    color = Color(0xFFF1F5F9)
                                )
                            }
                        }
                    }
                }

                if (isAnalyzing || analyzeStage.isNotBlank()) {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF172131))) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    analyzeStage.ifBlank { "جاري الفحص..." },
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isAnalyzing) Color(0xFF7DD3FC) else Color(0xFF34D399)
                                )
                                LinearProgressIndicator(
                                    progress = { (analyzeProgress / 100f).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth().height(7.dp)
                                )
                            }
                        }
                    }
                }

                if (autoReviewError != null) {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = Color(0x33EF4444))) {
                            Text(autoReviewError!!, modifier = Modifier.padding(10.dp), fontSize = 12.sp, color = Color(0xFFFECACA))
                        }
                    }
                }

                if (autoReviewSummary != null) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF111824)),
                            border = BorderStroke(1.dp, Color(0x4438BDF8))
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        if (aiReviewCompleted) "🤖 نتيجة المراجعة التلقائية" else "🔍 نتيجة الفحص المحلي",
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 13.5.sp,
                                        color = Color(0xFF7DD3FC)
                                    )
                                    Text(
                                        "عرض التقرير الكامل",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF34D399),
                                        modifier = Modifier.clickable { showReportDialog = true }
                                    )
                                }
                                Text(autoReviewSummary!!, fontSize = 12.5.sp)
                                if (localScanSummary.isNotEmpty()) {
                                    Text(
                                        localScanSummary.joinToString(" • "),
                                        fontSize = 11.sp,
                                        color = Color(0xFF94A3B8)
                                    )
                                }
                            }
                        }
                    }
                }

                if (duplicateWarning != null) {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = Color(0x33F59E0B))) {
                            Text(duplicateWarning!!, modifier = Modifier.padding(10.dp), fontSize = 12.sp, color = Color(0xFFFDE68A))
                        }
                    }
                }

                if (videoMeta != null) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(230.dp)
                                .background(Color.Black, RoundedCornerShape(12.dp))
                        ) {
                            AndroidView(
                                factory = { ctx -> PlayerView(ctx).apply { player = exoPlayer } },
                                modifier = Modifier.fillMaxSize()
                            )
                            if (showOverlays) {
                                androidx.compose.runtime.CompositionLocalProvider(
                                    androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
                                ) {
                                    Box(modifier = Modifier.fillMaxSize()) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopStart)
                                                .padding(8.dp)
                                                .size(44.dp)
                                                .border(2.dp, Color(selectedChannel.primaryColorHex), RoundedCornerShape(8.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text("لوجو", color = Color.White, fontSize = 9.sp)
                                        }
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.BottomCenter)
                                                .padding(bottom = 44.dp)
                                                .fillMaxWidth(0.72f)
                                                .height(34.dp)
                                                .border(1.5.dp, Color(0xFF38BDF8), RoundedCornerShape(8.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text("النص تحت وفي النص", color = Color(0xFFE0F2FE), fontSize = 9.5.sp)
                                        }
                                        if (currentPosSec < 3) {
                                            Surface(
                                                color = Color(0xFFF59E0B),
                                                shape = RoundedCornerShape(99.dp),
                                                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                                            ) {
                                                Text(
                                                    "أول 3 ثواني — الهوك",
                                                    color = Color.Black,
                                                    fontSize = 9.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Clean non-clipping metric cards row
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            StatPill(
                                label = "المشاهدة",
                                value = if (aiReviewCompleted) "AI 100%" else "$watchPercent%",
                                modifier = Modifier.weight(1f)
                            )
                            StatPill(
                                label = "أول 3 ثواني",
                                value = if (effectiveHookWatched) "✓ تمام" else "لسه",
                                modifier = Modifier.weight(1f)
                            )
                            StatPill(
                                label = "المقاس",
                                value = "\u2066${videoMeta!!.width}×${videoMeta!!.height}\u2069",
                                modifier = Modifier.weight(1.15f)
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { (effectiveWatchPercent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(7.dp)
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "الملف: ${videoMeta!!.fileName} • بصمة: \u2066${videoMeta!!.sha256.take(14)}…\u2069",
                            fontSize = 11.sp,
                            color = Color(0xFF94A3B8),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    item {
                        Button(
                            onClick = {
                                val u = currentVideoUri
                                val m = videoMeta
                                if (u != null && m != null) runFullAutoReview(u, m)
                            },
                            enabled = !isAnalyzing,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF38BDF8)),
                            modifier = Modifier.fillMaxWidth().height(44.dp)
                        ) {
                            Text(
                                if (isAnalyzing) "جاري المراجعة التلقائية..." else "🤖 أعد المراجعة التلقائية الشاملة الآن",
                                color = Color(0xFF062030),
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 13.sp
                            )
                        }
                    }

                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = {
                                    exoPlayer.pause()
                                    draftIssueSeverity = IssueSeverity.FIX
                                    draftIssueCheckId = null
                                    draftIssueText = ""
                                    showIssueDialog = true
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                                modifier = Modifier.weight(1f)
                            ) { Text("+ عيب (${QAData.formatTime(currentPosSec)})", fontSize = 12.sp) }
                            OutlinedButton(
                                onClick = {
                                    exoPlayer.pause()
                                    draftIssueSeverity = IssueSeverity.NOTE
                                    draftIssueCheckId = null
                                    draftIssueText = ""
                                    showIssueDialog = true
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("+ ملاحظة", fontSize = 12.sp) }
                        }
                    }
                    item {
                        FilterChip(
                            selected = showOverlays,
                            onClick = { showOverlays = !showOverlays },
                            label = { Text("إظهار دليل اللوجو والنص فوق الفيديو", fontSize = 11.5.sp) }
                        )
                    }
                }

                item {
                    OutlinedTextField(
                        value = captionText,
                        onValueChange = { captionText = it },
                        label = { Text("الكابشن (اختياري — ${captionText.length} حرف)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            1 -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(pad).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (selectedChannel.requiresMedicalSource) {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF172131))) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("🩺 بوابة المصدر الطبي (${selectedChannel.name})", fontWeight = FontWeight.Bold)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(selected = !medicalWaiting, onClick = {
                                        medicalWaiting = false
                                        checks["c_medical_source"] = CheckState.PASS
                                    }, label = { Text("تم تأكيد المصدر") })
                                    FilterChip(selected = medicalWaiting, onClick = {
                                        medicalWaiting = true
                                        checks["c_medical_source"] = CheckState.UNCHECKED
                                    }, label = { Text("في انتظار المصدر") })
                                }
                                OutlinedTextField(
                                    value = medicalSource,
                                    onValueChange = { medicalSource = it },
                                    label = { Text("رابط أو مرجع المصدر الطبي") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
                items(QAData.checklistItems.filter { QAData.isRequired(it, selectedChannel, format) }) { item ->
                    val current = checks[item.id] ?: CheckState.UNCHECKED
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF111824))) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("${item.sectionTitle} — ${item.title}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text(item.description, fontSize = 11.5.sp, color = Color(0xFF94A3B8))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.horizontalScroll(rememberScrollState())
                            ) {
                                val states = buildList {
                                    add(CheckState.PASS)
                                    add(CheckState.FAIL)
                                    add(CheckState.UNCHECKED)
                                    if (QAData.isNAAllowed(item, selectedChannel, format)) add(CheckState.NA)
                                }
                                states.forEach { st ->
                                    FilterChip(
                                        selected = current == st,
                                        onClick = {
                                            checks[item.id] = st
                                            if (item.medicalGate) medicalWaiting = (st != CheckState.PASS)
                                            if (st == CheckState.FAIL) {
                                                draftIssueSeverity = IssueSeverity.FIX
                                                draftIssueCheckId = item.id
                                                draftIssueText = ""
                                                showIssueDialog = true
                                            }
                                        },
                                        label = { Text(st.label, fontSize = 11.sp) }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            2 -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(pad).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (issues.isEmpty()) {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF111824))) {
                            Text(
                                "مفيش عيوب أو ملاحظات مسجلة لحد دلوقتي.",
                                modifier = Modifier.padding(14.dp),
                                color = Color(0xFF94A3B8),
                                fontSize = 13.sp
                            )
                        }
                    }
                }
                items(issues.sortedBy { it.timeSec }) { iss ->
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF172131))) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    "\u2066${QAData.formatTime(iss.timeSec)}\u2069 • ${iss.severity.label} • ${iss.category}",
                                    color = if (iss.severity == IssueSeverity.FIX) Color(0xFFF87171) else Color(0xFF7DD3FC),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    modifier = Modifier.clickable {
                                        exoPlayer.seekTo(iss.timeSec * 1000L)
                                        selectedTab = 0
                                        exoPlayer.play()
                                    }
                                )
                                Text("حذف", fontSize = 11.sp, color = Color(0xFF94A3B8), modifier = Modifier.clickable { issues.remove(iss) })
                            }
                            Text(iss.text, fontSize = 13.sp)
                        }
                    }
                }
            }

            3 -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(pad).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (savedReviews.isEmpty()) {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF111824))) {
                            Text(
                                "لسه مفيش مراجعات محفوظة في السجل.",
                                modifier = Modifier.padding(14.dp),
                                color = Color(0xFF94A3B8),
                                fontSize = 13.sp
                            )
                        }
                    }
                }
                items(savedReviews) { rev ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF111824)),
                        modifier = Modifier.fillMaxWidth().clickable {
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, rev.reportText)
                            }
                            context.startActivity(Intent.createChooser(sendIntent, "مشاركة التقرير"))
                        }
                    ) {
                        Column(Modifier.padding(10.dp)) {
                            Text("${rev.verdict.label} — ${rev.fileName}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text(
                                "${rev.channelName} • ${rev.format.label} • SHA: \u2066${rev.sha256.take(12)}…\u2069",
                                fontSize = 11.sp,
                                color = Color(0xFF94A3B8)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSettingsDialog) {
        var tmpKey by remember { mutableStateOf(geminiApiKey) }
        var tmpModel by remember { mutableStateOf(geminiModel) }
        var tmpAuto by remember { mutableStateOf(autoRunOnPick) }

        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text("إعدادات المراجعة التلقائية (AI)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "لما تحط Gemini API Key (مجاني من Google AI Studio)، التطبيق هيرفع الفيديو بالكامل بالصوت والصورة، يراجع كل الـ 5 أقسام، ويمسح الملف من السيرفر تلقائي بعد التحليل.",
                        fontSize = 12.sp,
                        color = Color(0xFFCBD5E1)
                    )
                    TextButton(
                        onClick = {
                            val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))
                            context.startActivity(i)
                        },
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Text("🔗 احصل على مفتاح Gemini المجاني من هنا", fontSize = 12.sp)
                    }
                    OutlinedTextField(
                        value = tmpKey,
                        onValueChange = { tmpKey = it },
                        label = { Text("Gemini API Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = tmpModel,
                        onValueChange = { tmpModel = it },
                        label = { Text("الموديل") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("راجع تلقائي فور اختيار الفيديو", fontSize = 12.5.sp)
                        Switch(checked = tmpAuto, onCheckedChange = { tmpAuto = it })
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    geminiApiKey = tmpKey.trim()
                    geminiModel = tmpModel.trim().ifBlank { "gemini-3.5-flash-lite" }
                    autoRunOnPick = tmpAuto
                    prefs.edit()
                        .putString(KEY_GEMINI_API, geminiApiKey)
                        .putString(KEY_GEMINI_MODEL, geminiModel)
                        .putBoolean(KEY_AUTO_RUN, autoRunOnPick)
                        .apply()
                    showSettingsDialog = false
                }) { Text("حفظ") }
            },
            dismissButton = {
                TextButton(onClick = { showSettingsDialog = false }) { Text("إلغاء") }
            }
        )
    }

    if (showIssueDialog) {
        AlertDialog(
            onDismissRequest = { showIssueDialog = false },
            title = { Text("${draftIssueSeverity.label} عند \u2066${QAData.formatTime(currentPosSec)}\u2069") },
            text = {
                OutlinedTextField(
                    value = draftIssueText,
                    onValueChange = { draftIssueText = it },
                    label = { Text("اكتب المطلوب يتصلح أو الملاحظة") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (draftIssueText.isNotBlank()) {
                        issues.add(
                            ReviewIssue(
                                id = "${System.currentTimeMillis()}",
                                severity = draftIssueSeverity,
                                timeSec = currentPosSec,
                                checkId = draftIssueCheckId,
                                category = draftIssueCheckId ?: "عام",
                                text = draftIssueText.trim()
                            )
                        )
                    }
                    showIssueDialog = false
                }) { Text("حفظ") }
            },
            dismissButton = { TextButton(onClick = { showIssueDialog = false }) { Text("إلغاء") } }
        )
    }

    if (showReportDialog) {
        val report = buildString {
            if (!autoReviewSummary.isNullOrBlank()) {
                appendLine("ملخص تلقائي: $autoReviewSummary")
                appendLine()
            }
            append(QAData.buildReport(videoMeta, selectedChannel, format, effectiveWatchPercent, medicalSource, captionText, verdict))
        }
        AlertDialog(
            onDismissRequest = { showReportDialog = false },
            title = { Text("تقرير المراجعة — ${verdict.code.label}") },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    item { Text(report, fontSize = 12.sp) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val meta = videoMeta
                    if (meta != null) {
                        db.saveReview(
                            SavedReview(
                                id = "${System.currentTimeMillis()}",
                                createdAtMs = System.currentTimeMillis(),
                                channelName = selectedChannel.name,
                                format = format,
                                fileName = meta.fileName,
                                sha256 = meta.sha256,
                                watchPercent = effectiveWatchPercent,
                                verdict = verdict.code,
                                reportText = report
                            )
                        )
                        savedReviews = db.getAllReviews()
                    }
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, report)
                    }
                    context.startActivity(Intent.createChooser(sendIntent, "مشاركة تقرير المراجعة"))
                    showReportDialog = false
                }) { Text("حفظ ومشاركة") }
            },
            dismissButton = { TextButton(onClick = { showReportDialog = false }) { Text("إغلاق") } }
        )
    }
}

@Composable
private fun StatPill(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFF172131),
        border = BorderStroke(1.dp, Color(0x2694A3B8)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(label, fontSize = 10.sp, color = Color(0xFF94A3B8), maxLines = 1)
            Text(value, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
