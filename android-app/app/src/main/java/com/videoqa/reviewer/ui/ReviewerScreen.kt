package com.videoqa.reviewer.ui

import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.getSystemService
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.videoqa.reviewer.data.*
import com.videoqa.reviewer.util.FileHasher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil

@Composable
fun ReviewerScreen(initialVideoUri: Uri?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { ReviewDatabase(context) }
    val audioManager = remember { context.getSystemService<AudioManager>() }

    var selectedTab by remember { mutableIntStateOf(0) } // 0 Review, 1 Checklist, 2 Issues, 3 History
    var channels by remember { mutableStateOf(QAData.defaultChannels) }
    var selectedChannel by remember { mutableStateOf(channels.first()) }
    var format by remember { mutableStateOf(VideoFormat.SHORT) }
    var videoMeta by remember { mutableStateOf<VideoMetadata?>(null) }
    var duplicateWarning by remember { mutableStateOf<String?>(null) }
    var captionText by remember { mutableStateOf("") }
    var medicalSource by remember { mutableStateOf("") }
    var medicalWaiting by remember { mutableStateOf(true) }
    var showOverlays by remember { mutableStateOf(true) }

    val checks = remember { mutableStateMapOf<String, CheckState>() }
    val issues = remember { mutableStateListOf<ReviewIssue>() }
    var savedReviews by remember { mutableStateOf(db.getAllReviews()) }

    // 0 unwatched, 1 muted, 2 watched with sound
    var buckets by remember { mutableStateOf(IntArray(0)) }
    var currentPosSec by remember { mutableIntStateOf(0) }
    var showIssueDialog by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }
    var draftIssueSeverity by remember { mutableStateOf(IssueSeverity.FIX) }
    var draftIssueText by remember { mutableStateOf("") }
    var draftIssueCheckId by remember { mutableStateOf<String?>(null) }

    val exoPlayer = remember {
        ExoPlayer.Builder(context).build()
    }
    DisposableEffect(Unit) {
        onDispose { exoPlayer.release() }
    }

    fun loadVideo(uri: Uri) {
        scope.launch {
            checks.clear()
            issues.clear()
            medicalWaiting = true
            medicalSource = ""
            duplicateWarning = null
            val meta = FileHasher.inspectVideo(context, uri)
            videoMeta = meta
            val secs = ceil(meta.durationMs / 1000.0).toInt().coerceAtLeast(1)
            buckets = IntArray(secs)
            db.findBySha(meta.sha256)?.let { prev ->
                duplicateWarning = "تنبيه تكرار: نفس الملف ده بالضبط (SHA-256 مطابق) اتراجع قبل كده بحكم: ${prev.verdict.label}"
            }
            exoPlayer.setMediaItem(MediaItem.fromUri(uri))
            exoPlayer.prepare()
        }
    }

    LaunchedEffect(initialVideoUri) {
        if (initialVideoUri != null) loadVideo(initialVideoUri)
    }

    // Track actual watched seconds with sound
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

    val watchPercent = remember(buckets) {
        if (buckets.isEmpty()) 0 else (buckets.count { it == 2 } * 100) / buckets.size
    }
    val hookWatched = remember(buckets) {
        if (buckets.isEmpty()) false else {
            val need = minOf(3, buckets.size)
            (0 until need).all { buckets[it] == 2 }
        }
    }

    val verdict = remember(
        videoMeta, selectedChannel, format, watchPercent, hookWatched,
        medicalWaiting, checks.toMap(), issues.toList()
    ) {
        QAData.computeVerdict(
            video = videoMeta,
            channel = selectedChannel,
            format = format,
            watchPercent = watchPercent,
            hookWatchedWithSound = hookWatched,
            medicalWaitingSource = medicalWaiting,
            checks = checks.toMap(),
            issues = issues.toList()
        )
    }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) loadVideo(uri)
    }

    Scaffold(
        topBar = {
            Column(modifier = Modifier.fillMaxWidth().background(Color(0xFF0B1018)).padding(12.dp)) {
                Text("مراجع الفيديو", fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                Text("${selectedChannel.name} • ${selectedChannel.languageLabel} • ${format.label}", fontSize = 12.sp, color = Color(0xFF94A3B8))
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
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(verdict.code.label, color = vColor, fontWeight = FontWeight.Black, fontSize = 15.sp)
                            Text(verdict.subtitle, fontSize = 11.5.sp)
                        }
                        Text("التقرير", fontWeight = FontWeight.Bold, color = vColor)
                    }
                }
            }
        },
        bottomBar = {
            NavigationBar(containerColor = Color(0xFF0B1018)) {
                val tabs = listOf("المراجعة", "الفحص (5)", "الملاحظات", "السجل")
                tabs.forEachIndexed { idx, label ->
                    NavigationBarItem(
                        selected = selectedTab == idx,
                        onClick = {
                            selectedTab = idx
                            if (idx == 3) savedReviews = db.getAllReviews()
                        },
                        icon = { Text(if (idx == 0) "🎬" else if (idx == 1) "✅" else if (idx == 2) "⏱" else "🗂") },
                        label = { Text(label, fontSize = 11.sp) }
                    )
                }
            }
        }
    ) { pad ->
        when (selectedTab) {
            0 -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(pad).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        channels.forEach { ch ->
                            FilterChip(
                                selected = selectedChannel.id == ch.id,
                                onClick = { selectedChannel = ch },
                                label = { Text(ch.name, fontSize = 11.sp) }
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
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("📁 افتح ملف الفيديو النهائي من موبايلك")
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
                            modifier = Modifier.fillMaxWidth().height(340.dp).background(Color.Black, RoundedCornerShape(12.dp))
                        ) {
                            AndroidView(
                                factory = { ctx ->
                                    PlayerView(ctx).apply { player = exoPlayer }
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                            if (showOverlays) {
                                // Top-left logo safe zone
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(10.dp)
                                        .size(50.dp)
                                        .border(2.dp, Color(selectedChannel.primaryColorHex), RoundedCornerShape(8.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("لوجو", color = Color.White, fontSize = 10.sp)
                                }
                                // Bottom-center subtitle zone
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(bottom = 52.dp)
                                        .fillMaxWidth(0.72f)
                                        .height(44.dp)
                                        .border(1.5.dp, Color(0xFF38BDF8), RoundedCornerShape(8.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("النص تحت وفي النص", color = Color(0xFFE0F2FE), fontSize = 10.sp)
                                }
                                if (currentPosSec < 3) {
                                    Surface(
                                        color = Color(0xFFF59E0B),
                                        shape = RoundedCornerShape(99.dp),
                                        modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
                                    ) {
                                        Text("أول 3 ثواني — الهوك", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                                    }
                                }
                            }
                        }
                    }
                    item {
                        LinearProgressIndicator(
                            progress = { watchPercent / 100f },
                            modifier = Modifier.fillMaxWidth().height(8.dp)
                        )
                        Text(
                            "المشاهدة الفعلية بالصوت: $watchPercent% • أول 3 ثواني: ${if (hookWatched) "✓" else "لسه"} • الأبعاد: ${videoMeta!!.width}×${videoMeta!!.height}",
                            fontSize = 12.sp
                        )
                        Text("SHA-256: ${videoMeta!!.sha256.take(18)}…", fontSize = 11.sp, color = Color(0xFF94A3B8))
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
                            label = { Text("إظهار دليل اللوجو والنص فوق الفيديو") }
                        )
                    }
                }
                item {
                    OutlinedTextField(
                        value = captionText,
                        onValueChange = { captionText = it },
                        label = { Text("الكابشن (${captionText.length} حرف)") },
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
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                items(issues.sortedBy { it.timeSec }) { iss ->
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF172131))) {
                        Column(Modifier.padding(10.dp)) {
                            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    "${QAData.formatTime(iss.timeSec)} • ${iss.severity.label}",
                                    color = if (iss.severity == IssueSeverity.FIX) Color(0xFFF87171) else Color(0xFF7DD3FC),
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.clickable {
                                        exoPlayer.seekTo(iss.timeSec * 1000L)
                                        selectedTab = 0
                                        exoPlayer.play()
                                    }
                                )
                                Text("حذف", fontSize = 11.sp, modifier = Modifier.clickable { issues.remove(iss) })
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
                items(savedReviews) { rev ->
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF111824))) {
                        Column(Modifier.padding(10.dp)) {
                            Text("${rev.verdict.label} — ${rev.fileName}", fontWeight = FontWeight.Bold)
                            Text("${rev.channelName} • ${rev.format.label} • SHA: ${rev.sha256.take(14)}…", fontSize = 11.sp, color = Color(0xFF94A3B8))
                        }
                    }
                }
            }
        }
    }

    if (showIssueDialog) {
        AlertDialog(
            onDismissRequest = { showIssueDialog = false },
            title = { Text("${draftIssueSeverity.label} عند ${QAData.formatTime(currentPosSec)}") },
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
        val report = QAData.buildReport(videoMeta, selectedChannel, format, watchPercent, medicalSource, captionText, verdict)
        AlertDialog(
            onDismissRequest = { showReportDialog = false },
            title = { Text("تقرير المراجعة — ${verdict.code.label}") },
            text = {
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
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
                                watchPercent = watchPercent,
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
