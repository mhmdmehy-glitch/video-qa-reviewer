/* Main controller for Video QA Reviewer (Android PWA) */
(function () {
  'use strict';

  const {
    DEFAULT_CHANNELS,
    CHECKLIST_SECTIONS,
    formatTime,
    formatBytes,
    evaluateTechSpecs,
    isItemRequired,
    isItemNAAllowed,
    computeVerdict,
    buildTextReport
  } = window.VideoQAData;

  const DB = window.VideoQADB;

  const state = {
    channels: [],
    channelId: 'kabsoula',
    format: 'short',
    video: null, // { name, size, type, lastModified, duration, width, height, hash, hashMethod }
    videoObjectUrl: null,
    coverDataUrl: null,
    captionText: '',
    medicalStatus: 'waiting_source', // 'confirmed' | 'waiting_source'
    medicalSourceText: '',
    checks: {}, // itemId -> 'unchecked' | 'pass' | 'fail' | 'na'
    issues: [], // [{ id, severity, time, category, checkId, text, thumbDataUrl }]
    buckets: [], // 0 unwatched, 1 muted, 2 with sound
    watchPercent: 0,
    hookWatchedWithSound: false,
    everMutedDuringWatch: false,
    mutedSegmentsCount: 0,
    overlays: { logo: true, caption: true, top: true, brand: true },
    draftSaveTimer: null,
    pendingIssueCheckId: null,
    pendingIssueThumb: null,
    pendingChannelLogo: null,
    audioCtx: null,
    analyser: null,
    audioRaf: null,
    lastPlayTime: 0,
    lastWallTime: 0,
    playbackRate: 1,
    reviews: []
  };

  const $ = (id) => document.getElementById(id);

  function esc(str) {
    return String(str == null ? '' : str)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }

  function showToast(msg, ms = 2600) {
    const t = $('toast');
    t.textContent = msg;
    t.classList.remove('hidden');
    clearTimeout(showToast._timer);
    showToast._timer = setTimeout(() => t.classList.add('hidden'), ms);
  }

  function getChannel() {
    return state.channels.find((c) => c.id === state.channelId) || state.channels[0] || DEFAULT_CHANNELS[0];
  }

  function parseTimeInput(str) {
    const raw = String(str || '').trim();
    if (!raw) return 0;
    if (/^\d+(\.\d+)?$/.test(raw)) return Math.max(0, Number(raw));
    const parts = raw.split(':').map((p) => Number(p));
    if (parts.some((n) => Number.isNaN(n))) return 0;
    if (parts.length === 2) return Math.max(0, parts[0] * 60 + parts[1]);
    if (parts.length === 3) return Math.max(0, parts[0] * 3600 + parts[1] * 60 + parts[2]);
    return 0;
  }

  function resetChecksForNewVideo() {
    state.checks = {};
    for (const s of CHECKLIST_SECTIONS) {
      for (const item of s.items) {
        state.checks[item.id] = 'unchecked';
      }
    }
    state.issues = [];
    state.buckets = [];
    state.watchPercent = 0;
    state.hookWatchedWithSound = false;
    state.everMutedDuringWatch = false;
    state.mutedSegmentsCount = 0;
    state.medicalStatus = 'waiting_source';
    state.medicalSourceText = '';
    state.lastPlayTime = 0;
    state.lastWallTime = 0;
  }

  function applyBrandTheme() {
    const ch = getChannel();
    document.documentElement.style.setProperty('--brand', ch.primaryColor || '#10b981');
    $('headerBrandDot').style.background = `linear-gradient(135deg, ${ch.primaryColor || '#10b981'}, #0ea5e9)`;
    const fmtLabel = state.format === 'long' ? '16:9 حلقة طويلة' : '9:16 شورت/ريل';
    $('headerSubtitle').textContent = `${ch.name} • ${ch.languageLabel} • ${fmtLabel}`;

    const logoZone = $('ovLogoZone');
    if (ch.logoDataUrl) {
      logoZone.innerHTML = `<img src="${ch.logoDataUrl}" alt="شعار القناة" />`;
    } else {
      logoZone.innerHTML = `اللوجو<br/>فوق شمال`;
    }
    $('ovLogoZone').style.borderColor = ch.primaryColor || '#10b981';
    $('ovBrandStrip').style.background = ch.primaryColor || '#10b981';
  }

  function syncOverlayVisibility() {
    const v = $('videoPlayer');
    const t = v.currentTime || 0;
    $('ovLogoZone').classList.toggle('hidden', !state.overlays.logo);
    $('ovCaptionZone').classList.toggle('hidden', !state.overlays.caption);
    $('ovTopForbidden').classList.toggle('hidden', !state.overlays.top);
    $('ovBrandStrip').classList.toggle('hidden', !state.overlays.brand);
    $('ovHookPill').classList.toggle('hidden', !(state.video && t >= 0 && t < 3.1));
  }

  /* ---- Hashing / Fingerprinting ---- */
  function bufferToHex(buf) {
    const bytes = new Uint8Array(buf);
    let out = '';
    for (let i = 0; i < bytes.length; i++) {
      out += bytes[i].toString(16).padStart(2, '0');
    }
    return out;
  }

  async function fallbackFastHash(bytes, extraTag) {
    // 64-bit FNV-1a style double mix for environments without SubtleCrypto
    let h1 = 0x811c9dc5;
    let h2 = 0x9e3779b9;
    const str = extraTag || '';
    for (let i = 0; i < str.length; i++) {
      h1 ^= str.charCodeAt(i);
      h1 = Math.imul(h1, 0x01000193);
      h2 ^= str.charCodeAt(i) + i;
      h2 = Math.imul(h2, 0x85ebca6b);
    }
    const step = Math.max(1, Math.floor(bytes.length / 262144));
    for (let i = 0; i < bytes.length; i += step) {
      h1 ^= bytes[i];
      h1 = Math.imul(h1, 0x01000193);
      h2 ^= bytes[i] ^ (i & 0xff);
      h2 = Math.imul(h2, 0x85ebca6b);
    }
    return (h1 >>> 0).toString(16).padStart(8, '0') + (h2 >>> 0).toString(16).padStart(8, '0');
  }

  async function computeFileFingerprint(file) {
    const MAX_FULL_SHA = 120 * 1024 * 1024; // 120MB safe mobile RAM limit
    const canSubtle = Boolean(window.crypto && window.crypto.subtle && window.crypto.subtle.digest);

    try {
      if (canSubtle && file.size <= MAX_FULL_SHA) {
        const buf = await file.arrayBuffer();
        const digest = await crypto.subtle.digest('SHA-256', buf);
        return { hash: bufferToHex(digest), method: 'SHA-256 كامل' };
      }

      // Sampled fingerprint across 5 slices for huge files
      const sliceLen = 2 * 1024 * 1024;
      const positions = [
        0,
        Math.floor(file.size * 0.25),
        Math.floor(file.size * 0.5),
        Math.floor(file.size * 0.75),
        Math.max(0, file.size - sliceLen)
      ];
      const chunks = [];
      let total = 0;
      const metaTag = new TextEncoder().encode(`${file.size}:${file.lastModified}:${file.name}`);
      chunks.push(metaTag);
      total += metaTag.byteLength;

      for (const pos of positions) {
        const end = Math.min(file.size, pos + sliceLen);
        if (end > pos) {
          const ab = new Uint8Array(await file.slice(pos, end).arrayBuffer());
          chunks.push(ab);
          total += ab.byteLength;
        }
      }
      const merged = new Uint8Array(total);
      let off = 0;
      for (const c of chunks) {
        merged.set(c, off);
        off += c.byteLength;
      }

      if (canSubtle) {
        const digest = await crypto.subtle.digest('SHA-256', merged.buffer);
        return { hash: bufferToHex(digest), method: 'SHA-256 عيّنات (ملف كبير)' };
      }
      return {
        hash: await fallbackFastHash(merged, `${file.size}:${file.lastModified}`),
        method: 'بصمة سريعة (سياق HTTP غير آمن)'
      };
    } catch (err) {
      const tiny = new Uint8Array(await file.slice(0, Math.min(file.size, 65536)).arrayBuffer());
      return {
        hash: await fallbackFastHash(tiny, `${file.size}:${file.lastModified}:${file.name}`),
        method: 'بصمة بديلة'
      };
    }
  }

  /* ---- Draft Autosave ---- */
  function scheduleDraftSave() {
    if (!state.video || !state.video.hash) return;
    clearTimeout(state.draftSaveTimer);
    state.draftSaveTimer = setTimeout(async () => {
      try {
        await DB.put('drafts', {
          hash: state.video.hash,
          updatedAt: Date.now(),
          channelId: state.channelId,
          format: state.format,
          checks: state.checks,
          issues: state.issues,
          buckets: state.buckets,
          watchPercent: state.watchPercent,
          hookWatchedWithSound: state.hookWatchedWithSound,
          everMutedDuringWatch: state.everMutedDuringWatch,
          mutedSegmentsCount: state.mutedSegmentsCount,
          medicalStatus: state.medicalStatus,
          medicalSourceText: state.medicalSourceText,
          captionText: state.captionText
        });
      } catch (e) {
        console.warn('Draft save failed', e);
      }
    }, 450);
  }

  /* ---- Watch Coverage Engine ---- */
  function initBuckets(duration) {
    const count = Math.max(1, Math.ceil(duration));
    if (state.buckets.length !== count) {
      state.buckets = new Array(count).fill(0);
    }
    recalcWatchStats();
  }

  function recalcWatchStats() {
    const total = state.buckets.length;
    if (total === 0) {
      state.watchPercent = 0;
      state.hookWatchedWithSound = false;
      state.mutedSegmentsCount = 0;
      return;
    }
    let withSound = 0;
    let muted = 0;
    for (let i = 0; i < total; i++) {
      if (state.buckets[i] === 2) withSound++;
      else if (state.buckets[i] === 1) muted++;
    }
    state.watchPercent = (withSound / total) * 100;
    state.mutedSegmentsCount = muted;
    const hookNeed = Math.min(3, total);
    let hookOk = true;
    for (let i = 0; i < hookNeed; i++) {
      if (state.buckets[i] !== 2) {
        hookOk = false;
        break;
      }
    }
    state.hookWatchedWithSound = hookOk;
  }

  function drawCoverageBar() {
    const canvas = $('coverageCanvas');
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    const w = canvas.width;
    const h = canvas.height;
    ctx.clearRect(0, 0, w, h);
    ctx.fillStyle = '#1f2937';
    ctx.fillRect(0, 0, w, h);

    const total = state.buckets.length;
    if (total > 0) {
      const segW = w / total;
      for (let i = 0; i < total; i++) {
        const val = state.buckets[i];
        if (val === 0) continue;
        ctx.fillStyle = val === 2 ? '#10b981' : '#f59e0b';
        ctx.fillRect(i * segW, 0, Math.ceil(segW + 0.5), h);
      }
    }

    const v = $('videoPlayer');
    if (v.duration > 0) {
      const px = Math.min(w - 2, Math.max(0, (v.currentTime / v.duration) * w));
      ctx.fillStyle = '#ffffff';
      ctx.fillRect(px, 0, 2.5, h);
    }
  }

  function recordWatchTick() {
    const v = $('videoPlayer');
    if (!state.video || !v.duration || v.paused || v.ended) return;

    const nowWall = performance.now();
    const cur = v.currentTime;
    const dtPlay = cur - state.lastPlayTime;
    const dtWall = (nowWall - state.lastWallTime) / 1000;
    const audible = !v.muted && v.volume > 0.01;

    // Only credit continuous playback (reject big skips)
    if (dtPlay >= 0 && dtPlay <= Math.max(2.5, dtWall * v.playbackRate + 1.2)) {
      const startSec = Math.max(0, Math.floor(state.lastPlayTime));
      const endSec = Math.min(state.buckets.length - 1, Math.floor(cur));
      for (let s = startSec; s <= endSec; s++) {
        if (audible) {
          state.buckets[s] = 2;
        } else if (state.buckets[s] === 0) {
          state.buckets[s] = 1;
          state.everMutedDuringWatch = true;
        }
      }
      recalcWatchStats();
      scheduleDraftSave();
    }

    state.lastPlayTime = cur;
    state.lastWallTime = nowWall;
    updateAudioLabel();
    updateCoverageUI();
    syncOverlayVisibility();
    updateVerdictBanner();
  }

  function updateAudioLabel() {
    const v = $('videoPlayer');
    const lbl = $('audioStateLabel');
    if (v.muted || v.volume <= 0.01) {
      lbl.textContent = '🔇 الصوت مكتوم!';
      lbl.style.color = '#f87171';
    } else {
      lbl.textContent = `🔊 الصوت شغال (${Math.round(v.volume * 100)}%)`;
      lbl.style.color = '#34d399';
    }
  }

  function updateCoverageUI() {
    const v = $('videoPlayer');
    $('coverageText').textContent = `المشاهدة الفعلية بالصوت: ${Math.round(state.watchPercent)}%`;
    $('currentTimeLabel').textContent = `${formatTime(v.currentTime)} / ${formatTime(v.duration)}`;
    drawCoverageBar();
  }

  /* ---- Live Audio Level Meter ---- */
  function setupAudioMeter() {
    if (state.audioCtx) return;
    try {
      const AC = window.AudioContext || window.webkitAudioContext;
      if (!AC) return;
      const ctx = new AC();
      const src = ctx.createMediaElementSource($('videoPlayer'));
      const analyser = ctx.createAnalyser();
      analyser.fftSize = 256;
      src.connect(analyser);
      analyser.connect(ctx.destination);
      state.audioCtx = ctx;
      state.analyser = analyser;

      const data = new Uint8Array(analyser.frequencyBinCount);
      const tick = () => {
        if (!state.analyser) return;
        const v = $('videoPlayer');
        if (!v.paused && !v.ended) {
          analyser.getByteTimeDomainData(data);
          let sum = 0;
          for (let i = 0; i < data.length; i++) {
            const d = (data[i] - 128) / 128;
            sum += d * d;
          }
          const rms = Math.sqrt(sum / data.length);
          const pct = Math.min(100, Math.round(rms * 240));
          $('audioMeterFill').style.width = `${pct}%`;
          const db = rms > 0.0001 ? Math.round(20 * Math.log10(rms)) : -60;
          $('audioDbLabel').textContent = `${db}dB`;
        }
        state.audioRaf = requestAnimationFrame(tick);
      };
      state.audioRaf = requestAnimationFrame(tick);
    } catch (e) {
      // Gracefully skip audio meter if restricted
      console.warn('Audio meter unavailable', e);
    }
  }

  /* ---- Loading Video ---- */
  async function handleVideoFile(file) {
    if (!file) return;
    if (state.videoObjectUrl) {
      URL.revokeObjectURL(state.videoObjectUrl);
    }
    resetChecksForNewVideo();

    const url = URL.createObjectURL(file);
    state.videoObjectUrl = url;
    const v = $('videoPlayer');
    v.src = url;
    v.playbackRate = 1;
    state.playbackRate = 1;
    $('btnToggleSpeed').textContent = 'السرعة: 1× (موصى)';

    $('playerCard').classList.remove('hidden');
    $('fileMetaCard').classList.remove('hidden');
    $('versionAlert').innerHTML = `<div class="alert info">جاري قراءة أبعاد الفيديو وحساب البصمة الرقمية للنسخة...</div>`;

    const fpPromise = computeFileFingerprint(file);

    await new Promise((resolve) => {
      if (v.readyState >= 1) return resolve();
      v.onloadedmetadata = () => resolve();
      v.onerror = () => resolve();
    });

    const fp = await fpPromise;
    state.video = {
      name: file.name,
      size: file.size,
      type: file.type || 'video/*',
      lastModified: file.lastModified,
      duration: v.duration || 0,
      width: v.videoWidth || 0,
      height: v.videoHeight || 0,
      hash: fp.hash,
      hashMethod: fp.method
    };

    initBuckets(state.video.duration);

    // Check draft restoration
    const draft = await DB.getByKey('drafts', fp.hash);
    if (draft && draft.updatedAt) {
      state.checks = Object.assign(state.checks, draft.checks || {});
      state.issues = Array.isArray(draft.issues) ? draft.issues : [];
      if (Array.isArray(draft.buckets) && draft.buckets.length === state.buckets.length) {
        state.buckets = draft.buckets;
      }
      state.medicalStatus = draft.medicalStatus || 'waiting_source';
      state.medicalSourceText = draft.medicalSourceText || '';
      state.captionText = draft.captionText || '';
      $('captionInput').value = state.captionText;
      $('captionCount').textContent = `(${state.captionText.length} حرف)`;
      state.everMutedDuringWatch = Boolean(draft.everMutedDuringWatch);
      recalcWatchStats();
      showToast('تم استرجاع مراجعة غير مكتملة لنفس الملف!');
    }

    // Duplicate & new-version check against saved history
    const exactDupes = await DB.findReviewsByHash(fp.hash);
    const similar = await DB.findSimilarReviews(file.name, fp.hash);
    const alerts = [];

    if (exactDupes.length > 0) {
      const latest = exactDupes[0];
      alerts.push(
        `<div class="alert warn">⚠️ <strong>تنبيه تكرار:</strong> نفس الملف ده بالضبط (نفس البصمة) اتراجع قبل كده يوم ${esc(new Date(latest.createdAt).toLocaleString('ar-EG'))} بالحكم: <strong>${esc(latest.verdictLabel)}</strong>.</div>`
      );
    } else if (similar.length > 0) {
      const latest = similar[0];
      alerts.push(
        `<div class="alert info">🆕 <strong>نسخة جديدة:</strong> في سجل قديم باسم قريب (${esc(latest.fileName)}) لكن <strong>بصمة مختلفة</strong>. حكم النسخة القديمة (${esc(latest.verdictLabel)}) لا يسري على النسخة دي.</div>`
      );
    } else {
      alerts.push(
        `<div class="alert ok">✓ ملف جديد وبصمته اتحسبت بنجاح (${esc(fp.method)}). اتفرج عليه بالكامل بالصوت.</div>`
      );
    }

    $('versionAlert').innerHTML = alerts.join('');

    renderAll();
    updateCoverageUI();
    syncOverlayVisibility();
    scheduleDraftSave();
  }

  /* ---- Rendering ---- */
  function renderChannelSelect() {
    const sel = $('channelSelect');
    sel.innerHTML = state.channels
      .map((ch) => `<option value="${esc(ch.id)}">${esc(ch.name)} — ${esc(ch.languageLabel)}</option>`)
      .join('');
    if (!state.channels.some((c) => c.id === state.channelId) && state.channels[0]) {
      state.channelId = state.channels[0].id;
    }
    sel.value = state.channelId;
  }

  function renderMetaCard() {
    if (!state.video) return;
    const v = state.video;
    const tech = evaluateTechSpecs(v, state.format);
    const shortHash = v.hash ? `${v.hash.slice(0, 12)}…${v.hash.slice(-6)}` : '—';

    $('metaGrid').innerHTML = `
      <div class="meta-item"><small>اسم الملف</small><strong>${esc(v.name)}</strong></div>
      <div class="meta-item"><small>الأبعاد والمدة</small><strong>${v.width}×${v.height} • ${formatTime(v.duration)}</strong></div>
      <div class="meta-item"><small>الحجم والنوع</small><strong>${formatBytes(v.size)} • ${esc(v.type)}</strong></div>
      <div class="meta-item"><small>البصمة (${esc(v.hashMethod)})</small><strong class="mono">${esc(shortHash)}</strong></div>
    `;

    const chip = $('techStatusChip');
    chip.textContent = tech.status === 'pass' ? 'المقاس ✓' : tech.status === 'fail' ? 'مقاس غير مطابق ✕' : 'غير مقروء';
    chip.className = `chip ${tech.status === 'pass' ? 'ok' : tech.status === 'fail' ? 'bad' : 'warn'}`;

    const autoChips = [];
    autoChips.push(
      `<span class="chip ${tech.isRatioOk ? 'ok' : 'bad'}">النسبة ${state.format === 'long' ? '16:9' : '9:16'}: ${tech.isRatioOk ? '✓' : '✕'}</span>`
    );
    autoChips.push(
      `<span class="chip ${tech.isFullHd ? 'ok' : 'bad'}">الجودة 1080p: ${tech.isFullHd ? '✓' : '✕'}</span>`
    );
    autoChips.push(
      `<span class="chip ${state.hookWatchedWithSound ? 'ok' : 'warn'}">أول 3 ثواني بالصوت: ${state.hookWatchedWithSound ? '✓' : 'لسه'}</span>`
    );
    autoChips.push(
      `<span class="chip ${state.watchPercent >= 98 ? 'ok' : 'warn'}">المشاهدة الكاملة: ${Math.round(state.watchPercent)}%</span>`
    );
    $('autoCheckChips').innerHTML = autoChips.join('');
  }

  function renderChecklist() {
    const ch = getChannel();
    const medCard = $('medicalSourceCard');
    medCard.classList.toggle('hidden', !ch.requiresMedicalSource);
    $('medChannelName').textContent = ch.name;
    $('btnMedConfirmed').classList.toggle('active', state.medicalStatus === 'confirmed');
    $('btnMedWaiting').classList.toggle('active', state.medicalStatus !== 'confirmed');
    $('medicalSourceInput').value = state.medicalSourceText;

    let totalReq = 0;
    let doneReq = 0;
    const html = [];

    for (const section of CHECKLIST_SECTIONS) {
      const itemsHtml = [];
      for (const item of section.items) {
        const req = isItemRequired(item, ch, state.format);
        if (!req) continue;
        totalReq++;

        const val = state.checks[item.id] || 'unchecked';
        if (val !== 'unchecked') doneReq++;

        const allowNA = isItemNAAllowed(item, ch, state.format);
        let extraBadge = '';
        if (item.linkedToTech && state.video) {
          const tech = evaluateTechSpecs(state.video, state.format);
          extraBadge = `<span class="chip ${tech.status === 'pass' ? 'ok' : 'bad'}">${tech.status === 'pass' ? 'تلقائي ✓' : 'تلقائي ✕'}</span>`;
        } else if (item.medicalGate && ch.requiresMedicalSource) {
          extraBadge = `<span class="chip warn">إلزامي طبي</span>`;
        } else if (item.platformGate) {
          extraBadge = `<span class="chip warn">صريح قبل النشر</span>`;
        }

        itemsHtml.push(`
          <div class="check-item">
            <div class="check-title">
              <span>${esc(item.title)}</span>
              ${extraBadge}
            </div>
            <div class="check-desc">${esc(item.desc)}</div>
            <div class="state-btns">
              <button type="button" class="state-btn ${val === 'pass' ? 'sel-pass' : ''}" data-check="${item.id}" data-val="pass">✓ تمام</button>
              <button type="button" class="state-btn ${val === 'fail' ? 'sel-fail' : ''}" data-check="${item.id}" data-val="fail">✕ عيب</button>
              <button type="button" class="state-btn ${val === 'unchecked' ? 'sel-unchecked' : ''}" data-check="${item.id}" data-val="unchecked">⏳ لسه</button>
              ${allowNA ? `<button type="button" class="state-btn ${val === 'na' ? 'sel-na' : ''}" data-check="${item.id}" data-val="na">— غير مطلوب</button>` : ''}
            </div>
          </div>
        `);
      }

      if (itemsHtml.length > 0) {
        html.push(`
          <div class="card">
            <div class="section-header">
              <h3>${esc(section.title)}</h3>
              <span class="small-muted">${esc(section.subtitle)}</span>
            </div>
            ${itemsHtml.join('')}
          </div>
        `);
      }
    }

    $('checklistProgressChip').textContent = `${doneReq} / ${totalReq}`;
    const remaining = totalReq - doneReq;
    const badge = $('badgeChecklist');
    badge.textContent = String(remaining);
    badge.classList.toggle('hidden', remaining <= 0);

    $('checklistContainer').innerHTML = html.join('');
  }

  function renderIssues() {
    const box = $('issuesListContainer');
    const badge = $('badgeIssues');
    const fixCount = state.issues.filter((i) => i.severity === 'fix').length;
    badge.textContent = String(fixCount);
    badge.classList.toggle('hidden', fixCount <= 0);

    if (state.issues.length === 0) {
      box.innerHTML = `<div class="card small-muted" style="text-align:center">مفيش عيوب أو ملاحظات مسجلة لحد دلوقتي.</div>`;
      return;
    }

    const sorted = state.issues.slice().sort((a, b) => a.time - b.time);
    box.innerHTML = sorted.map((it) => `
      <div class="issue-card ${it.severity === 'fix' ? 'fix' : 'note'}">
        <div class="issue-top">
          <div class="flex-gap">
            <button type="button" class="time-pill" data-jump="${it.time}">${formatTime(it.time)}</button>
            <span class="chip ${it.severity === 'fix' ? 'bad' : 'info'}">${it.severity === 'fix' ? 'عيب مؤثر' : 'ملاحظة شكلية'}</span>
            <span class="small-muted">${esc(it.category || '')}</span>
          </div>
          <button type="button" class="btn btn-sm" data-del-issue="${esc(it.id)}">🗑</button>
        </div>
        <div>${esc(it.text)}</div>
        ${it.thumbDataUrl ? `<img src="${it.thumbDataUrl}" class="issue-thumb" alt="لقطة" />` : ''}
      </div>
    `).join('');
  }

  async function renderHistory() {
    state.reviews = (await DB.getAll('reviews')).sort((a, b) => b.createdAt - a.createdAt);
    const q = ($('historySearch').value || '').trim().toLowerCase();
    const filtered = state.reviews.filter((r) => {
      if (!q) return true;
      return [r.fileName, r.channelName, r.verdictLabel, r.hash].some((f) =>
        String(f || '').toLowerCase().includes(q)
      );
    });

    const box = $('historyContainer');
    if (filtered.length === 0) {
      box.innerHTML = `<div class="card small-muted" style="text-align:center">لسه مفيش مراجعات محفوظة في السجل.</div>`;
      return;
    }

    box.innerHTML = filtered.map((r) => {
      const cls = r.verdictCode === 'pass' ? 'ok' : r.verdictCode === 'needs_fix' ? 'bad' : 'warn';
      return `
        <div class="history-item">
          <div class="issue-top">
            <div class="flex-gap">
              <span class="chip ${cls}"><strong>${esc(r.verdictLabel)}</strong></span>
              <strong>${esc(r.fileName)}</strong>
            </div>
            <button type="button" class="btn btn-sm" data-del-history="${esc(r.id)}">🗑</button>
          </div>
          <div class="small-muted">
            ${esc(r.channelName)} • ${r.format === 'long' ? '16:9' : '9:16'} • ${esc(new Date(r.createdAt).toLocaleString('ar-EG'))}
          </div>
          <div class="small-muted mono">بصمة: ${esc((r.hash || '').slice(0, 14))}…</div>
          <div class="flex-gap mt-8">
            <button type="button" class="btn btn-sm" data-copy-history="${esc(r.id)}">📋 نسخ التقرير</button>
          </div>
        </div>
      `;
    }).join('');
  }

  function renderChannels() {
    const box = $('channelsContainer');
    box.innerHTML = state.channels.map((ch) => `
      <div class="channel-card">
        <div class="issue-top">
          <div class="flex-gap">
            <span class="swatch" style="background:${esc(ch.primaryColor)}"></span>
            <strong>${esc(ch.name)}</strong>
            <span class="chip">${esc(ch.languageLabel)}</span>
          </div>
          <div class="flex-gap">
            <button type="button" class="btn btn-sm" data-edit-ch="${esc(ch.id)}">تعديل</button>
            ${state.channels.length > 1 ? `<button type="button" class="btn btn-sm" data-del-ch="${esc(ch.id)}">حذف</button>` : ''}
          </div>
        </div>
        <div class="chip-row">
          <span class="chip ${ch.requiresMedicalSource ? 'warn' : ''}">مصدر طبي: ${ch.requiresMedicalSource ? 'إلزامي' : 'اختياري'}</span>
          <span class="chip ${ch.hasNursePatientDialogueRule ? 'info' : ''}">حوار ممرض/مريض: ${ch.hasNursePatientDialogueRule ? 'مفعل' : 'غير مفعل'}</span>
          <span class="chip">${ch.defaultFormat === 'long' ? 'طويل 16:9' : 'شورت 9:16'}</span>
        </div>
        ${ch.notes ? `<div class="small-muted mt-8">${esc(ch.notes)}</div>` : ''}
      </div>
    `).join('');
  }

  function updateVerdictBanner() {
    const ch = getChannel();
    const verdict = computeVerdict(state, ch);
    const banner = $('verdictBanner');
    banner.className = `verdict-banner ${verdict.code}`;
    const icon = verdict.code === 'pass' ? '✅' : verdict.code === 'needs_fix' ? '⚠️' : '⏳';
    $('verdictBadge').textContent = `${icon} ${verdict.label}`;
    $('verdictSub').textContent = verdict.subtitle;
    return verdict;
  }

  function renderAll() {
    renderChannelSelect();
    applyBrandTheme();
    renderMetaCard();
    renderChecklist();
    renderIssues();
    updateVerdictBanner();
  }

  /* ---- Navigation ---- */
  function switchTab(tabId) {
    document.querySelectorAll('.tab-panel').forEach((p) => p.classList.add('hidden'));
    document.querySelectorAll('.nav-btn').forEach((b) => b.classList.remove('active'));
    $(`tab-${tabId}`).classList.remove('hidden');
    document.querySelector(`.nav-btn[data-tab="${tabId}"]`).classList.add('active');
    if (tabId === 'history') renderHistory();
    if (tabId === 'channels') renderChannels();
  }

  /* ---- Issue Modal ---- */
  function populateIssueCategories(preselectCheckId) {
    const ch = getChannel();
    const opts = [];
    for (const s of CHECKLIST_SECTIONS) {
      for (const item of s.items) {
        if (!isItemRequired(item, ch, state.format)) continue;
        opts.push(`<option value="${item.id}" data-label="${esc(s.title)} — ${esc(item.title)}">${esc(s.title)}: ${esc(item.title)}</option>`);
      }
    }
    opts.push(`<option value="general" data-label="عام">عام / أخرى</option>`);
    $('issueCategory').innerHTML = opts.join('');
    if (preselectCheckId) {
      $('issueCategory').value = preselectCheckId;
    }
  }

  function openIssueModal(severity, preselectCheckId = null) {
    const v = $('videoPlayer');
    if (!v.paused) v.pause();
    state.pendingIssueCheckId = preselectCheckId;
    state.pendingIssueThumb = null;
    $('issueSeverity').value = severity;
    $('issueModalTitle').textContent = severity === 'fix' ? '⚠️ إضافة عيب مؤثر' : '💬 إضافة ملاحظة شكلية';
    $('issueTimeInput').value = formatTime(v.currentTime || 0);
    $('issueText').value = '';
    $('issueFramePreview').classList.add('hidden');
    $('frameCapturedHint').textContent = '';
    populateIssueCategories(preselectCheckId);
    $('issueModal').classList.remove('hidden');
    setTimeout(() => $('issueText').focus(), 80);
  }

  function captureCurrentFrame(maxW = 480) {
    const v = $('videoPlayer');
    if (!v || !v.videoWidth || !v.videoHeight) return null;
    const scale = Math.min(1, maxW / v.videoWidth);
    const canvas = document.createElement('canvas');
    canvas.width = Math.max(1, Math.round(v.videoWidth * scale));
    canvas.height = Math.max(1, Math.round(v.videoHeight * scale));
    const ctx = canvas.getContext('2d');
    ctx.drawImage(v, 0, 0, canvas.width, canvas.height);
    return canvas.toDataURL('image/jpeg', 0.72);
  }

  function saveIssueFromModal() {
    const severity = $('issueSeverity').value;
    const time = parseTimeInput($('issueTimeInput').value);
    const catSel = $('issueCategory');
    const checkId = catSel.value;
    const category = catSel.options[catSel.selectedIndex]?.dataset?.label || 'عام';
    const text = $('issueText').value.trim();

    if (!text) {
      showToast('اكتب المطلوب يتصلح أو الملاحظة الأول');
      return;
    }

    state.issues.push({
      id: `iss_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`,
      severity,
      time,
      checkId: checkId === 'general' ? null : checkId,
      category,
      text,
      thumbDataUrl: state.pendingIssueThumb
    });

    if (severity === 'fix' && checkId && checkId !== 'general') {
      state.checks[checkId] = 'fail';
    }

    $('issueModal').classList.add('hidden');
    renderIssues();
    renderChecklist();
    updateVerdictBanner();
    scheduleDraftSave();
    showToast(severity === 'fix' ? `تم تسجيل عيب عند ${formatTime(time)}` : `تم حفظ ملاحظة عند ${formatTime(time)}`);
  }

  /* ---- Report Modal ---- */
  function openReportModal() {
    const ch = getChannel();
    const verdict = updateVerdictBanner();
    const report = buildTextReport(state, ch, verdict);
    const box = $('reportVerdictBox');
    box.className = `alert ${verdict.code === 'pass' ? 'ok' : verdict.code === 'needs_fix' ? 'danger' : 'warn'}`;
    box.innerHTML = `<strong>الحكم: ${esc(verdict.label)}</strong> — ${esc(verdict.subtitle)}`;
    $('reportTextBox').textContent = report;
    $('reportModal').classList.remove('hidden');
  }

  async function saveCurrentReviewToHistory() {
    const ch = getChannel();
    const verdict = computeVerdict(state, ch);
    const report = buildTextReport(state, ch, verdict);
    const record = {
      id: `rev_${Date.now()}`,
      createdAt: Date.now(),
      channelId: ch.id,
      channelName: ch.name,
      format: state.format,
      fileName: state.video ? state.video.name : 'بدون ملف',
      fileSize: state.video ? state.video.size : 0,
      duration: state.video ? state.video.duration : 0,
      width: state.video ? state.video.width : 0,
      height: state.video ? state.video.height : 0,
      hash: state.video ? state.video.hash : '',
      hashMethod: state.video ? state.video.hashMethod : '',
      watchPercent: Math.round(state.watchPercent),
      verdictCode: verdict.code,
      verdictLabel: verdict.label,
      reportText: report,
      issues: state.issues.map((x) => ({
        severity: x.severity,
        time: x.time,
        category: x.category,
        text: x.text
      }))
    };

    await DB.put('reviews', record);
    showToast(`تم حفظ المراجعة (${verdict.label}) في السجل ✓`);
    if (state.video && state.video.hash && verdict.code === 'pass') {
      await DB.del('drafts', state.video.hash);
    }
  }

  /* ---- Channel Modal ---- */
  function openChannelModal(channel = null) {
    state.pendingChannelLogo = channel ? channel.logoDataUrl : null;
    $('chEditId').value = channel ? channel.id : '';
    $('channelModalTitle').textContent = channel ? `تعديل قناة: ${channel.name}` : 'إضافة قناة جديدة';
    $('chName').value = channel ? channel.name : '';
    $('chLang').value = channel ? channel.languageLabel : 'مصري طبيعي';
    $('chDefaultFormat').value = channel ? channel.defaultFormat : 'short';
    $('chPrimaryColor').value = channel ? channel.primaryColor : '#10b981';
    $('chReqMed').checked = Boolean(channel && channel.requiresMedicalSource);
    $('chNurseRule').checked = Boolean(channel && channel.hasNursePatientDialogueRule);
    $('chNotes').value = channel ? (channel.notes || '') : '';
    $('chLogoInput').value = '';
    $('channelModal').classList.remove('hidden');
  }

  async function saveChannelFromModal() {
    const name = $('chName').value.trim();
    if (!name) {
      showToast('اكتب اسم القناة الأول');
      return;
    }
    const existingId = $('chEditId').value;
    const ch = {
      id: existingId || `ch_${Date.now()}`,
      name,
      language: $('chLang').value.toLowerCase().includes('deutsch') || $('chLang').value.includes('ألماني') ? 'de-DE' : 'ar-EG',
      languageLabel: $('chLang').value.trim() || 'مصري طبيعي',
      defaultFormat: $('chDefaultFormat').value,
      primaryColor: $('chPrimaryColor').value || '#10b981',
      secondaryColor: '#0f172a',
      accentColor: $('chPrimaryColor').value || '#34d399',
      requiresMedicalSource: $('chReqMed').checked,
      hasNursePatientDialogueRule: $('chNurseRule').checked,
      logoDataUrl: state.pendingChannelLogo,
      notes: $('chNotes').value.trim()
    };

    await DB.put('channels', ch);
    const idx = state.channels.findIndex((c) => c.id === ch.id);
    if (idx >= 0) state.channels[idx] = ch;
    else state.channels.push(ch);
    state.channelId = ch.id;
    $('channelModal').classList.add('hidden');
    renderChannels();
    renderAll();
    showToast(`تم حفظ القناة: ${ch.name}`);
  }

  /* ---- Optional Gemini AI Pre-Check (BYOK) ---- */
  async function extractSampleFramesForAI() {
    const v = $('videoPlayer');
    if (!state.video || !v.duration) return [];
    const origTime = v.currentTime;
    const wasPaused = v.paused;
    v.pause();

    const times = [
      Math.min(1, v.duration * 0.1),
      Math.min(2.8, v.duration * 0.25),
      v.duration * 0.5,
      v.duration * 0.75,
      Math.max(0, v.duration - 1.5)
    ];
    const uniqueTimes = [...new Set(times.map((t) => Math.max(0, Math.min(v.duration - 0.1, Number(t.toFixed(1))))))];
    const frames = [];

    for (const t of uniqueTimes) {
      await new Promise((resolve) => {
        const onSeek = () => {
          v.removeEventListener('seeked', onSeek);
          resolve();
        };
        v.addEventListener('seeked', onSeek);
        v.currentTime = t;
      });
      const dataUrl = captureCurrentFrame(512);
      if (dataUrl) {
        frames.push({ time: t, base64: dataUrl.split(',')[1] });
      }
    }

    v.currentTime = origTime;
    if (!wasPaused) v.play().catch(() => {});
    return frames;
  }

  async function runAiPreCheck() {
    const apiKey = $('aiApiKey').value.trim();
    const model = $('aiModel').value.trim() || 'gemini-3.5-flash-lite';
    const box = $('aiResultBox');

    if (!apiKey) {
      showToast('أدخل Gemini API Key الأول');
      return;
    }
    if (!state.video) {
      showToast('افتح ملف فيديو الأول');
      return;
    }

    box.innerHTML = `<div class="alert info">جاري استخراج لقطات من الفيديو وإرسالها للفحص المبدئي...</div>`;
    try {
      const frames = await extractSampleFramesForAI();
      const ch = getChannel();
      const prompt = [
        `أنت مساعد فحص جودة مبدئي لفيديوهات قناة "${ch.name}" (${ch.languageLabel}) بصيغة ${state.format === 'long' ? '16:9 حلقة طويلة' : '9:16 شورت/ريل'}.`,
        `دي لقطات ثابتة فقط من الفيديو (لا يمكنك سماع الصوت). لا تعطي PASS أبداً.`,
        `راجع بصرياً فقط وأعطني ملاحظات مختصرة بالعربي المصري في نقاط مع الوقت التقريبي:`,
        `1) وضوح أول 3 ثواني وموضوع الفيديو بصرياً.`,
        `2) هل يبدو هناك عنصر بشري/مشاهد حقيقية أم كروت ثابتة فقط.`,
        `3) هل النص (إن وجد) تحت وفي النص ومقروء ومن غير عنوان ثابت فوق ومن غير كتابة مقصوصة أو أخطاء إملائية.`,
        `4) مكان اللوجو (فوق شمال) وتناسق الألوان.`,
        `5) اذكر صراحةً في الآخر إن الصوت والنطق والموسيقى والمصدر الطبي لازم يراجعهم الإنسان بنفسه.`,
        `أوقات اللقطات: ${frames.map((f) => formatTime(f.time)).join(', ')}`
      ].join('\n');

      const parts = [{ text: prompt }];
      for (const f of frames) {
        parts.push({ inline_data: { mime_type: 'image/jpeg', data: f.base64 } });
      }

      const endpoint = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent?key=${encodeURIComponent(apiKey)}`;
      const res = await fetch(endpoint, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ contents: [{ parts }] })
      });
      if (!res.ok) {
        throw new Error(`HTTP ${res.status}`);
      }
      const json = await res.json();
      const text = json?.candidates?.[0]?.content?.parts?.[0]?.text || 'لم يرجع رد نصي.';
      box.innerHTML = `<div class="alert warn mb-8">اقتراحات بصرية مساعدة فقط — <strong>لا تغني عن مشاهدتك وسماعك الكامل</strong> ولا تمنح PASS.</div><pre class="report-box">${esc(text)}</pre>`;
    } catch (err) {
      box.innerHTML = `<div class="alert danger">فشل الاتصال بـ Gemini API: ${esc(err.message)}. تأكد من المفتاح والإنترنت.</div>`;
    }
  }

  /* ---- Event Wiring ---- */
  function bindEvents() {
    // Nav tabs
    document.querySelectorAll('.nav-btn').forEach((btn) => {
      btn.addEventListener('click', () => switchTab(btn.dataset.tab));
    });

    // Modal close buttons
    document.querySelectorAll('[data-close]').forEach((btn) => {
      btn.addEventListener('click', () => $(btn.dataset.close).classList.add('hidden'));
    });

    // Channel selector
    $('channelSelect').addEventListener('change', (e) => {
      state.channelId = e.target.value;
      const ch = getChannel();
      state.format = ch.defaultFormat || state.format;
      document.querySelectorAll('.seg-toggle [data-format]').forEach((b) => {
        b.classList.toggle('active', b.dataset.format === state.format);
      });
      renderAll();
      scheduleDraftSave();
    });

    // Format toggle
    document.querySelectorAll('.seg-toggle [data-format]').forEach((btn) => {
      btn.addEventListener('click', () => {
        state.format = btn.dataset.format;
        document.querySelectorAll('.seg-toggle [data-format]').forEach((b) => {
          b.classList.toggle('active', b.dataset.format === state.format);
        });
        renderAll();
        scheduleDraftSave();
      });
    });

    // File input
    $('videoDropZone').addEventListener('click', () => $('videoFileInput').click());
    $('videoFileInput').addEventListener('change', (e) => {
      if (e.target.files && e.target.files[0]) {
        handleVideoFile(e.target.files[0]);
      }
    });

    // Video player events
    const v = $('videoPlayer');
    v.addEventListener('play', () => {
      state.lastPlayTime = v.currentTime;
      state.lastWallTime = performance.now();
      setupAudioMeter();
      if (state.audioCtx && state.audioCtx.state === 'suspended') {
        state.audioCtx.resume().catch(() => {});
      }
      updateAudioLabel();
    });
    v.addEventListener('timeupdate', recordWatchTick);
    v.addEventListener('volumechange', () => {
      updateAudioLabel();
      if ((v.muted || v.volume <= 0.01) && !v.paused) {
        showToast('تنبيه: الصوت مكتوم! لازم تسمع الفيديو عشان يعدّي.', 2400);
      }
    });
    v.addEventListener('seeking', () => {
      state.lastPlayTime = v.currentTime;
      state.lastWallTime = performance.now();
      syncOverlayVisibility();
      updateCoverageUI();
    });
    v.addEventListener('ended', () => {
      // Credit final partial second if unmuted
      if (!v.muted && v.volume > 0.01 && state.buckets.length > 0) {
        state.buckets[state.buckets.length - 1] = 2;
        recalcWatchStats();
        scheduleDraftSave();
      }
      updateCoverageUI();
      updateVerdictBanner();
    });

    // Coverage canvas seek
    $('coverageCanvas').addEventListener('click', (e) => {
      if (!v.duration) return;
      const rect = e.target.getBoundingClientRect();
      const ratio = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
      v.currentTime = ratio * v.duration;
      updateCoverageUI();
    });

    // Player quick buttons
    $('btnAddFixNow').addEventListener('click', () => openIssueModal('fix'));
    $('btnAddNoteNow').addEventListener('click', () => openIssueModal('note'));
    $('btnAddFixTab').addEventListener('click', () => openIssueModal('fix'));
    $('btnAddNoteTab').addEventListener('click', () => openIssueModal('note'));
    $('btnJumpStart').addEventListener('click', () => { v.currentTime = 0; v.play().catch(() => {}); });
    $('btnReplayHook').addEventListener('click', () => {
      v.currentTime = 0;
      v.play().catch(() => {});
      const stopAt3 = () => {
        if (v.currentTime >= 3) {
          v.pause();
          v.removeEventListener('timeupdate', stopAt3);
          showToast('خلصت أول 3 ثواني — هل واضح الفيديو عن إيه وليه أكمل؟');
        }
      };
      v.addEventListener('timeupdate', stopAt3);
    });

    // Overlay toggles
    document.querySelectorAll('[data-overlay]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const key = btn.dataset.overlay;
        state.overlays[key] = !state.overlays[key];
        btn.classList.toggle('active', state.overlays[key]);
        syncOverlayVisibility();
      });
    });

    // Speed toggle
    $('btnToggleSpeed').addEventListener('click', () => {
      const speeds = [1, 1.25, 1.5];
      const next = speeds[(speeds.indexOf(state.playbackRate) + 1) % speeds.length];
      state.playbackRate = next;
      v.playbackRate = next;
      $('btnToggleSpeed').textContent = next === 1 ? 'السرعة: 1× (موصى)' : `السرعة: ${next}×`;
      if (next > 1) showToast('تنبيه: السرعة 1× أفضل لسماع النطق والكلمات المقطوعة.');
    });

    // Cover & Caption
    $('coverFileInput').addEventListener('change', (e) => {
      const f = e.target.files && e.target.files[0];
      if (!f) return;
      const reader = new FileReader();
      reader.onload = () => {
        state.coverDataUrl = reader.result;
        $('coverPreview').src = reader.result;
        $('coverPreview').classList.remove('hidden');
      };
      reader.readAsDataURL(f);
    });
    $('captionInput').addEventListener('input', (e) => {
      state.captionText = e.target.value;
      $('captionCount').textContent = `(${state.captionText.length} حرف)`;
      scheduleDraftSave();
    });

    // Medical gate
    $('btnMedConfirmed').addEventListener('click', () => {
      state.medicalStatus = 'confirmed';
      state.checks['c_medical_source'] = 'pass';
      renderChecklist();
      updateVerdictBanner();
      scheduleDraftSave();
    });
    $('btnMedWaiting').addEventListener('click', () => {
      state.medicalStatus = 'waiting_source';
      state.checks['c_medical_source'] = 'unchecked';
      renderChecklist();
      updateVerdictBanner();
      scheduleDraftSave();
    });
    $('medicalSourceInput').addEventListener('input', (e) => {
      state.medicalSourceText = e.target.value;
      scheduleDraftSave();
    });

    // Checklist state clicks (delegated)
    $('checklistContainer').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-check]');
      if (!btn) return;
      const id = btn.dataset.check;
      const val = btn.dataset.val;
      state.checks[id] = val;

      if (id === 'c_medical_source') {
        state.medicalStatus = val === 'pass' ? 'confirmed' : 'waiting_source';
      }

      renderChecklist();
      updateVerdictBanner();
      scheduleDraftSave();

      if (val === 'fail') {
        openIssueModal('fix', id);
      }
    });

    // Issue modal save & frame capture
    $('btnCaptureFrame').addEventListener('click', () => {
      const thumb = captureCurrentFrame(480);
      if (!thumb) {
        showToast('افتح الفيديو الأول لالتقاط صورة');
        return;
      }
      state.pendingIssueThumb = thumb;
      $('issueFramePreview').src = thumb;
      $('issueFramePreview').classList.remove('hidden');
      $('frameCapturedHint').textContent = 'تم التقاط اللقطة ✓';
    });
    $('btnSaveIssue').addEventListener('click', saveIssueFromModal);

    // Issues list actions
    $('issuesListContainer').addEventListener('click', (e) => {
      const jumpBtn = e.target.closest('[data-jump]');
      if (jumpBtn) {
        const t = Number(jumpBtn.dataset.jump) || 0;
        switchTab('review');
        v.currentTime = t;
        v.play().catch(() => {});
        return;
      }
      const delBtn = e.target.closest('[data-del-issue]');
      if (delBtn) {
        const id = delBtn.dataset.delIssue;
        state.issues = state.issues.filter((i) => i.id !== id);
        renderIssues();
        updateVerdictBanner();
        scheduleDraftSave();
      }
    });

    // Report modal & header buttons
    $('btnOpenReport').addEventListener('click', openReportModal);
    $('btnBannerAction').addEventListener('click', openReportModal);
    $('btnSaveReviewToHistory').addEventListener('click', saveCurrentReviewToHistory);
    $('btnCopyReport').addEventListener('click', async () => {
      try {
        await navigator.clipboard.writeText($('reportTextBox').textContent);
        showToast('تم نسخ التقرير ✓');
      } catch {
        showToast('تعذر النسخ التلقائي — حدد النص يدوياً');
      }
    });
    $('btnShareReport').addEventListener('click', async () => {
      const text = $('reportTextBox').textContent;
      if (navigator.share) {
        try {
          await navigator.share({ title: 'تقرير مراجعة الفيديو', text });
        } catch { /* cancelled */ }
      } else {
        showToast('المشاركة غير مدعومة هنا — استخدم زر النسخ');
      }
    });
    $('btnDownloadReport').addEventListener('click', () => {
      const text = $('reportTextBox').textContent;
      const blob = new Blob([text], { type: 'text/plain;charset=utf-8' });
      const a = document.createElement('a');
      a.href = URL.createObjectURL(blob);
      const safeName = (state.video ? state.video.name : 'video').replace(/[^a-zA-Z0-9\u0600-\u06ff_-]+/g, '_');
      a.download = `QA_${safeName}.txt`;
      a.click();
      setTimeout(() => URL.revokeObjectURL(a.href), 1000);
    });

    // New review session
    $('btnNewSession').addEventListener('click', () => {
      if (state.video && !confirm('تبدأ مراجعة جديدة؟ (المسودة الحالية محفوظة تلقائياً حسب بصمة الملف)')) return;
      if (state.videoObjectUrl) {
        URL.revokeObjectURL(state.videoObjectUrl);
        state.videoObjectUrl = null;
      }
      state.video = null;
      v.removeAttribute('src');
      v.load();
      resetChecksForNewVideo();
      $('playerCard').classList.add('hidden');
      $('fileMetaCard').classList.add('hidden');
      $('versionAlert').innerHTML = '';
      $('videoFileInput').value = '';
      renderAll();
      switchTab('review');
    });

    // History search & actions
    $('historySearch').addEventListener('input', renderHistory);
    $('historyContainer').addEventListener('click', async (e) => {
      const delBtn = e.target.closest('[data-del-history]');
      if (delBtn) {
        await DB.del('reviews', delBtn.dataset.delHistory);
        renderHistory();
        return;
      }
      const copyBtn = e.target.closest('[data-copy-history]');
      if (copyBtn) {
        const row = state.reviews.find((r) => r.id === copyBtn.dataset.copyHistory);
        if (row && navigator.clipboard) {
          await navigator.clipboard.writeText(row.reportText || '');
          showToast('تم نسخ تقرير السجل ✓');
        }
      }
    });

    // Backup export/import
    $('btnExportBackup').addEventListener('click', async () => {
      const payload = {
        exportedAt: new Date().toISOString(),
        channels: await DB.getAll('channels'),
        reviews: await DB.getAll('reviews')
      };
      const blob = new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json' });
      const a = document.createElement('a');
      a.href = URL.createObjectURL(blob);
      a.download = `video_qa_backup_${Date.now()}.json`;
      a.click();
      setTimeout(() => URL.revokeObjectURL(a.href), 1000);
    });
    $('btnImportBackup').addEventListener('click', () => $('importBackupInput').click());
    $('importBackupInput').addEventListener('change', async (e) => {
      const f = e.target.files && e.target.files[0];
      if (!f) return;
      try {
        const data = JSON.parse(await f.text());
        if (Array.isArray(data.channels)) {
          for (const ch of data.channels) await DB.put('channels', ch);
          state.channels = await DB.getAll('channels');
        }
        if (Array.isArray(data.reviews)) {
          for (const r of data.reviews) await DB.put('reviews', r);
        }
        renderChannels();
        renderHistory();
        renderAll();
        showToast('تم استيراد النسخة الاحتياطية ✓');
      } catch {
        showToast('ملف النسخة الاحتياطية غير صالح');
      }
    });

    // Channels tab
    $('btnAddChannel').addEventListener('click', () => openChannelModal(null));
    $('chLogoInput').addEventListener('change', (e) => {
      const f = e.target.files && e.target.files[0];
      if (!f) return;
      const reader = new FileReader();
      reader.onload = () => { state.pendingChannelLogo = reader.result; };
      reader.readAsDataURL(f);
    });
    $('btnSaveChannel').addEventListener('click', saveChannelFromModal);
    $('channelsContainer').addEventListener('click', async (e) => {
      const editBtn = e.target.closest('[data-edit-ch]');
      if (editBtn) {
        const ch = state.channels.find((c) => c.id === editBtn.dataset.editCh);
        if (ch) openChannelModal(ch);
        return;
      }
      const delBtn = e.target.closest('[data-del-ch]');
      if (delBtn && confirm('حذف هذه القناة؟')) {
        const id = delBtn.dataset.delCh;
        await DB.del('channels', id);
        state.channels = state.channels.filter((c) => c.id !== id);
        renderChannels();
        renderAll();
      }
    });

    // AI Modal
    $('btnOpenAI').addEventListener('click', async () => {
      $('aiApiKey').value = (await DB.getSetting('geminiApiKey', '')) || '';
      $('aiModel').value = (await DB.getSetting('geminiModel', 'gemini-3.5-flash-lite')) || 'gemini-3.5-flash-lite';
      $('aiModal').classList.remove('hidden');
    });
    $('btnSaveAiKey').addEventListener('click', async () => {
      await DB.setSetting('geminiApiKey', $('aiApiKey').value.trim());
      await DB.setSetting('geminiModel', $('aiModel').value.trim() || 'gemini-3.5-flash-lite');
      showToast('تم حفظ الإعدادات محلياً على جهازك ✓');
    });
    $('btnRunAiCheck').addEventListener('click', runAiPreCheck);
  }

  async function init() {
    state.channels = await DB.initChannels(DEFAULT_CHANNELS);
    resetChecksForNewVideo();
    bindEvents();
    renderAll();

    if ('serviceWorker' in navigator) {
      navigator.serviceWorker.register('./sw.js').catch((e) => console.warn('SW register skipped', e));
    }
  }

  document.addEventListener('DOMContentLoaded', init);
})();
