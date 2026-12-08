// LocQ Messenger UI - Real OS Bluetooth + WebSocket Ephemeral Audio + E2E Mesh
let dmcChannel = 1;
let voiceState = { mode: 'idle', muted: false, ptt: false };
let advertising = false;
let ws = null;
let audioCtx = null;
let micStream = null;
let micProcessor = null;
let pttPressed = false;
let lastInboxCount = 0;

const $ = (id) => document.getElementById(id);

async function api(path, method = 'GET', body = null) {
  const opts = { method, headers: {} };
  if (body !== null) {
    opts.headers['Content-Type'] = 'application/json';
    opts.body = JSON.stringify(body);
  }
  const res = await fetch(path, opts);
  return res.json();
}

// --- WebSocket & Real Microphone / Audio Playback ---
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
    if (ev.data instanceof ArrayBuffer) {
      playPcmChunk(ev.data);
    }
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

// --- Scanner & Field Controls ---
function updateRadiusLabel() {
  const r = Number($('radiusSlider').value);
  const boosted = $('boostToggle').checked;
  $('radiusVal').textContent = r;
  $('effectiveRadius').textContent = boosted ? `(Effective: ${Math.round(r * 2.5)}m)` : '';
  const badge = $('fieldBadge');
  badge.textContent = boosted ? 'INCREASED FIELD (ACTIVE)' : 'STANDARD FIELD';
  badge.className = boosted ? 'tag boosted' : 'tag';
}

$('radiusSlider').addEventListener('input', updateRadiusLabel);
$('boostToggle').addEventListener('change', updateRadiusLabel);

$('scanBtn').addEventListener('click', async () => {
  if ('Notification' in window && Notification.permission === 'default') {
    Notification.requestPermission().catch(() => {});
  }
  $('scanBtn').disabled = true;
  $('scanBtn').textContent = 'Scanning Radio...';
  try {
    const radius_m = Number($('radiusSlider').value);
    const boosted = $('boostToggle').checked;
    await api('/api/scan', 'POST', { radius_m, boosted });
    await refreshState();
  } finally {
    $('scanBtn').disabled = false;
    $('scanBtn').textContent = 'Scan Local Area';
  }
});

$('advBtn').addEventListener('click', async () => {
  advertising = !advertising;
  await api('/api/advertise', 'POST', { enable: advertising });
  $('advBtn').textContent = advertising ? 'Discoverable: ON' : 'Discoverable: OFF';
  $('advBtn').className = advertising ? 'btn success sm' : 'btn secondary sm';
});

$('fromInput').addEventListener('change', async () => {
  const id = $('fromInput').value.trim();
  if (id) await api('/api/identity', 'POST', { id });
});

$('sendBtn').addEventListener('click', async () => {
  const from = $('fromInput').value.trim() || 'Local-Node';
  const to = $('toSelect').value;
  const text = $('msgInput').value;
  if (!to || !text) return;
  const res = await api('/api/send', 'POST', { from, to, text });
  if (res.status === 'delivered') {
    const route = Array.isArray(res.path) ? res.path.join(' -> ') : `${from} -> ${to}`;
    $('sendResult').innerHTML =
      `<strong style="color:#10b981">DELIVERED &amp; SELF-DESTRUCTED</strong> (${res.id}) via <code>${route}</code>`;
  } else {
    $('sendResult').innerHTML =
      `<strong style="color:#f59e0b">HELD (ENCRYPTED)</strong> (${res.id}) &mdash; no clean route to <code>${to}</code>`;
  }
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

// --- Cardo Packtalk Edge DMC Controls ---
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
  await refreshState();
});

$('endCallBtn').addEventListener('click', async () => {
  await api('/api/voice/end', 'POST', {});
  stopMic();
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
$('pttHoldBtn').addEventListener('mouseleave', () => { pttPressed = false; });

window.connectPeer = async (peerId) => {
  const res = await api('/api/connect', 'POST', { peer: peerId });
  if (!res.ok) {
    $('sendResult').innerHTML = `<span style="color:#f59e0b">RFCOMM connect to <code>${peerId}</code>: ${res.error || 'device not running LocQ service'}</span>`;
  }
  await refreshState();
};

window.callPeer = async (peerId) => {
  await api('/api/voice/call', 'POST', { peer: peerId });
  await startMic();
  await refreshState();
};

window.burnInbox = async (msgId) => {
  await api('/api/inbox/burn', 'POST', { id: msgId });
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
  const w = canvas.width;
  const h = canvas.height;
  const cx = w / 2;
  const cy = h / 2;
  const maxR = (w / 2) - 18;

  ctx.clearRect(0, 0, w, h);

  const boosted = scan && scan.boosted;
  const effRadius = (scan ? scan.radius_m : 60) * (boosted ? 2.5 : 1);

  ctx.strokeStyle = boosted ? 'rgba(16, 185, 129, 0.25)' : 'rgba(59, 130, 246, 0.22)';
  ctx.lineWidth = 1;
  [0.33, 0.66, 1.0].forEach((f) => {
    ctx.beginPath();
    ctx.arc(cx, cy, maxR * f, 0, Math.PI * 2);
    ctx.stroke();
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
    const p1 = positions[e.from];
    const p2 = positions[e.to];
    if (!p1 || !p2) return;
    const key1 = `${e.from}->${e.to}`;
    const key2 = `${e.to}->${e.from}`;
    const isJammed = jammedLinks.includes(key1) || jammedLinks.includes(key2);
    ctx.strokeStyle = isJammed ? 'rgba(239, 68, 68, 0.8)' : 'rgba(16, 185, 129, 0.55)';
    ctx.lineWidth = isJammed ? 2 : 1.5;
    ctx.setLineDash(isJammed ? [4, 4] : []);
    ctx.beginPath();
    ctx.moveTo(p1.x, p1.y);
    ctx.lineTo(p2.x, p2.y);
    ctx.stroke();
    ctx.setLineDash([]);
  });

  ctx.fillStyle = '#3b82f6';
  ctx.beginPath();
  ctx.arc(cx, cy, 7, 0, Math.PI * 2);
  ctx.fill();
  ctx.fillStyle = '#e6edf7';
  ctx.font = '11px sans-serif';
  ctx.fillText('LOCAL', cx + 10, cy + 4);

  peers.forEach((p, idx) => {
    const pos = positions[p.id];
    if (!pos) return;
    ctx.fillStyle = p.connected ? '#10b981' : (idx === 0 ? '#06b6d4' : '#94a3b8');
    ctx.beginPath();
    ctx.arc(pos.x, pos.y, idx === 0 ? 6 : 5, 0, Math.PI * 2);
    ctx.fill();
    ctx.fillStyle = '#cbd5e1';
    ctx.font = '10px sans-serif';
    ctx.fillText(`${p.name || p.id}`, pos.x + 8, pos.y + 3);
  });
}

async function refreshState() {
  try {
    const s = await api('/api/state');
    $('adapterName').textContent = s.native_port ? `${s.adapter} (HW)` : `${s.adapter} (SIM)`;
    $('rfChannel').textContent = s.jamming.active_channel;
    $('evasionCount').textContent = s.jamming.evasion_count;

    voiceState = s.voice;
    $('voiceMode').textContent = s.voice.mode.toUpperCase();
    $('muteBtn').textContent = s.voice.muted ? 'Mic: MUTED' : 'Mic: LIVE';
    $('pttBtn').textContent = s.voice.ptt ? 'Mode: PTT' : 'Mode: VOX (Open Mic)';
    $('pttHoldBtn').style.display = s.voice.ptt ? 'inline-block' : 'none';

    const meter = $('meterBars');
    if (s.voice.mode === 'dmc_mesh') {
      $('callStatusText').textContent = `DMC Mesh Active on Channel ${s.voice.dmc_channel} (${s.voice.muted ? 'Muted' : 'Live Mic'})`;
      meter.className = s.voice.muted ? 'meter-bars' : 'meter-bars active';
    } else if (s.voice.mode === 'private_call') {
      $('callStatusText').textContent = `Private Intercom Call with ${s.voice.peer} (${s.voice.muted ? 'Muted' : 'Live Mic'})`;
      meter.className = s.voice.muted ? 'meter-bars' : 'meter-bars active';
    } else {
      $('callStatusText').textContent = 'Intercom idle — join a DMC channel or call a connected peer.';
      meter.className = 'meter-bars';
    }

    const peers = (s.scan && s.scan.peers) ? s.scan.peers : [];
    $('peerCount').textContent = peers.length;

    // Populate recipient dropdown strictly from real scanned peers
    const prevTo = $('toSelect').value;
    $('toSelect').innerHTML = peers.length === 0
      ? '<option value="">-- Scan to discover Bluetooth devices --</option>'
      : peers.map((p) => `<option value="${p.id}">${p.name || p.id} (${p.address || p.id})</option>`).join('');
    if (prevTo && peers.some((p) => p.id === prevTo)) $('toSelect').value = prevTo;

    if (peers.length > 0) {
      const best = peers[0];
      $('nearestBox').innerHTML =
        `<strong>Nearest Best Device:</strong> ${best.name || best.id} (${best.id}) &bull; Stab <strong>${best.stability}</strong> &bull; ${best.rssi} dBm`;
    } else {
      $('nearestBox').innerHTML = '<span class="muted">No Bluetooth devices in current scan. Click <strong>Scan Local Area</strong>.</span>';
    }

    $('peersList').innerHTML = peers.map((p) => {
      const q = p.rssi >= -60 ? 'STRONG' : (p.rssi >= -75 ? 'FAIR' : 'WEAK');
      const qc = p.rssi >= -60 ? 'sig-strong' : (p.rssi >= -75 ? 'sig-fair' : 'sig-weak');
      return `
      <div class="item-row">
        <div>
          <strong>${p.name || p.id}</strong><span class="sig-badge ${qc}">${q}</span> <span class="muted">(${p.id})</span><br>
          <span class="muted">RSSI ${p.rssi} dBm &bull; Stab ${p.stability} &bull; ${p.connected ? 'CONNECTED' : 'Discovered'}</span>
        </div>
        <div style="display:flex;gap:6px">
          <button class="btn sm secondary" onclick="connectPeer('${p.id}')">Connect</button>
          <button class="btn sm success" onclick="callPeer('${p.id}')">Call</button>
        </div>
      </div>`;
    }).join('');

    // Live ephemeral inbox
    const inbox = s.inbox || [];
    $('inboxCount').textContent = inbox.length;
    if (inbox.length > lastInboxCount && 'Notification' in window && Notification.permission === 'granted') {
      const latest = inbox[0];
      new Notification(`LocQ Message from ${latest.from}`, { body: latest.text, icon: 'logo.svg' });
    }
    lastInboxCount = inbox.length;
    $('inboxList').innerHTML = inbox.length === 0
      ? '<div class="muted" style="font-size:0.84rem">No incoming messages.</div>'
      : inbox.map((m) => `
        <div class="item-row">
          <div><strong>${m.from}</strong>: ${m.text}</div>
          <button class="btn sm danger-outline" onclick="burnInbox('${m.id}')">Burn</button>
        </div>
      `).join('');

    // Held messages
    const held = s.held || [];
    $('heldCount').textContent = held.length;
    $('heldList').innerHTML = held.length === 0
      ? '<div class="muted" style="font-size:0.84rem">No held messages (store clean).</div>'
      : held.map((m) => `
        <div class="item-row">
          <div><strong>${m.id}</strong>: ${m.from} &rarr; ${m.to}</div>
          <span class="tag">ENCRYPTED</span>
        </div>
      `).join('');

    const jammed = s.jamming.jammed_links || [];
    const edges = s.edges || [];
    $('edgesList').innerHTML = edges.length === 0
      ? '<div class="muted" style="font-size:0.84rem">No active links. Click Scan Local Area or Connect.</div>'
      : edges.map((e) => {
          const key = `${e.from}->${e.to}`;
          const isJammed = jammed.includes(key) || jammed.includes(`${e.to}->${e.from}`);
          return `
            <div class="item-row ${isJammed ? 'jammed' : ''}">
              <div>
                <strong>${e.from} &harr; ${e.to}</strong>
                <span class="muted"> (Stab: ${e.stability})</span>
                ${isJammed ? '<span style="color:#ef4444;font-weight:600"> [JAMMED]</span>' : ''}
              </div>
              ${isJammed
                ? `<button class="btn sm secondary" onclick="clearJam('${key}')">Clear Jam</button>`
                : `<button class="btn sm danger-outline" onclick="evadeJam('${key}')">Evade Jam</button>`}
            </div>
          `;
        }).join('');

    $('jamStatus').textContent = jammed.length > 0
      ? `Jamming detected on ${jammed.join(', ')} — hopped to clean RF channel ${s.jamming.active_channel} and rerouting.`
      : `All links clean on RF channel ${s.jamming.active_channel}.`;

    drawRadar(s.scan, edges, jammed);
  } catch (err) {
    console.error('Failed to refresh state:', err);
  }
}

updateRadiusLabel();
connectWS();
refreshState();
setInterval(refreshState, 3000);
