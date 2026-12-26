package com.videoqa.reviewer.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.videoqa.reviewer.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

data class LocalAutoScanResult(
    val hasAudioTrack: Boolean,
    val audioCodec: String,
    val sampledFrames: Int,
    val staticPairsDetected: Int,
    val issues: List<ReviewIssue>,
    val autoChecks: Map<String, CheckState>,
    val summaryNotes: List<String>
)

data class AiAutoReviewResult(
    val summary: String,
    val checks: Map<String, CheckState>,
    val issues: List<ReviewIssue>,
    val medicalWaitingSource: Boolean,
    val medicalNote: String,
    val recommendedVerdict: VerdictCode,
    val missingItems: List<String>
)

object AutoReviewer {

    /**
     * Runs 100% offline local checks: audio track existence, resolution/ratio check,
     * and sampled visual motion check to flag static-card videos.
     */
    suspend fun runLocalScan(
        context: Context,
        uri: Uri,
        video: VideoMetadata,
        format: VideoFormat
    ): LocalAutoScanResult = withContext(Dispatchers.IO) {
        val issues = mutableListOf<ReviewIssue>()
        val autoChecks = mutableMapOf<String, CheckState>()
        val notes = mutableListOf<String>()

        // 1) Technical spec check
        val techErrs = QAData.evaluateTech(video, format)
        if (techErrs.isEmpty() && video.width > 0 && video.height > 0) {
            autoChecks["v_fullscreen_spec"] = CheckState.PASS
            notes += "المقاس مطابق (${video.width}×${video.height})"
        } else if (techErrs.isNotEmpty()) {
            autoChecks["v_fullscreen_spec"] = CheckState.FAIL
            techErrs.forEach {
                issues += ReviewIssue(
                    id = "auto_tech_${System.nanoTime()}",
                    severity = IssueSeverity.FIX,
                    timeSec = 0,
                    checkId = "v_fullscreen_spec",
                    category = "المقاس والجودة",
                    text = it
                )
            }
        }

        // 2) Audio track check via MediaExtractor
        var hasAudio = false
        var audioCodec = "غير موجود"
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val mf = extractor.getTrackFormat(i)
                val mime = mf.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    hasAudio = true
                    audioCodec = mime.removePrefix("audio/")
                    break
                }
            }
        } catch (_: Exception) {
            // Leave defaults
        } finally {
            try { extractor.release() } catch (_: Exception) {}
        }

        if (!hasAudio) {
            autoChecks["a_pronunciation"] = CheckState.FAIL
            autoChecks["a_no_clip_sync"] = CheckState.FAIL
            issues += ReviewIssue(
                id = "auto_noaudio_${System.nanoTime()}",
                severity = IssueSeverity.FIX,
                timeSec = 0,
                checkId = "a_pronunciation",
                category = "الصوت",
                text = "الملف لا يحتوي على تراك صوت أصلاً!"
            )
            notes += "تحذير: لا يوجد صوت في الفيديو"
        } else {
            notes += "تراك الصوت موجود ($audioCodec)"
        }

        // 3) Visual motion sampling via MediaMetadataRetriever
        var sampledCount = 0
        var staticPairs = 0
        val durMs = video.durationMs.coerceAtLeast(1000L)
        val steps = if (durMs > 12000L) 7 else 5
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            var prevSig: IntArray? = null
            var prevTimeSec = 0
            for (i in 0 until steps) {
                val frac = if (steps == 1) 0.1 else (0.05 + 0.85 * (i.toDouble() / (steps - 1)))
                val timeMs = (durMs * frac).toLong()
                val timeSec = (timeMs / 1000L).toInt()
                val bmp = retriever.getFrameAtTime(timeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                if (bmp != null) {
                    val scaled = Bitmap.createScaledBitmap(bmp, 32, 32, false)
                    val sig = IntArray(32 * 32)
                    var k = 0
                    for (y in 0 until 32) {
                        for (x in 0 until 32) {
                            val p = scaled.getPixel(x, y)
                            sig[k++] = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
                        }
                    }
                    if (scaled !== bmp) scaled.recycle()
                    bmp.recycle()
                    sampledCount++

                    prevSig?.let { ps ->
                        var diffSum = 0L
                        for (idx in sig.indices) {
                            diffSum += abs(sig[idx] - ps[idx])
                        }
                        val avgDiff = diffSum.toDouble() / sig.size
                        if (avgDiff < 4.5) {
                            staticPairs++
                            issues += ReviewIssue(
                                id = "auto_static_${timeSec}_${System.nanoTime()}",
                                severity = IssueSeverity.NOTE,
                                timeSec = prevTimeSec,
                                checkId = "v_human_motion",
                                category = "الحركة البصرية",
                                text = "لقطتان قريبتان شبه ثابتتين بين ${QAData.formatTime(prevTimeSec)} و${QAData.formatTime(timeSec)} — تأكد إن فيه حركة حقيقية مش كروت ثابتة."
                            )
                        }
                    }
                    prevSig = sig
                    prevTimeSec = timeSec
                }
            }
        } catch (_: Exception) {
            // Skip if retriever unsupported on device codec
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }

        if (sampledCount >= 3 && staticPairs >= (sampledCount - 2)) {
            autoChecks["v_human_motion"] = CheckState.FAIL
            notes += "الحركة ضعيفة جداً بين معظم اللقطات ($staticPairs/$sampledCount)"
        } else if (sampledCount >= 2) {
            notes += "تم فحص $sampledCount لقطات للحركة البصرية"
        }

        LocalAutoScanResult(
            hasAudioTrack = hasAudio,
            audioCodec = audioCodec,
            sampledFrames = sampledCount,
            staticPairsDetected = staticPairs,
            issues = issues,
            autoChecks = autoChecks,
            summaryNotes = notes
        )
    }

    /**
     * Uploads the FULL video file (video + audio) via Gemini Resumable File API,
     * waits until ACTIVE, asks Gemini to review every rule in strict JSON,
     * then deletes the remote file cleanly.
     */
    suspend fun runGeminiFullVideoReview(
        context: Context,
        uri: Uri,
        video: VideoMetadata,
        channel: ChannelProfile,
        format: VideoFormat,
        apiKey: String,
        modelName: String,
        onProgress: (Int, String) -> Unit
    ): AiAutoReviewResult = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        val preferred = modelName.trim().ifBlank { "gemini-3.5-flash-lite" }
        val mime = context.contentResolver.getType(uri) ?: "video/mp4"

        onProgress(15, "جاري رفع الفيديو الكامل (صورة وصوت) للتحليل...")
        val uploadedNameAndUri = uploadFileResumable(context, uri, mime, video.fileName, video.fileSizeBytes, cleanKey)
        val fileNameRemote = uploadedNameAndUri.first
        val fileUriRemote = uploadedNameAndUri.second

        try {
            // Poll until file state == ACTIVE
            onProgress(48, "جاري معالجة الصوت والصورة...")
            var ready = false
            for (attempt in 0 until 45) {
                val state = getRemoteFileState(fileNameRemote, cleanKey)
                if (state == "ACTIVE") {
                    ready = true
                    break
                }
                if (state == "FAILED") {
                    throw IllegalStateException("فشلت معالجة الفيديو على خادم Gemini.")
                }
                delay(2000)
            }
            if (!ready) {
                throw IllegalStateException("انتهت مهلة معالجة الفيديو — حاول مرة تانية.")
            }

            onProgress(76, "جاري فحص الـ5 أقسام (المحتوى، الصورة، الصوت، الهوية، قبل النشر)...")
            val prompt = buildStrictReviewPrompt(channel, format, video)

            val candidates = buildModelCandidates(preferred, cleanKey)
            var lastErr: Exception? = null
            var rawJson: String? = null

            outer@ for (model in candidates) {
                for (attempt in 1..2) {
                    try {
                        if (attempt > 1 || model != preferred) {
                            onProgress(80, "الخادم مشغول — إعادة المحاولة تلقائياً بموديل $model...")
                        }
                        rawJson = callGenerateContent(fileUriRemote, mime, prompt, model, cleanKey)
                        break@outer
                    } catch (e: HttpApiException) {
                        lastErr = e
                        if (e.code == 503 || e.code == 429) {
                            if (attempt == 1) delay(3500)
                            continue
                        }
                        if (e.code == 404) {
                            // Try next candidate model immediately
                            break
                        }
                        throw e
                    } catch (e: Exception) {
                        lastErr = e
                        throw e
                    }
                }
            }

            val finalJson = rawJson ?: throw (lastErr ?: IllegalStateException("كل موديلات Gemini مشغولة حالياً — جرّب بعد شوية."))
            onProgress(95, "جاري تجهيز التقرير والحكم النهائي...")
            parseReviewJson(finalJson, channel)
        } finally {
            // Privacy cleanup: delete uploaded video from Gemini servers
            try {
                deleteRemoteFile(fileNameRemote, cleanKey)
            } catch (_: Exception) {}
        }
    }

    private class HttpApiException(val code: Int, override val message: String) : Exception(message)

    private fun buildModelCandidates(preferred: String, apiKey: String): List<String> {
        val list = linkedSetOf(preferred, "gemini-3.5-flash-lite", "gemini-3.5-flash", "gemini-3.0-flash", "gemini-flash-latest")
        // Also discover currently active Flash models from the user's API key
        try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models?key=$apiKey")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
            }
            if (conn.responseCode in 200..299) {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use(BufferedReader::readText)
                val arr = JSONObject(text).optJSONArray("models") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val m = arr.optJSONObject(i) ?: continue
                    val methods = m.optJSONArray("supportedGenerationMethods") ?: JSONArray()
                    var supportsGen = false
                    for (j in 0 until methods.length()) {
                        if (methods.optString(j) == "generateContent") supportsGen = true
                    }
                    val id = m.optString("name").removePrefix("models/")
                    if (supportsGen && id.contains("flash", ignoreCase = true) && !id.contains("image", ignoreCase = true) && !id.contains("tts", ignoreCase = true) && !id.contains("audio-dialog", ignoreCase = true)) {
                        list.add(id)
                    }
                }
            }
            conn.disconnect()
        } catch (_: Exception) {
            // Keep hardcoded fallback order
        }
        return list.toList().take(6)
    }

    private fun uploadFileResumable(
        context: Context,
        uri: Uri,
        mime: String,
        displayName: String,
        fileSize: Long,
        apiKey: String
    ): Pair<String, String> {
        val startUrl = URL("https://generativelanguage.googleapis.com/upload/v1beta/files?key=$apiKey")
        val initConn = (startUrl.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("X-Goog-Upload-Protocol", "resumable")
            setRequestProperty("X-Goog-Upload-Command", "start")
            if (fileSize > 0) setRequestProperty("X-Goog-Upload-Header-Content-Length", fileSize.toString())
            setRequestProperty("X-Goog-Upload-Header-Content-Type", mime)
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        }
        val metaJson = JSONObject().put("file", JSONObject().put("display_name", displayName))
        initConn.outputStream.use { it.write(metaJson.toString().toByteArray(Charsets.UTF_8)) }

        val initCode = initConn.responseCode
        if (initCode !in 200..299) {
            val err = readError(initConn)
            throw IllegalStateException("فشل بدء رفع الفيديو (HTTP $initCode): $err")
        }
        val uploadUrl = initConn.getHeaderField("X-Goog-Upload-URL")
            ?: throw IllegalStateException("لم يرجع رابط الرفع من Gemini.")
        initConn.disconnect()

        val putConn = (URL(uploadUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 30_000
            readTimeout = 240_000
            if (fileSize > 0) {
                setFixedLengthStreamingMode(fileSize)
            } else {
                setChunkedStreamingMode(64 * 1024)
            }
            setRequestProperty("X-Goog-Upload-Offset", "0")
            setRequestProperty("X-Goog-Upload-Command", "upload, finalize")
            setRequestProperty("Content-Type", mime)
        }
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("تعذر قراءة ملف الفيديو.")
        stream.use { rawIn ->
            BufferedInputStream(rawIn).use { input ->
                putConn.outputStream.use { output ->
                    val buf = ByteArray(64 * 1024)
                    var read = input.read(buf)
                    while (read > 0) {
                        output.write(buf, 0, read)
                        read = input.read(buf)
                    }
                    output.flush()
                }
            }
        }
        val upCode = putConn.responseCode
        if (upCode !in 200..299) {
            val err = readError(putConn)
            throw IllegalStateException("فشل رفع الفيديو (HTTP $upCode): $err")
        }
        val respText = putConn.inputStream.bufferedReader(Charsets.UTF_8).use(BufferedReader::readText)
        putConn.disconnect()

        val fileObj = JSONObject(respText).getJSONObject("file")
        return fileObj.getString("name") to fileObj.getString("uri")
    }

    private fun getRemoteFileState(fileNameRemote: String, apiKey: String): String {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/$fileNameRemote?key=$apiKey")
        val conn = (url.openConnection() as HttpURLConnection).apply { requestMethod = "GET" }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            return "PROCESSING"
        }
        val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use(BufferedReader::readText)
        conn.disconnect()
        return JSONObject(text).optString("state", "PROCESSING")
    }

    private fun deleteRemoteFile(fileNameRemote: String, apiKey: String) {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/$fileNameRemote?key=$apiKey")
        val conn = (url.openConnection() as HttpURLConnection).apply { requestMethod = "DELETE" }
        conn.responseCode
        conn.disconnect()
    }

    private fun callGenerateContent(
        fileUri: String,
        mime: String,
        prompt: String,
        model: String,
        apiKey: String
    ): String {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 30_000
            readTimeout = 180_000
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        }

        val parts = JSONArray()
            .put(JSONObject().put("file_data", JSONObject().put("mime_type", mime).put("file_uri", fileUri)))
            .put(JSONObject().put("text", prompt))

        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))

        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        if (code !in 200..299) {
            val err = readError(conn)
            conn.disconnect()
            throw HttpApiException(code, "فشل تحليل الفيديو (HTTP $code): $err")
        }
        val respText = conn.inputStream.bufferedReader(Charsets.UTF_8).use(BufferedReader::readText)
        conn.disconnect()

        val root = JSONObject(respText)
        return root.getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
    }

    private fun buildStrictReviewPrompt(channel: ChannelProfile, format: VideoFormat, video: VideoMetadata): String {
        val medRule = if (channel.requiresMedicalSource) {
            "هذه القناة (${channel.name}) طبية/تمريضية: لو في معلومة طبية مهمة غير مؤكدة أو تحتاج مصدر علمي، اجعل medical_waiting_source=true و c_medical_source='unchecked' واكتبها في missing_items."
        } else {
            "المصدر الطبي غير إلزامي إلا لو ظهر ادعاء طبي صريح."
        }
        val nurseRule = if (channel.hasNursePatientDialogueRule) {
            "تحقق خصوصاً: لو يوجد حوار بين ممرض ومريض يجب ألا تكون هناك موسيقى أثناء الحوار."
        } else {
            "لو فيه حوار ممرض ومريض يجب ألا تكون هناك موسيقى، وإلا اجعل a_nurse_patient_nomusic='na'."
        }

        return """
أنت مراجع جودة فيديو صارم للغاية. شاهدت وسمعت هذا الفيديو بالكامل (${video.durationMs / 1000} ثانية، ${video.width}×${video.height}) لقناة "${channel.name}" باللغة المطلوبة: "${channel.languageLabel}" بصيغة "${format.label}".

القواعد الدقيقة:
1. المحتوى:
   - c_hook_3s: أول 3 ثواني واضح فيهم الفيديو عن إيه وليه أكمل.
   - c_accuracy: المعلومة صح والشرح مفهوم.
   - c_solution: لو الفيديو بيعرض مشكلة يبقى فيه حل واضح (أو "na" لو مش مبني على مشكلة).
   - c_medical_source: $medRule
2. الصورة:
   - v_sync_meaning: كل لقطة بتشرح الكلام اللي بيتقال في نفس اللحظة.
   - v_human_motion: فيه عنصر بشري وحركة حقيقية جوه المشهد، مش كروت ثابتة وزوم بس.
   - v_fullscreen_spec: مالي الشاشة (${if (format == VideoFormat.SHORT) "9:16 و1080×1920" else "16:9 و1920×1080"}).
   - v_intro_outro: مقدمة وخاتمة للحلقة الطويلة فقط (للشورت اجعله "na").
3. الصوت:
   - a_pronunciation: اسمع النطق بنفسك (${channel.languageLabel}).
   - a_no_clip_sync: مفيش كلمة مقطوعة أو صوت مش راكب على المشهد.
   - a_music_ducking: الموسيقى مسموعة بس بتوطى تحت الكلام (أو "na" لو بدون موسيقى).
   - a_nurse_patient_nomusic: $nurseRule
4. الكتابة والهوية:
   - t_readable_pos: النص مقروء على الموبايل، تحت وفي النص ومن غير عنوان ثابت فوق.
   - t_logo_colors: اللوجو فوق شمال وبألوان القناة.
   - t_typos_crop: مفيش كلمة غلط أو كتابة مقصوصة.
   - t_cover_caption: الغلاف والكابشن غير مرفقين هنا فاجعله "unchecked" إذا مطلوبين أو "na" واذكر ذلك في missing_items.
5. قبل النشر (كن أميناً ولا تفترض):
   - p_rights: حقوق اللقطات والصوت والموسيقى لا يمكن التحقق منها من الفيديو وحده، فاجعلها "unchecked" واذكرها في missing_items.
   - p_ai_label: هل توجد علامة AI واضحة على الفيديو؟ إن لم تظهر ولم تتأكد اجعلها "unchecked" أو "na" واذكر بوضوح.
   - p_right_version: اتركه للتطبيق/السجل أو "pass" فقط إن لم يظهر تناقض.
   - p_platform_check: فحص المنصة لم يتم خارج التطبيق، فاجعله "unchecked" واذكر بوضوح "فحص المنصة لسه ما اتعملش".

أرجع JSON فقط بهذا الشكل الدقيق (وبالعربي المصري الواضح في النصوص):
{
  "summary": "ملخص قصير من جملة أو جملتين عن جودة الفيديو الفعلية",
  "medical_waiting_source": true/false,
  "medical_note": "اذكر المعلومة الطبية التي تحتاج مصدر أو اتركه فارغاً",
  "checks": {
    "c_hook_3s": "pass|fail|unchecked|na",
    "c_accuracy": "pass|fail|unchecked|na",
    "c_solution": "pass|fail|unchecked|na",
    "c_medical_source": "pass|fail|unchecked|na",
    "v_sync_meaning": "pass|fail|unchecked|na",
    "v_human_motion": "pass|fail|unchecked|na",
    "v_fullscreen_spec": "pass|fail|unchecked|na",
    "v_intro_outro": "pass|fail|unchecked|na",
    "a_pronunciation": "pass|fail|unchecked|na",
    "a_no_clip_sync": "pass|fail|unchecked|na",
    "a_music_ducking": "pass|fail|unchecked|na",
    "a_nurse_patient_nomusic": "pass|fail|unchecked|na",
    "t_readable_pos": "pass|fail|unchecked|na",
    "t_logo_colors": "pass|fail|unchecked|na",
    "t_typos_crop": "pass|fail|unchecked|na",
    "t_cover_caption": "pass|fail|unchecked|na",
    "p_rights": "pass|fail|unchecked|na",
    "p_ai_label": "pass|fail|unchecked|na",
    "p_right_version": "pass|fail|unchecked|na",
    "p_platform_check": "pass|fail|unchecked|na"
  },
  "issues": [
    {
      "time_sec": 12,
      "severity": "fix|note",
      "check_id": "a_no_clip_sync",
      "category": "الصوت",
      "text": "وصف محدد للعيب أو الملاحظة والمطلوب يتصلح"
    }
  ],
  "missing_items": ["قائمة صريحة بأي بند لم يمكن فحصه تلقائياً مثل حقوق النشر وفحص المنصة"]
}
""".trimIndent()
    }

    private fun parseReviewJson(raw: String, channel: ChannelProfile): AiAutoReviewResult {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val obj = JSONObject(cleaned)
        val summary = obj.optString("summary", "تمت المراجعة التلقائية.")
        val medWait = obj.optBoolean("medical_waiting_source", channel.requiresMedicalSource)
        val medNote = obj.optString("medical_note", "")

        val checksObj = obj.optJSONObject("checks") ?: JSONObject()
        val checksMap = mutableMapOf<String, CheckState>()
        checksObj.keys().forEach { key ->
            val st = when (checksObj.optString(key).lowercase()) {
                "pass" -> CheckState.PASS
                "fail" -> CheckState.FAIL
                "na" -> CheckState.NA
                else -> CheckState.UNCHECKED
            }
            checksMap[key] = st
        }

        val issuesArr = obj.optJSONArray("issues") ?: JSONArray()
        val issues = mutableListOf<ReviewIssue>()
        for (i in 0 until issuesArr.length()) {
            val item = issuesArr.optJSONObject(i) ?: continue
            val sev = if (item.optString("severity").lowercase() == "fix") IssueSeverity.FIX else IssueSeverity.NOTE
            issues += ReviewIssue(
                id = "ai_${i}_${System.nanoTime()}",
                severity = sev,
                timeSec = item.optInt("time_sec", 0).coerceAtLeast(0),
                checkId = item.optString("check_id").ifBlank { null },
                category = item.optString("category", "AI"),
                text = item.optString("text", "")
            )
        }

        val missArr = obj.optJSONArray("missing_items") ?: JSONArray()
        val missing = mutableListOf<String>()
        for (i in 0 until missArr.length()) {
            val m = missArr.optString(i).trim()
            if (m.isNotEmpty()) missing += m
        }

        val hasFix = issues.any { it.severity == IssueSeverity.FIX } || checksMap.values.any { it == CheckState.FAIL }
        val verdict = when {
            hasFix -> VerdictCode.NEEDS_FIX
            medWait || missing.isNotEmpty() || checksMap.values.any { it == CheckState.UNCHECKED } -> VerdictCode.INCOMPLETE
            else -> VerdictCode.PASS
        }

        return AiAutoReviewResult(
            summary = summary,
            checks = checksMap,
            issues = issues,
            medicalWaitingSource = medWait,
            medicalNote = medNote,
            recommendedVerdict = verdict,
            missingItems = missing
        )
    }

    private fun readError(conn: HttpURLConnection): String {
        return try {
            val es = conn.errorStream ?: return ""
            BufferedReader(InputStreamReader(es, Charsets.UTF_8)).use(BufferedReader::readText).take(260)
        } catch (_: Exception) {
            ""
        }
    }
}
