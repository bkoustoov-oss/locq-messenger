// LocQ Messenger UI - Cardo/Sena DMC, Dual-Device Audio, Music & Call Share,
// Voice Commands + TTS Earpiece Confirmation, and Cryptographically Signed Vault.
let dmcChannel = 1;
let voiceState = { mode: 'idle', muted: false, ptt: false };
let audioState = { music_sharing: false, call_sharing: false, call_muted: false, audio_cancel: false };
let advertising = true;
let ws = null;
let audioCtx = null;
let micStream = null;
let micProcessor = null;
let pttPressed = false;
let lastInboxCount = 0;
let lastConf = '';
let speechRec = null;
let lastPeersDigest = '';
let lastFmUrl = '';
let fmPlaying = false;
let voiceKeepAlive = false;

const $ = (id) => document.getElementById(id);

// 4-Screen Tab Switcher
document.querySelectorAll('.tab-btn').forEach((btn) => {
  btn.addEventListener('click', () => {
    document.querySelectorAll('.tab-btn').forEach((b) => b.classList.remove('active'));
    document.querySelectorAll('.screen').forEach((s) => s.classList.remove('active'));
    btn.classList.add('active');
    $(btn.dataset.tab).classList.add('active');
  });
});

async function api(path, method = 'GET', body = null) {
  const opts = { method, headers: {} };
  if (body !== null) {
    opts.headers['Content-Type'] = 'application/json';
    opts.body = JSON.stringify(body);
  }
  const res = await fetch(path, opts);
  return res.json();
}

function speakConfirmation(text) {
  if (!text || text === lastConf) return;
  lastConf = text;
  if ('speechSynthesis' in window) {
    try {
      window.speechSynthesis.cancel();
      const u = new SpeechSynthesisUtterance(text);
      u.rate = 1.05;
      window.speechSynthesis.speak(u);
    } catch (_) {}
  }
}

// --- Voice Command Listener (Web Speech API, continuous auto-restart) ---
function startSpeechRec() {
  const SR = window.SpeechRecognition || window.webkitSpeechRecognition;
  if (!SR || !voiceKeepAlive) return;
  speechRec = new SR();
  speechRec.continuous = true;
  speechRec.interimResults = false;
  speechRec.onresult = async (ev) => {
    const transcript = ev.results[ev.results.length - 1][0].transcript;
    const res = await api('/api/voice/cmd', 'POST', { cmd: transcript });
    speakConfirmation(res.last_confirmation);
    await refreshState();
  };
  speechRec.onerror = () => {
    if (voiceKeepAlive) setTimeout(startSpeechRec, 500);
  };
  speechRec.onend = () => {
    if (voiceKeepAlive) setTimeout(startSpeechRec, 400);
  };
  try { speechRec.start(); } catch (_) {}
}

$('voiceCmdBtn').addEventListener('click', () => {
  const SR = window.SpeechRecognition || window.webkitSpeechRecognition;
  if (!SR) {
    speakConfirmation('Voice recognition not supported in this browser.');
    return;
  }
  if (voiceKeepAlive) {
    voiceKeepAlive = false;
    if (speechRec) { try { speechRec.stop(); } catch (_) {} speechRec = null; }
    $('voiceCmdBtn').textContent = 'Voice Cmd: OFF';
    $('voiceCmdBtn').className = 'btn primary sm';
    return;
  }
  voiceKeepAlive = true;
  startSpeechRec();
  $('voiceCmdBtn').textContent = 'Voice Cmd: LISTENING';
  $('voiceCmdBtn').className = 'btn success sm';
  speakConfirmation('Voice command listening active');
});

// --- WebSocket & Real Audio ---
function connectWS() {
  const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
  ws = new WebSocket(`${proto}//${location.host}/ws`);
  ws.binaryType = 'arraybuffer';
  ws.onopen = () => { $('wsBadge').textContent = 'WS: LIVE'; };
  ws.onclose = () => {
    $('wsBadge').textContent = 'WS: RECONNECTING';
    setTimeout(connectWS, 2000);
  };
  ws.onmessage = (ev) => {
    if (ev.data instanceof ArrayBuffer) playPcmChunk(ev.data);
  };
}

async function startMic() {
  if (micStream) return;
  try {
    audioCtx = audioCtx || new (window.AudioContext || window.webkitAudioContext)({ sampleRate: 16000 });
    micStream = await navigator.mediaDevices.getUserMedia({ audio: true });
    const src = audioCtx.createMediaStreamSource(micStream);
    micProcessor = audioCtx.createScriptProcessor(2048, 1, 1);
    micProcessor.onaudioprocess = (e) => {
      if (!ws || ws.readyState !== WebSocket.OPEN) return;
      if (voiceState.mode === 'idle' || voiceState.muted) return;
      if (voiceState.ptt && !pttPressed) return;
      const f32 = e.inputBuffer.getChannelData(0);
      const i16 = new Int16Array(f32.length);
      for (let i = 0; i < f32.length; i++) {
        const s = Math.max(-1, Math.min(1, f32[i]));
        i16[i] = s < 0 ? s * 0x8000 : s * 0x7FFF;
      }
      ws.send(i16.buffer);
    };
    src.connect(micProcessor);
    micProcessor.connect(audioCtx.destination);
  } catch (err) {
    $('callStatusText').textContent = `Mic access unavailable (${err.message}); signaling active.`;
  }
}

function stopMic() {
  if (micProcessor) { micProcessor.disconnect(); micProcessor = null; }
  if (micStream) { micStream.getTracks().forEach((t) => t.stop()); micStream = null; }
}

function playPcmChunk(buf) {
  if (!audioCtx) audioCtx = new (window.AudioContext || window.webkitAudioContext)({ sampleRate: 16000 });
  const i16 = new Int16Array(buf);
  const f32 = new Float32Array(i16.length);
  for (let i = 0; i < i16.length; i++) f32[i] = i16[i] / 0x8000;
  const ab = audioCtx.createBuffer(1, f32.length, 16000);
  ab.getChannelData(0).set(f32);
  const src = audioCtx.createBufferSource();
  src.buffer = ab;
  src.connect(audioCtx.destination);
  src.start();
}

function updateRadiusLabel() {
  const r = Number($('radiusSlider').value);
  const boosted = $('boostToggle').checked;
  $('radiusVal').textContent = r;
  $('effectiveRadius').textContent = boosted ? `(Effective: ${Math.round(r * 2.5)}m)` : '';
  const badge = $('fieldBadge');
  badge.textContent = boosted ? 'LONG-RANGE DMC AUTO-PAIR' : 'STANDARD FIELD';
  badge.className = boosted ? 'tag boosted' : 'tag';
}

$('radiusSlider').addEventListener('input', updateRadiusLabel);
$('boostToggle').addEventListener('change', updateRadiusLabel);

$('scanBtn').addEventListener('click', async () => {
  if ('Notification' in window && Notification.permission === 'default') {
    Notification.requestPermission().catch(() => {});
  }
  $('scanBtn').disabled = true;
  $('scanBtn').textContent = 'Scanning...';
  try {
    const radius_m = Number($('radiusSlider').value);
    const boosted = $('boostToggle').checked;
    await api('/api/scan', 'POST', { radius_m, boosted });
    speakConfirmation('Bluetooth scan complete');
    await refreshState();
  } finally {
    $('scanBtn').disabled = false;
    $('scanBtn').textContent = 'Scan & Auto-Sync';
  }
});

$('scanDmcChBtn').addEventListener('click', async () => {
  await api('/api/dmc/scan', 'POST', {});
  speakConfirmation('DMC channels scanned');
  await refreshState();
});

$('hugeTestBtn').addEventListener('click', async () => {
  $('hugeTestBtn').disabled = true;
  $('hugeTestBtn').textContent = 'Seeding 25 Riders...';
  try {
    const res = await api('/api/test/huge', 'POST', {});
    speakConfirmation(`Huge mesh ready with ${res.total_riders} riders`);
    await refreshState();
  } finally {
    $('hugeTestBtn').disabled = false;
    $('hugeTestBtn').textContent = 'Huge Test Mesh (25 Riders)';
  }
});

window.joinDmcChan = async (ch) => {
  dmcChannel = ch;
  $('dmcChannelDisplay').textContent = `CH ${String(ch).padStart(2, '0')}`;
  await api('/api/dmc/join', 'POST', { channel: ch });
  await startMic();
  speakConfirmation(`Joined DMC channel ${ch}`);
  await refreshState();
};

window.joinOpenMeshChan = async (ch) => {
  await api('/api/open_mesh/join', 'POST', { channel: ch });
  await startMic();
  speakConfirmation(`Joined Open Mesh channel ${ch}`);
  await refreshState();
};

$('autoReconnectBtn').addEventListener('click', async () => {
  const res = await api('/api/vault/autoconnect', 'POST', {});
  speakConfirmation(`Reconnected ${(res.reconnected || []).length} trusted devices`);
  await refreshState();
});

$('advBtn').addEventListener('click', async () => {
  advertising = !advertising;
  await api('/api/advertise', 'POST', { enable: advertising });
  $('advBtn').textContent = advertising ? 'Discoverable: ON' : 'Discoverable: OFF';
  $('advBtn').className = advertising ? 'btn success sm' : 'btn secondary sm';
});

$('saveRolesBtn').addEventListener('click', async () => {
  const res = await api('/api/audio/roles', 'POST', {
    earpiece: $('earpieceSelect').value || null,
    intercom_peer: $('intercomSelect').value || null
  });
  speakConfirmation(res.last_confirmation);
  await refreshState();
});

$('partialMuteSlider').addEventListener('change', async () => {
  const lvl = Number($('partialMuteSlider').value);
  $('partialMuteVal').textContent = lvl;
  const res = await api('/api/audio/partial_mute', 'POST', { level: lvl });
  speakConfirmation(res.last_confirmation);
  await refreshState();
});

$('cancelAudioBtn').addEventListener('click', async () => {
  const res = await api('/api/audio/cancel', 'POST', { cancel: !audioState.audio_cancel });
  speakConfirmation(res.last_confirmation);
  await refreshState();
});

$('musicShareBtn').addEventListener('click', async () => {
  const res = await api('/api/audio/music', 'POST', {
    sharing: !audioState.music_sharing,
    source: $('musicSource').value,
    level: Number($('partialMuteSlider').value)
  });
  speakConfirmation(res.last_confirmation);
  await refreshState();
});

$('ansCallBtn').addEventListener('click', async () => {
  const res = await api('/api/audio/call/answer', 'POST', {});
  speakConfirmation(res.last_confirmation);
  await refreshState();
});

$('rejCallBtn').addEventListener('click', async () => {
  const res = await api('/api/audio/call/reject', 'POST', {});
  speakConfirmation(res.last_confirmation);
  await refreshState();
});

$('muteCallBtn').addEventListener('click', async () => {
  const res = await api('/api/audio/call/mute', 'POST', { muted: !audioState.call_muted });
  speakConfirmation(res.last_confirmation);
  await refreshState();
});

$('shareCallBtn').addEventListener('click', async () => {
  const res = await api('/api/audio/call/share', 'POST', { sharing: !audioState.call_sharing });
  speakConfirmation(res.last_confirmation);
  await refreshState();
});

$('sendBtn').addEventListener('click', async () => {
  const from = $('fromInput').value.trim() || 'Local-Node';
  const to = $('toSelect').value;
  const text = $('msgInput').value;
  if (!to || !text) return;
  const res = await api('/api/send', 'POST', { from, to, text });
  $('sendResult').innerHTML = res.status === 'delivered'
    ? `<strong style="color:#10b981">DELIVERED &amp; WIPED</strong> (${res.id})`
    : `<strong style="color:#f59e0b">HELD (ENCRYPTED)</strong> (${res.id})`;
  $('msgInput').value = '';
  await refreshState();
});

$('forwardBtn').addEventListener('click', async () => {
  await api('/api/forward', 'POST', {});
  await refreshState();
});

$('addEdgeBtn').addEventListener('click', async () => {
  const from = $('edgeFrom').value.trim() || 'Local-Node';
  const to = $('edgeTo').value.trim();
  const stability = Number($('edgeStab').value) || 5.0;
  if (!to) return;
  await api('/api/edges', 'POST', { from, to, stability });
  $('edgeTo').value = '';
  await refreshState();
});

$('clearEdgesBtn').addEventListener('click', async () => {
  await api('/api/edges/clear', 'POST', {});
  await refreshState();
});

$('chDown').addEventListener('click', () => {
  dmcChannel = dmcChannel > 1 ? dmcChannel - 1 : 15;
  $('dmcChannelDisplay').textContent = `CH ${String(dmcChannel).padStart(2, '0')}`;
});
$('chUp').addEventListener('click', () => {
  dmcChannel = dmcChannel < 15 ? dmcChannel + 1 : 1;
  $('dmcChannelDisplay').textContent = `CH ${String(dmcChannel).padStart(2, '0')}`;
});
$('joinDmcBtn').addEventListener('click', async () => {
  await api('/api/voice/dmc', 'POST', { channel: dmcChannel });
  await startMic();
  speakConfirmation(`Joined DMC channel ${dmcChannel}`);
  await refreshState();
});
$('endCallBtn').addEventListener('click', async () => {
  await api('/api/voice/end', 'POST', {});
  stopMic();
  speakConfirmation('Left DMC intercom');
  await refreshState();
});
$('muteBtn').addEventListener('click', async () => {
  await api('/api/voice/mute', 'POST', { muted: !voiceState.muted });
  await refreshState();
});
$('pttBtn').addEventListener('click', async () => {
  await api('/api/voice/ptt', 'POST', { ptt: !voiceState.ptt });
  await refreshState();
});
$('pttHoldBtn').addEventListener('mousedown', () => { pttPressed = true; });
$('pttHoldBtn').addEventListener('mouseup', () => { pttPressed = false; });

window.connectPeer = async (peerId) => {
  const res = await api('/api/connect', 'POST', { peer: peerId });
  speakConfirmation(res.ok ? `Connected and signed ${peerId}` : `Connect failed for ${peerId}`);
  await refreshState();
};
window.callPeer = async (peerId) => {
  await api('/api/voice/call', 'POST', { peer: peerId });
  await startMic();
  speakConfirmation(`Calling ${peerId}`);
  await refreshState();
};
window.burnInbox = async (msgId) => {
  await api('/api/inbox/burn', 'POST', { id: msgId });
  await refreshState();
};
window.removeVault = async (id) => {
  await api('/api/vault/remove', 'POST', { id });
  await refreshState();
};
window.evadeJam = async (linkKey) => {
  await api('/api/jam/evade', 'POST', { link: linkKey });
  await refreshState();
};
window.clearJam = async (linkKey) => {
  await api('/api/jam/clear', 'POST', { link: linkKey });
  await refreshState();
};

function drawRadar(scan, edges, jammedLinks) {
  const canvas = $('radarCanvas');
  const ctx = canvas.getContext('2d');
  const w = canvas.width, h = canvas.height, cx = w / 2, cy = h / 2, maxR = (w / 2) - 18;
  ctx.clearRect(0, 0, w, h);
  const boosted = scan && scan.boosted;
  const effRadius = (scan ? scan.radius_m : 60) * (boosted ? 2.5 : 1);
  ctx.strokeStyle = boosted ? 'rgba(16, 185, 129, 0.28)' : 'rgba(59, 130, 246, 0.24)';
  ctx.lineWidth = 1;
  [0.33, 0.66, 1.0].forEach((f) => {
    ctx.beginPath(); ctx.arc(cx, cy, maxR * f, 0, Math.PI * 2); ctx.stroke();
  });
  ctx.beginPath();
  ctx.moveTo(cx - maxR, cy); ctx.lineTo(cx + maxR, cy);
  ctx.moveTo(cx, cy - maxR); ctx.lineTo(cx, cy + maxR);
  ctx.stroke();

  const peers = (scan && scan.peers) ? scan.peers : [];
  const positions = { 'Local-Node': { x: cx, y: cy } };
  peers.forEach((p, idx) => {
    const angle = (idx * 2.39996) - Math.PI / 2;
    const normDist = Math.min(0.95, (p.distance_m || 25) / Math.max(effRadius, 1));
    const r = Math.max(26, normDist * maxR);
    positions[p.id] = { x: cx + Math.cos(angle) * r, y: cy + Math.sin(angle) * r };
  });
  (edges || []).forEach((e) => {
    const p1 = positions[e.from], p2 = positions[e.to];
    if (!p1 || !p2) return;
    const isJammed = jammedLinks.includes(`${e.from}->${e.to}`) || jammedLinks.includes(`${e.to}->${e.from}`);
    ctx.strokeStyle = isJammed ? 'rgba(239,68,68,0.85)' : 'rgba(16,185,129,0.6)';
    ctx.lineWidth = isJammed ? 2 : 1.5;
    ctx.beginPath(); ctx.moveTo(p1.x, p1.y); ctx.lineTo(p2.x, p2.y); ctx.stroke();
  });
  ctx.fillStyle = '#3b82f6';
  ctx.beginPath(); ctx.arc(cx, cy, 7, 0, Math.PI * 2); ctx.fill();
  ctx.fillStyle = '#e6edf7'; ctx.font = '11px sans-serif'; ctx.fillText('LOCAL', cx + 10, cy + 4);
  peers.forEach((p, idx) => {
    const pos = positions[p.id]; if (!pos) return;
    ctx.fillStyle = p.kind === 'cardo_dmc' ? '#f59e0b' : (p.connected ? '#10b981' : '#06b6d4');
    ctx.beginPath(); ctx.arc(pos.x, pos.y, idx === 0 ? 6 : 5, 0, Math.PI * 2); ctx.fill();
    ctx.fillStyle = '#cbd5e1'; ctx.font = '10px sans-serif';
    ctx.fillText(p.name || p.id, pos.x + 8, pos.y + 3);
  });
}

async function refreshState() {
  try {
    const s = await api('/api/state');
    $('adapterName').textContent = s.native_port ? `${s.adapter} (HW)` : `${s.adapter} (SIM)`;
    const integ = s.integrity || {};
    $('integrityState').textContent = integ.tampered ? 'TAMPER ALERT!' : 'SIGNED OK';
    $('integrityState').style.color = integ.tampered ? '#ef4444' : '#10b981';
    $('rfChannel').textContent = s.jamming.active_channel;

    voiceState = s.voice;
    audioState = s.audio || {};
    const dmc = s.dmc || {};
    $('voiceMode').textContent = `${(dmc.mode || s.voice.mode).toUpperCase()} CH ${dmc.channel || s.voice.dmc_channel}`;

    // Render DMC Channel Scanner Grid (1..15) + Automated Scan Badge
    const channels = dmc.channels || [];
    const bestCh = dmc.best_channel || 1;
    $('autoScanBadge').textContent = dmc.auto_scan !== false ? `AUTO-SCAN: ON (BEST CH ${String(bestCh).padStart(2, '0')})` : 'AUTO-SCAN: OFF';
    $('bestDmcLabel').textContent = `CH ${String(bestCh).padStart(2, '0')}`;
    $('dmcChannelGrid').innerHTML = channels.map((c) => {
      const isAct = dmc.mode === 'dmc' && dmc.channel === c.channel;
      const isBest = !isAct && c.channel === bestCh;
      return `<div class="ch-tile ${isAct ? 'active' : (c.jammed ? 'jammed' : (isBest ? 'best' : ''))}" onclick="joinDmcChan(${c.channel})">
        <strong>CH ${String(c.channel).padStart(2, '0')}</strong>${isBest ? ' ★' : ''}<br>
        <span class="muted">${c.quality}% RF &bull; ${c.active_riders} riders</span>
      </div>`;
    }).join('');

    // Render Hardware-Only FM Radio State
    const fm = s.fm || {};
    fmPlaying = !!fm.playing;
    const hwAvail = !!fm.hw_available;
    const hwMode = String(fm.hw_mode || 'none').toUpperCase();
    $('fmHwBadge').textContent = hwAvail ? `HW: ${hwMode}` : `HW: ${hwMode === 'NONE' ? 'NO TUNER' : hwMode}`;
    $('fmHwBadge').className = hwAvail ? 'tag boosted' : 'tag';
    $('fmHwStatus').textContent = fm.status_msg || fm.hw_detail || 'Checking local FM tuner hardware...';
    $('fmFreqDisplay').textContent = `${Number(fm.frequency || 98.3).toFixed(1)} MHz`;
    $('fmStationName').textContent = fm.playing ? `${fm.station_name} (LIVE RF)` : (fm.station_name || '98.3 MHz');
    $('fmFreqSlider').value = fm.frequency || 98.3;
    $('fmManualVal').textContent = Number(fm.frequency || 98.3).toFixed(1);
    $('shareFmBtn').textContent = fm.sharing ? 'Share to Mesh: ON' : 'Share to Mesh: OFF';
    $('shareFmBtn').className = fm.sharing ? 'btn success' : 'btn secondary';
    const fmPresets = fm.presets || [];
    $('fmPresetsGrid').innerHTML = fmPresets.map((p, idx) => {
      const act = fm.playing && Math.abs((p.freq || 0) - (fm.frequency || 0)) < 0.2;
      return `<div class="ch-tile ${act ? 'active' : ''}" onclick="tuneFmStation(${p.freq})">
        <strong>P${idx + 1}: ${Number(p.freq).toFixed(1)}</strong><br><span class="muted">${p.name}</span>
      </div>`;
    }).join('');
    const fmStations = fm.stations || [];
    $('fmCount').textContent = fmStations.length;
    $('fmStationsList').innerHTML = fmStations.map((st) =>
      `<div class="item-row"><div><strong>${st.name}</strong><br><span class="muted">${Number(st.freq).toFixed(1)} MHz</span></div>
       <button class="btn sm success" onclick="tuneFmStation(${st.freq})">Tune</button></div>`
    ).join('') || '<div class="muted" style="font-size:0.84rem">No hardware RF stations found. Attach an RTL-SDR USB dongle (rtl_fm), Linux /dev/radio0, or pair a Cardo/Sena headset for hardware FM.</div>';

    // Render Open Mesh Grid (1..9)
    $('openMeshGrid').innerHTML = [1,2,3,4,5,6,7,8,9].map((ch) => {
      const isAct = dmc.mode === 'open_mesh' && dmc.open_mesh_channel === ch;
      return `<div class="ch-tile ${isAct ? 'active' : ''}" onclick="joinOpenMeshChan(${ch})">
        <strong>OPEN ${ch}</strong><br><span class="muted">Public Mesh</span>
      </div>`;
    }).join('');
    $('muteBtn').textContent = s.voice.muted ? 'Mic: MUTED' : 'Mic: LIVE';
    $('pttBtn').textContent = s.voice.ptt ? 'Mode: PTT' : 'Mode: VOX';
    $('pttHoldBtn').style.display = s.voice.ptt ? 'inline-block' : 'none';

    $('musicShareBtn').textContent = audioState.music_sharing ? 'Share Music: ON' : 'Share Music: OFF';
    $('musicShareBtn').className = audioState.music_sharing ? 'btn success sm' : 'btn primary sm';
    $('shareCallBtn').textContent = audioState.call_sharing ? 'Share Call: ON' : 'Share Call: OFF';
    $('muteCallBtn').textContent = audioState.call_muted ? 'Call: MUTED' : 'Mute Call';
    $('cancelAudioBtn').textContent = audioState.audio_cancel ? 'Noise Cancel: ON' : 'Noise Cancel: OFF';
    $('partialMuteSlider').value = audioState.partial_mute ?? 100;
    $('partialMuteVal').textContent = audioState.partial_mute ?? 100;

    $('callStatusText').textContent = audioState.last_confirmation ||
      (s.voice.mode === 'idle' ? 'Intercom & Call Hub ready.' : `Active ${s.voice.mode} on Ch ${s.voice.dmc_channel}`);
    $('meterBars').className = (s.voice.mode !== 'idle' || audioState.music_sharing) && !s.voice.muted ? 'meter-bars active' : 'meter-bars';

    const peers = (s.scan && s.scan.peers) ? s.scan.peers : [];
    $('peerCount').textContent = peers.length;

    const digest = JSON.stringify(peers.map((p) => [p.id, p.connected, p.kind || p.category]));
    if (digest !== lastPeersDigest) {
      lastPeersDigest = digest;

      const opts = peers.map((p) => `<option value="${p.id}">${p.name || p.id} [${p.kind || p.category || 'rxtx'}]</option>`).join('');
      const prevTo = $('toSelect').value;
      $('toSelect').innerHTML = peers.length === 0 ? '<option value="">-- Scan to select peer --</option>' : opts;
      if (prevTo && peers.some((p) => p.id === prevTo)) $('toSelect').value = prevTo;

      const earPeers = peers.filter((p) => (p.kind || p.category) === 'audio_headset' || (p.kind || p.category) === 'intercom_dmc');
      const earPrev = $('earpieceSelect').value;
      $('earpieceSelect').innerHTML = '<option value="">Earpiece: None</option>' +
        earPeers.map((p) => `<option value="${p.id}">${p.name || p.id}</option>`).join('');
      if (earPrev) $('earpieceSelect').value = earPrev;

      const intPeers = peers.filter((p) => (p.kind || p.category) === 'intercom_dmc' || (p.kind || p.category) === 'locq_mesh');
      const intPrev = $('intercomSelect').value;
      $('intercomSelect').innerHTML = '<option value="">Remote TX/RX: None (Near-Msg)</option>' +
        intPeers.map((p) => `<option value="${p.id}">${p.name || p.id}</option>`).join('');
      if (intPrev) $('intercomSelect').value = intPrev;

      if (peers.length > 0) {
        const best = peers[0];
        $('nearestBox').innerHTML = `<strong>Primary RX/TX:</strong> ${best.name || best.id} [${best.kind || best.category}] &bull; ${best.rssi} dBm`;
      }

      const groups = [
        { key: 'intercom_dmc', title: 'Intercom / DMC (Cardo / Sena)' },
        { key: 'locq_mesh', title: 'LocQ Mesh Nodes' },
        { key: 'audio_headset', title: 'Earpiece / Speaker w/ Mic' }
      ];
      let html = '';
      groups.forEach((g) => {
        const sub = peers.filter((p) => (p.kind || p.category || 'audio_headset') === g.key);
        if (sub.length === 0) return;
        html += `<div style="font-size:0.75rem;color:#06b6d4;font-weight:700;margin:6px 0 2px">${g.title} (${sub.length})</div>`;
        html += sub.map((p) => {
          const hasRssi = p.rssi && p.rssi < 0;
          const rssiLabel = hasRssi ? `${p.rssi} dBm` : 'Classic BT';
          const q = !hasRssi ? (p.connected ? 'LINKED' : 'READY') : (p.rssi >= -60 ? 'STRONG' : (p.rssi >= -75 ? 'FAIR' : 'WEAK'));
          const qc = (!hasRssi || p.rssi >= -60) ? 'sig-strong' : (p.rssi >= -75 ? 'sig-fair' : 'sig-weak');
          return `<div class="item-row">
            <div><strong>${p.name || p.id}</strong><span class="sig-badge ${qc}">${q}</span><br>
            <span class="muted">${p.id} &bull; ${rssiLabel}</span></div>
            <div style="display:flex;gap:6px">
              <button class="btn sm secondary" onclick="connectPeer('${p.id}')">${p.connected ? 'Connected' : 'Connect'}</button>
              <button class="btn sm success" onclick="callPeer('${p.id}')">TX/RX</button>
            </div></div>`;
        }).join('');
      });
      $('peersList').innerHTML = html || '<div class="muted" style="font-size:0.84rem">No RX/TX devices found. Put Cardo/headset in pairing mode and scan.</div>';
    }

    const inbox = s.inbox || [];
    $('inboxCount').textContent = inbox.length;
    if (inbox.length > lastInboxCount && 'Notification' in window && Notification.permission === 'granted') {
      new Notification(`LocQ from ${inbox[0].from}`, { body: inbox[0].text, icon: 'logo.svg' });
    }
    lastInboxCount = inbox.length;
    $('inboxList').innerHTML = inbox.length === 0 ? '<div class="muted" style="font-size:0.84rem">No incoming messages.</div>'
      : inbox.map((m) => `<div class="item-row"><div><strong>${m.from}</strong>: ${m.text}</div><button class="btn sm danger-outline" onclick="burnInbox('${m.id}')">Burn</button></div>`).join('');

    const vault = s.vault || [];
    $('vaultCount').textContent = vault.length;
    $('vaultList').innerHTML = vault.length === 0 ? '<div class="muted" style="font-size:0.84rem">No signed devices saved yet.</div>'
      : vault.map((d) => `<div class="item-row"><div><strong>${d.name || d.id}</strong> <span class="tag">${d.kind || 'trusted'}</span></div><button class="btn sm danger-outline" onclick="removeVault('${d.id}')">Forget</button></div>`).join('');

    $('heldCount').textContent = (s.held || []).length;
    const jammed = s.jamming.jammed_links || [];
    const edges = s.edges || [];
    $('edgesList').innerHTML = edges.map((e) => {
      const key = `${e.from}->${e.to}`;
      const isJammed = jammed.includes(key) || jammed.includes(`${e.to}->${e.from}`);
      return `<div class="item-row ${isJammed ? 'jammed' : ''}">
        <div><strong>${e.from} &harr; ${e.to}</strong> (${e.stability})</div>
        ${isJammed ? `<button class="btn sm secondary" onclick="clearJam('${key}')">Clear</button>` : `<button class="btn sm danger-outline" onclick="evadeJam('${key}')">Evade Jam</button>`}
      </div>`;
    }).join('');
    $('jamStatus').textContent = jammed.length > 0 ? `Jamming evaded on Ch ${s.jamming.active_channel}` : `Clean RF Ch ${s.jamming.active_channel}`;
    drawRadar(s.scan, edges, jammed);
  } catch (err) { console.error(err); }
}

window.tuneFmStation = async (freq) => {
  const res = await api('/api/fm/tune', 'POST', { freq: Number(freq) });
  speakConfirmation(res.status_msg || `Tuned ${res.station_name || freq}`);
  await refreshState();
};

$('scanFmBtn').addEventListener('click', async () => {
  $('scanFmBtn').disabled = true;
  $('scanFmBtn').textContent = 'Scanning HW...';
  try {
    const res = await api('/api/fm/scan', 'POST', {});
    speakConfirmation(res.status_msg || `Found ${(res.stations || []).length} RF FM stations`);
    await refreshState();
  } finally {
    $('scanFmBtn').disabled = false;
    $('scanFmBtn').textContent = 'Scan HW FM';
  }
});

$('playFmBtn').addEventListener('click', async () => {
  const res = await api('/api/fm/tune', 'POST', { freq: Number($('fmFreqSlider').value) });
  speakConfirmation(res.status_msg || `Checked ${res.station_name || 'FM Radio'}`);
  await refreshState();
});

$('stopFmBtn').addEventListener('click', async () => {
  await api('/api/fm/stop', 'POST', {});
  speakConfirmation('FM Radio stopped');
  await refreshState();
});

$('shareFmBtn').addEventListener('click', async () => {
  const res = await api('/api/fm/share', 'POST', { share: $('shareFmBtn').textContent.includes('OFF') });
  speakConfirmation(res.sharing ? 'Sharing FM radio to mesh' : 'FM share stopped');
  await refreshState();
});

$('fmFreqSlider').addEventListener('change', () => window.tuneFmStation(Number($('fmFreqSlider').value)));

updateRadiusLabel();
connectWS();
refreshState();
setInterval(refreshState, 3000);
