/* Default channel profiles, 5-section QA checklist, verdict engine & Arabic report formatter */
(function (global) {
  'use strict';

  const DEFAULT_CHANNELS = [
    {
      id: 'kabsoula',
      name: 'الكبسولة',
      language: 'ar-EG',
      languageLabel: 'مصري طبيعي',
      primaryColor: '#10b981',
      secondaryColor: '#0f172a',
      accentColor: '#34d399',
      requiresMedicalSource: true,
      hasNursePatientDialogueRule: false,
      defaultFormat: 'short',
      logoDataUrl: null,
      notes: 'قناة طبية/توعوية بالمصري الطبيعي — لا يُمنح PASS لو معلومة طبية مهمة غير موثقة بمصدر.'
    },
    {
      id: 'pflege_klar',
      name: 'Pflege Klar',
      language: 'de-DE',
      languageLabel: 'ألماني واضح (Deutsch)',
      primaryColor: '#38bdf8',
      secondaryColor: '#0c2340',
      accentColor: '#7dd3fc',
      requiresMedicalSource: true,
      hasNursePatientDialogueRule: true,
      defaultFormat: 'short',
      logoDataUrl: null,
      notes: 'محتوى تمريضي/طبي بالألماني — مصدر طبي إلزامي عند الشك، وحوار الممرض والمريض بدون موسيقى.'
    },
    {
      id: 'general_ar',
      name: 'قناة عربي عامة',
      language: 'ar-EG',
      languageLabel: 'مصري طبيعي',
      primaryColor: '#f59e0b',
      secondaryColor: '#18181b',
      accentColor: '#fbbf24',
      requiresMedicalSource: false,
      hasNursePatientDialogueRule: false,
      defaultFormat: 'short',
      logoDataUrl: null,
      notes: 'قالب عام قابل للتعديل لأي قناة عربية أخرى.'
    }
  ];

  const CHECKLIST_SECTIONS = [
    {
      id: 'content',
      title: '1. المحتوى',
      subtitle: 'الهوك، الدقة، الفهم، والمصدر الطبي',
      items: [
        {
          id: 'c_hook_3s',
          title: 'أول 3 ثواني واضحة',
          desc: 'واضح فيهم الفيديو عن إيه وليه المشاهد يكمل.',
          allowNA: false
        },
        {
          id: 'c_accuracy',
          title: 'المعلومة صحيحة والشرح مفهوم',
          desc: 'مفيش مغالطة أو تعقيد غير مبرر، والرسالة واصلة بسهولة.',
          allowNA: false
        },
        {
          id: 'c_solution',
          title: 'لو الفيديو بيعرض مشكلة يبقى فيه حل واضح',
          desc: 'حدد «غير مطلوب» فقط لو الفيديو مش مبني على عرض مشكلة.',
          allowNA: true
        },
        {
          id: 'c_medical_source',
          title: 'تأكيد المصدر الطبي (الكبسولة / Pflege Klar)',
          desc: 'لو فيه معلومة طبية مهمة مش متأكد منها، لا تمنح PASS وانتظر المصدر.',
          allowNA: true,
          medicalGate: true
        }
      ]
    },
    {
      id: 'visuals',
      title: '2. الصورة',
      subtitle: 'المطابقة، العنصر البشري، والمقاس',
      items: [
        {
          id: 'v_sync_meaning',
          title: 'كل لقطة بتشرح الكلام في نفس اللحظة',
          desc: 'مفيش لقطات عامة مالهاش علاقة باللي بيتقال وقتها.',
          allowNA: false
        },
        {
          id: 'v_human_motion',
          title: 'عنصر بشري وحركة حقيقية جوه المشهد',
          desc: 'مش مجرد كروت ثابتة وزوم فقط.',
          allowNA: false
        },
        {
          id: 'v_fullscreen_spec',
          title: 'الفيديو مالي الشاشة وبالمقاس المطلوب',
          desc: 'شورت/ريل: 9:16 و1080p — حلقة طويلة: 16:9.',
          allowNA: false,
          linkedToTech: true
        },
        {
          id: 'v_intro_outro',
          title: 'المقدمة والخاتمة المعتمدين (للحلقة الطويلة)',
          desc: 'مطلوب فقط للحلقة الطويلة 16:9.',
          allowNA: true,
          longOnly: true
        }
      ]
    },
    {
      id: 'audio',
      title: '3. الصوت',
      subtitle: 'النطق، التزامن، والموسيقى',
      items: [
        {
          id: 'a_pronunciation',
          title: 'النطق سليم وطبيعي (سمعته بنفسي)',
          desc: 'مصري طبيعي في القنوات العربي، وألماني سليم في Pflege Klar.',
          allowNA: false
        },
        {
          id: 'a_no_clip_sync',
          title: 'مفيش كلمة مقطوعة أو صوت مش راكب على المشهد',
          desc: 'المخارج كاملة والتزامن مضبوط من البداية للنهاية.',
          allowNA: false
        },
        {
          id: 'a_music_ducking',
          title: 'الموسيقى مسموعة بس بتوطى تحت الكلام',
          desc: 'لا تطغى على الصوت البشري؛ اختر «غير مطلوب» لو الفيديو كله بدون موسيقى.',
          allowNA: true
        },
        {
          id: 'a_nurse_patient_nomusic',
          title: 'حوار الممرض والمريض من غير موسيقى',
          desc: 'شرط إلزامي لو الفيديو فيه حوار بين ممرض ومريض.',
          allowNA: true,
          nurseRule: true
        }
      ]
    },
    {
      id: 'text_brand',
      title: '4. الكتابة والهوية',
      subtitle: 'القراءة، مكان النص، اللوجو، الغلاف والكابشن',
      items: [
        {
          id: 't_readable_pos',
          title: 'النص مقروء على الموبايل، تحت وفي النص، بدون عنوان ثابت فوق',
          desc: 'حجم واضح وتباين كويس ومكان آمن من واجهة المنصة.',
          allowNA: false
        },
        {
          id: 't_logo_colors',
          title: 'اللوجو فوق شمال وبألوان القناة',
          desc: 'مفيش شعار مقصوص أو ألوان مخالفة لهوية القناة.',
          allowNA: false
        },
        {
          id: 't_typos_crop',
          title: 'مفيش كلمة غلط أو كتابة مقصوصة',
          desc: 'مراجعة إملائية وبصرية لكل النصوص الظاهرة.',
          allowNA: false
        },
        {
          id: 't_cover_caption',
          title: 'الغلاف والكابشن مناسبين',
          desc: 'راجع الغلاف والكابشن لو مطلوبين للنشر.',
          allowNA: true
        }
      ]
    },
    {
      id: 'pre_publish',
      title: '5. قبل النشر',
      subtitle: 'الحقوق، علامة الـAI، النسخة الصح، وفحص المنصة',
      items: [
        {
          id: 'p_rights',
          title: 'حقوق اللقطات والصوت والموسيقى متأكد منها',
          desc: 'مفيش محتوى محمي بدون ترخيص أو مصدر غير مضمون.',
          allowNA: false
        },
        {
          id: 'p_ai_label',
          title: 'علامة الـAI موجودة لو مطلوبة',
          desc: 'اختر «غير مطلوب» لو مفيش محتوى مولّد/معدل يستلزم الإفصاح.',
          allowNA: true
        },
        {
          id: 'p_right_version',
          title: 'النسخة الصح ومش فيديو مكرر',
          desc: 'متوافق مع بصمة الملف وسجل المراجعات.',
          allowNA: false
        },
        {
          id: 'p_platform_check',
          title: 'فحص المنصة اتعمل فعلاً',
          desc: 'لو فحص المنصة لسه ماتعملش، اتركه «غير متفحص» ليظهر في «المراجعة ناقصة».',
          allowNA: false,
          platformGate: true
        }
      ]
    }
  ];

  function formatTime(seconds) {
    if (!Number.isFinite(seconds) || seconds < 0) return '00:00';
    const total = Math.floor(seconds);
    const hrs = Math.floor(total / 3600);
    const mins = Math.floor((total % 3600) / 60);
    const secs = total % 60;
    const mm = String(mins).padStart(2, '0');
    const ss = String(secs).padStart(2, '0');
    return hrs > 0 ? `${hrs}:${mm}:${ss}` : `${mm}:${ss}`;
  }

  function formatBytes(bytes) {
    if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
    const units = ['B', 'KB', 'MB', 'GB'];
    const i = Math.min(units.length - 1, Math.floor(Math.log(bytes) / Math.log(1024)));
    return `${(bytes / Math.pow(1024, i)).toFixed(i === 0 ? 0 : 1)} ${units[i]}`;
  }

  function evaluateTechSpecs(meta, format) {
    if (!meta || !meta.width || !meta.height) {
      return { status: 'missing', summary: 'لم تُقرأ أبعاد الفيديو بعد', issues: [] };
    }
    const w = meta.width;
    const h = meta.height;
    const ratio = w / h;
    const issues = [];
    let isFullHd = false;
    let isRatioOk = false;

    if (format === 'short') {
      isRatioOk = Math.abs(ratio - (9 / 16)) <= 0.04;
      isFullHd = w >= 1080 && h >= 1920;
      if (!isRatioOk) {
        issues.push(`النسبة الفعلية ${w}×${h} ليست 9:16 المطلوبة للشورت/الريل.`);
      }
      if (!isFullHd) {
        issues.push(`الدقة الفعلية ${w}×${h} أقل من 1080p رأسي (1080×1920).`);
      }
    } else {
      isRatioOk = Math.abs(ratio - (16 / 9)) <= 0.04;
      isFullHd = w >= 1920 && h >= 1080;
      if (!isRatioOk) {
        issues.push(`النسبة الفعلية ${w}×${h} ليست 16:9 المطلوبة للحلقة الطويلة.`);
      }
      if (!isFullHd) {
        issues.push(`الدقة الفعلية ${w}×${h} أقل من 1080p أفقي (1920×1080).`);
      }
    }

    return {
      status: issues.length === 0 ? 'pass' : 'fail',
      isRatioOk,
      isFullHd,
      ratioText: `${(w / h).toFixed(2)}`,
      summary: issues.length === 0
        ? `مطابق للمقاس المطلوب (${w}×${h})`
        : issues.join(' '),
      issues
    };
  }

  function isItemRequired(item, channel, format) {
    if (item.longOnly && format !== 'long') return false;
    if (item.medicalGate && channel && channel.requiresMedicalSource) return true;
    if (item.nurseRule && channel && channel.hasNursePatientDialogueRule) return true;
    return true;
  }

  function isItemNAAllowed(item, channel, format) {
    if (item.longOnly && format === 'long') return false;
    if (item.medicalGate && channel && channel.requiresMedicalSource) return false;
    return Boolean(item.allowNA);
  }

  /**
   * Computes verdict strictly following the user's rules:
   * - 'needs_fix' («محتاج تعديل») if any impactful defect exists (failed item or blocking issue)
   * - 'incomplete' («المراجعة ناقصة») if watched < full with sound, medical source pending,
   *    platform check not done, or any required check is still unchecked
   * - 'pass' («PASS») ONLY when every required check passes and full video was watched with sound
   */
  function computeVerdict(state, channel) {
    const missing = [];
    const fixes = [];
    const notes = [];
    const format = state.format || 'short';
    const hasVideo = Boolean(state.video && state.video.duration > 0);

    if (!hasVideo) {
      missing.push('لم يتم فتح ملف الفيديو نفسه بعد.');
    }

    if (hasVideo) {
      if (state.watchPercent < 98) {
        missing.push(`الفيديو لم يُشاهد بالكامل بالصوت (المُشاهد فعلياً بالصوت: ${Math.round(state.watchPercent)}%).`);
      }
      if (!state.hookWatchedWithSound) {
        missing.push('أول 3 ثواني لم تُشاهد بالصوت بعد.');
      }
      if (state.everMutedDuringWatch && state.mutedSegmentsCount > 0) {
        missing.push(`توجد أجزاء تم تشغيلها بدون صوت (${state.mutedSegmentsCount} ثانية مكتومة لم تُعَد بالصوت).`);
      }
    }

    const tech = evaluateTechSpecs(state.video, format);
    if (hasVideo && tech.status === 'fail') {
      fixes.push({
        time: 0,
        label: '00:00',
        section: 'الصورة / المقاس',
        text: tech.summary,
        source: 'tech'
      });
    }

    const checks = state.checks || {};
    for (const section of CHECKLIST_SECTIONS) {
      for (const item of section.items) {
        const required = isItemRequired(item, channel, format);
        if (!required) continue;

        const val = checks[item.id] || 'unchecked';
        if (val === 'fail') {
          const matchingIssues = (state.issues || []).filter(
            (x) => x.severity === 'fix' && x.checkId === item.id
          );
          if (matchingIssues.length === 0) {
            fixes.push({
              time: null,
              label: 'غير محدد',
              section: section.title,
              text: `${item.title} — يحتاج تحديد الدقيقة والثانية والمطلوب يتصلح.`,
              source: 'check'
            });
          }
        } else if (val === 'unchecked') {
          if (item.medicalGate && channel && channel.requiresMedicalSource) {
            missing.push(`المصدر الطبي غير مؤكد (${channel.name}) — انتظر المصدر قبل إعطاء PASS.`);
          } else if (item.platformGate) {
            missing.push('فحص المنصة لسه ما اتعملش.');
          } else {
            missing.push(`${section.title}: ${item.title}`);
          }
        } else if (val === 'na') {
          if (!isItemNAAllowed(item, channel, format)) {
            missing.push(`${section.title}: ${item.title} (بند إلزامي لهذه القناة/الصيغة).`);
          }
        }
      }
    }

    if (channel && channel.requiresMedicalSource && state.medicalStatus === 'waiting_source') {
      missing.push(`في انتظار المصدر الطبي الموثوق (${channel.name}) قبل منح PASS.`);
    }

    for (const issue of state.issues || []) {
      if (issue.severity === 'fix') {
        fixes.push({
          time: issue.time,
          label: formatTime(issue.time),
          section: issue.category || 'ملاحظة تعديل',
          text: issue.text,
          source: 'manual'
        });
      } else {
        notes.push({
          time: issue.time,
          label: formatTime(issue.time),
          section: issue.category || 'لمسة شكلية',
          text: issue.text
        });
      }
    }

    fixes.sort((a, b) => (a.time ?? 999999) - (b.time ?? 999999));
    notes.sort((a, b) => (a.time ?? 999999) - (b.time ?? 999999));

    let code = 'pass';
    let label = 'PASS';
    let subtitle = 'كل الفحوص المطلوبة عدّت للنسخة دي بالذات.';

    if (fixes.length > 0) {
      code = 'needs_fix';
      label = 'محتاج تعديل';
      subtitle = `يوجد ${fixes.length} عيب مؤثر يحتاج إصلاح قبل الـPASS.`;
    } else if (missing.length > 0) {
      code = 'incomplete';
      label = 'المراجعة ناقصة';
      subtitle = `توجد ${missing.length} نقطة أساسية لسه ما اتفحصتش أو ناقصة.`;
    }

    return { code, label, subtitle, missing, fixes, notes, tech };
  }

  function buildTextReport(state, channel, verdict) {
    const lines = [];
    const now = new Date();
    const dateStr = now.toLocaleString('ar-EG', { dateStyle: 'medium', timeStyle: 'short' });

    lines.push(`═══ تقرير مراجعة الفيديو ═══`);
    lines.push(`الحكم: ${verdict.label}`);
    lines.push(`التاريخ: ${dateStr}`);
    lines.push(`القناة: ${channel ? channel.name : 'غير محددة'} (${channel ? channel.languageLabel : ''})`);
    lines.push(`النوع: ${state.format === 'long' ? 'حلقة طويلة (16:9)' : 'شورت / ريل (9:16)'}`);

    if (state.video) {
      lines.push(`اسم الملف: ${state.video.name}`);
      lines.push(`الحجم: ${formatBytes(state.video.size)} | المدة: ${formatTime(state.video.duration)} | الأبعاد: ${state.video.width}×${state.video.height}`);
      lines.push(`البصمة (${state.video.hashMethod || 'SHA-256'}): ${state.video.hash || 'غير محسوبة'}`);
      lines.push(`المشاهدة بالصوت: ${Math.round(state.watchPercent)}% | أول 3 ثواني بالصوت: ${state.hookWatchedWithSound ? 'نعم' : 'لا'}`);
    } else {
      lines.push(`الملف: لم يُفتح بعد`);
    }

    if (state.medicalSourceText && state.medicalSourceText.trim()) {
      lines.push(`المصدر الطبي: ${state.medicalSourceText.trim()}`);
    } else if (channel && channel.requiresMedicalSource) {
      lines.push(`المصدر الطبي: ${state.medicalStatus === 'confirmed' ? 'تم التأكيد' : 'غير موثق / في الانتظار'}`);
    }

    if (state.captionText && state.captionText.trim()) {
      lines.push(`الكابشن المراجع (${state.captionText.trim().length} حرف): ${state.captionText.trim()}`);
    }

    lines.push('');
    if (verdict.fixes.length > 0) {
      lines.push(`▸ العيوب المطلوب تعديلها (${verdict.fixes.length}):`);
      for (const f of verdict.fixes) {
        lines.push(`  • [${f.label}] (${f.section}) ${f.text}`);
      }
      lines.push('');
    }

    if (verdict.missing.length > 0) {
      lines.push(`▸ البنود الناقصة (${verdict.missing.length}):`);
      for (const m of verdict.missing) {
        lines.push(`  • ${m}`);
      }
      lines.push('');
    }

    if (verdict.notes.length > 0) {
      lines.push(`▸ ملاحظات شكلية (لا توقف الفيديو) (${verdict.notes.length}):`);
      for (const n of verdict.notes) {
        lines.push(`  • [${n.label}] (${n.section}) ${n.text}`);
      }
      lines.push('');
    }

    if (verdict.code === 'pass') {
      lines.push(`تنبيه: الـPASS خاص بهذه النسخة فقط (حسب البصمة أعلاه)، ولا يسري على أي نسخة بعدها، ولا يعني أن الفيديو تم جدولته للنشر.`);
    } else {
      lines.push(`تنبيه: فحص المنصة وحقوق النشر والمعلومات الطبية يُسجَّل كما فُحص فعلاً دون افتراض.`);
    }

    return lines.join('\n');
  }

  global.VideoQAData = {
    DEFAULT_CHANNELS,
    CHECKLIST_SECTIONS,
    formatTime,
    formatBytes,
    evaluateTechSpecs,
    isItemRequired,
    isItemNAAllowed,
    computeVerdict,
    buildTextReport
  };
})(window);
