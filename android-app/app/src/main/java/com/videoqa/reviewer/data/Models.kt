package com.videoqa.reviewer.data

import kotlin.math.abs

enum class VideoFormat(val label: String) {
    SHORT("شورت / ريل 9:16"),
    LONG("حلقة طويلة 16:9")
}

enum class CheckState(val label: String) {
    UNCHECKED("لسه"),
    PASS("تمام"),
    FAIL("عيب"),
    NA("غير مطلوب")
}

enum class IssueSeverity(val label: String) {
    FIX("عيب مؤثر"),
    NOTE("ملاحظة شكلية")
}

enum class VerdictCode(val label: String) {
    PASS("PASS"),
    NEEDS_FIX("محتاج تعديل"),
    INCOMPLETE("المراجعة ناقصة")
}

data class ChannelProfile(
    val id: String,
    val name: String,
    val languageLabel: String,
    val primaryColorHex: Long,
    val requiresMedicalSource: Boolean,
    val hasNursePatientDialogueRule: Boolean,
    val defaultFormat: VideoFormat = VideoFormat.SHORT
)

data class ChecklistItemDef(
    val id: String,
    val sectionTitle: String,
    val title: String,
    val description: String,
    val allowNA: Boolean = false,
    val medicalGate: Boolean = false,
    val nurseRule: Boolean = false,
    val longOnly: Boolean = false,
    val platformGate: Boolean = false,
    val linkedToTech: Boolean = false
)

data class VideoMetadata(
    val uriString: String,
    val fileName: String,
    val fileSizeBytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val sha256: String
)

data class ReviewIssue(
    val id: String,
    val severity: IssueSeverity,
    val timeSec: Int,
    val checkId: String?,
    val category: String,
    val text: String
)

data class SavedReview(
    val id: String,
    val createdAtMs: Long,
    val channelName: String,
    val format: VideoFormat,
    val fileName: String,
    val sha256: String,
    val watchPercent: Int,
    val verdict: VerdictCode,
    val reportText: String
)

data class VerdictResult(
    val code: VerdictCode,
    val subtitle: String,
    val fixes: List<String>,
    val missing: List<String>,
    val notes: List<String>
)

object QAData {
    val defaultChannels = listOf(
        ChannelProfile(
            id = "kabsoula",
            name = "الكبسولة",
            languageLabel = "مصري طبيعي",
            primaryColorHex = 0xFF10B981,
            requiresMedicalSource = true,
            hasNursePatientDialogueRule = false
        ),
        ChannelProfile(
            id = "pflege_klar",
            name = "Pflege Klar",
            languageLabel = "ألماني واضح (Deutsch)",
            primaryColorHex = 0xFF38BDF8,
            requiresMedicalSource = true,
            hasNursePatientDialogueRule = true
        ),
        ChannelProfile(
            id = "general_ar",
            name = "قناة عربي عامة",
            languageLabel = "مصري طبيعي",
            primaryColorHex = 0xFFF59E0B,
            requiresMedicalSource = false,
            hasNursePatientDialogueRule = false
        )
    )

    val checklistItems = listOf(
        // 1. المحتوى
        ChecklistItemDef("c_hook_3s", "1. المحتوى", "أول 3 ثواني واضحة", "واضح فيهم الفيديو عن إيه وليه أكمل."),
        ChecklistItemDef("c_accuracy", "1. المحتوى", "المعلومة صحيحة والشرح مفهوم", "الشرح بسيط وواضح بدون مغالطات."),
        ChecklistItemDef("c_solution", "1. المحتوى", "لو الفيديو بيعرض مشكلة فيه حل واضح", "اختر غير مطلوب لو مفيش مشكلة.", allowNA = true),
        ChecklistItemDef("c_medical_source", "1. المحتوى", "المصدر الطبي مؤكد (الكبسولة / Pflege Klar)", "انتظر المصدر قبل منح PASS.", allowNA = true, medicalGate = true),
        // 2. الصورة
        ChecklistItemDef("v_sync_meaning", "2. الصورة", "كل لقطة بتشرح الكلام في نفس اللحظة", "مفيش لقطات عامة منفصلة عن الكلام."),
        ChecklistItemDef("v_human_motion", "2. الصورة", "عنصر بشري وحركة حقيقية جوه المشهد", "مش كروت ثابتة وزوم فقط."),
        ChecklistItemDef("v_fullscreen_spec", "2. الصورة", "الفيديو مالي الشاشة وبالمقاس المطلوب", "9:16 و1080p للشورت، 16:9 للطويل.", linkedToTech = true),
        ChecklistItemDef("v_intro_outro", "2. الصورة", "المقدمة والخاتمة المعتمدين", "مطلوب للحلقة الطويلة 16:9.", allowNA = true, longOnly = true),
        // 3. الصوت
        ChecklistItemDef("a_pronunciation", "3. الصوت", "النطق سليم وطبيعي (سمعته بنفسي)", "مصري طبيعي في العربي، وألماني في Pflege Klar."),
        ChecklistItemDef("a_no_clip_sync", "3. الصوت", "مفيش كلمة مقطوعة أو صوت مش راكب", "المخارج كاملة والتزامن سليم."),
        ChecklistItemDef("a_music_ducking", "3. الصوت", "الموسيقى مسموعة وبتوطى تحت الكلام", "غير مطلوب لو بدون موسيقى.", allowNA = true),
        ChecklistItemDef("a_nurse_patient_nomusic", "3. الصوت", "حوار الممرض والمريض من غير موسيقى", "إلزامي لو فيه حوار ممرض ومريض.", allowNA = true, nurseRule = true),
        // 4. الكتابة والهوية
        ChecklistItemDef("t_readable_pos", "4. الكتابة والهوية", "النص مقروء، تحت وفي النص، بدون عنوان ثابت فوق", "مريح للقراءة على الموبايل."),
        ChecklistItemDef("t_logo_colors", "4. الكتابة والهوية", "اللوجو فوق شمال وبألوان القناة", "مطابق لهوية القناة."),
        ChecklistItemDef("t_typos_crop", "4. الكتابة والهوية", "مفيش كلمة غلط أو كتابة مقصوصة", "راجع كل النصوص على الشاشة."),
        ChecklistItemDef("t_cover_caption", "4. الكتابة والهوية", "الغلاف والكابشن مناسبين", "لو مطلوبين للنشر.", allowNA = true),
        // 5. قبل النشر
        ChecklistItemDef("p_rights", "5. قبل النشر", "حقوق اللقطات والصوت والموسيقى", "ترخيص ومصدر مضمون."),
        ChecklistItemDef("p_ai_label", "5. قبل النشر", "علامة الـAI موجودة لو مطلوبة", "اختر غير مطلوب لو مش مطلوبة.", allowNA = true),
        ChecklistItemDef("p_right_version", "5. قبل النشر", "النسخة الصح ومش فيديو مكرر", "مطابق لبصمة الملف والسجل."),
        ChecklistItemDef("p_platform_check", "5. قبل النشر", "فحص المنصة اتعمل فعلاً", "لو لسه ماتعملش سيبه «لسه».", platformGate = true)
    )

    fun formatTime(totalSeconds: Int): String {
        val s = totalSeconds.coerceAtLeast(0)
        val m = s / 60
        val rem = s % 60
        return "%02d:%02d".format(m, rem)
    }

    fun isRequired(item: ChecklistItemDef, channel: ChannelProfile, format: VideoFormat): Boolean {
        if (item.longOnly && format != VideoFormat.LONG) return false
        return true
    }

    fun isNAAllowed(item: ChecklistItemDef, channel: ChannelProfile, format: VideoFormat): Boolean {
        if (item.longOnly && format == VideoFormat.LONG) return false
        if (item.medicalGate && channel.requiresMedicalSource) return false
        return item.allowNA
    }

    fun evaluateTech(video: VideoMetadata?, format: VideoFormat): List<String> {
        if (video == null || video.width <= 0 || video.height <= 0) return emptyList()
        val ratio = video.width.toDouble() / video.height.toDouble()
        val errs = mutableListOf<String>()
        if (format == VideoFormat.SHORT) {
            if (abs(ratio - (9.0 / 16.0)) > 0.04) errs += "النسبة ${video.width}×${video.height} ليست 9:16 للشورت/الريل."
            if (video.width < 1080 || video.height < 1920) errs += "الدقة ${video.width}×${video.height} أقل من 1080×1920."
        } else {
            if (abs(ratio - (16.0 / 9.0)) > 0.04) errs += "النسبة ${video.width}×${video.height} ليست 16:9 للحلقة الطويلة."
            if (video.width < 1920 || video.height < 1080) errs += "الدقة ${video.width}×${video.height} أقل من 1920×1080."
        }
        return errs
    }

    fun computeVerdict(
        video: VideoMetadata?,
        channel: ChannelProfile,
        format: VideoFormat,
        watchPercent: Int,
        hookWatchedWithSound: Boolean,
        medicalWaitingSource: Boolean,
        checks: Map<String, CheckState>,
        issues: List<ReviewIssue>
    ): VerdictResult {
        val fixes = mutableListOf<String>()
        val missing = mutableListOf<String>()
        val notes = mutableListOf<String>()

        if (video == null) {
            missing += "لم يُفتح ملف الفيديو النهائي بعد."
        } else {
            if (watchPercent < 98) missing += "الفيديو لم يُشاهد بالكامل بالصوت (${watchPercent}%)."
            if (!hookWatchedWithSound) missing += "أول 3 ثواني لم تُشاهد بالصوت بعد."
            evaluateTech(video, format).forEach { fixes += "[00:00] $it" }
        }

        if (channel.requiresMedicalSource && medicalWaitingSource) {
            missing += "في انتظار المصدر الطبي (${channel.name}) قبل منح PASS."
        }

        for (item in checklistItems) {
            if (!isRequired(item, channel, format)) continue
            val st = checks[item.id] ?: CheckState.UNCHECKED
            when (st) {
                CheckState.FAIL -> {
                    val hasManual = issues.any { it.severity == IssueSeverity.FIX && it.checkId == item.id }
                    if (!hasManual) fixes += "[غير محدد] ${item.sectionTitle}: ${item.title} — حدد الدقيقة والثانية."
                }
                CheckState.UNCHECKED -> {
                    if (item.platformGate) missing += "فحص المنصة لسه ما اتعملش."
                    else if (item.medicalGate && channel.requiresMedicalSource) missing += "المصدر الطبي غير مؤكد (${channel.name})."
                    else missing += "${item.sectionTitle}: ${item.title}"
                }
                CheckState.NA -> {
                    if (!isNAAllowed(item, channel, format)) {
                        missing += "${item.sectionTitle}: ${item.title} (بند إلزامي)."
                    }
                }
                CheckState.PASS -> Unit
            }
        }

        issues.sortedBy { it.timeSec }.forEach { iss ->
            val line = "[${formatTime(iss.timeSec)}] (${iss.category}) ${iss.text}"
            if (iss.severity == IssueSeverity.FIX) fixes += line else notes += line
        }

        return when {
            fixes.isNotEmpty() -> VerdictResult(VerdictCode.NEEDS_FIX, "يوجد ${fixes.size} عيب مؤثر يحتاج تعديل.", fixes, missing, notes)
            missing.isNotEmpty() -> VerdictResult(VerdictCode.INCOMPLETE, "يوجد ${missing.size} بند أساسي ناقص.", fixes, missing, notes)
            else -> VerdictResult(VerdictCode.PASS, "كل الفحوص المطلوبة عدّت للنسخة دي بالذات.", fixes, missing, notes)
        }
    }

    fun buildReport(
        video: VideoMetadata?,
        channel: ChannelProfile,
        format: VideoFormat,
        watchPercent: Int,
        medicalSource: String,
        captionText: String,
        verdict: VerdictResult
    ): String = buildString {
        appendLine("═══ تقرير مراجعة الفيديو ═══")
        appendLine("الحكم: ${verdict.code.label}")
        appendLine("القناة: ${channel.name} (${channel.languageLabel})")
        appendLine("النوع: ${format.label}")
        if (video != null) {
            appendLine("الملف: ${video.fileName}")
            appendLine("الأبعاد: ${video.width}×${video.height} | المدة: ${formatTime((video.durationMs / 1000).toInt())}")
            appendLine("SHA-256: ${video.sha256}")
            appendLine("المشاهدة بالصوت: $watchPercent%")
        }
        if (medicalSource.isNotBlank()) appendLine("المصدر الطبي: $medicalSource")
        if (captionText.isNotBlank()) appendLine("الكابشن (${captionText.length} حرف): $captionText")
        if (verdict.fixes.isNotEmpty()) {
            appendLine("\n▸ مطلوب تعديل:")
            verdict.fixes.forEach { appendLine("• $it") }
        }
        if (verdict.missing.isNotEmpty()) {
            appendLine("\n▸ المراجعة ناقصة:")
            verdict.missing.forEach { appendLine("• $it") }
        }
        if (verdict.notes.isNotEmpty()) {
            appendLine("\n▸ ملاحظات شكلية (لا توقف الفيديو):")
            verdict.notes.forEach { appendLine("• $it") }
        }
        if (verdict.code == VerdictCode.PASS) {
            appendLine("\nتنبيه: الـPASS خاص بهذه النسخة فقط (حسب بصمة SHA-256) ولا يعني أن الفيديو اتجدول.")
        }
    }
}
