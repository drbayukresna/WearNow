const {
  default: makeWASocket,
  useMultiFileAuthState,
  DisconnectReason,
  downloadMediaMessage
} = require('@whiskeysockets/baileys');
const pino = require('pino');
const express = require('express');
const QRCode = require('qrcode');
const qrcodeTerminal = require('qrcode-terminal');
const axios = require('axios');
const fs = require('fs');
const path = require('path');

const app = express();
const PORT = process.env.PORT || 3000;
let WATCH_URL = process.env.WATCH_URL || 'http://wearbridge.local:8080';

// In-memory state
let currentQR = null;
let currentQRDataUrl = null;
let connectionStatus = 'initializing';
let connectedUser = null;
let syncedAvatarCount = 0;
let recentLogs = [];
let sock = null;

function addLog(msg) {
  const time = new Date().toLocaleTimeString();
  const entry = `[${time}] ${msg}`;
  console.log(entry);
  recentLogs.unshift(entry);
  if (recentLogs.length > 50) recentLogs.pop();
}

// -------------------------------------------------------------
// WhatsApp Multi-Device Connection Logic
// -------------------------------------------------------------
async function connectToWhatsApp() {
  const authDir = path.join(__dirname, 'auth_session');
  if (!fs.existsSync(authDir)) {
    fs.mkdirSync(authDir, { recursive: true });
  }

  const { state, saveCreds } = await useMultiFileAuthState(authDir);

  sock = makeWASocket({
    auth: state,
    logger: pino({ level: 'silent' }),
    printQRInTerminal: false,
    browser: ['WearBridge Galaxy Watch', 'Chrome', '124.0.0']
  });

  sock.ev.on('creds.update', saveCreds);

  sock.ev.on('connection.update', async (update) => {
    const { connection, lastDisconnect, qr } = update;

    if (qr) {
      currentQR = qr;
      connectionStatus = 'waiting_scan';
      try {
        currentQRDataUrl = await QRCode.toDataURL(qr, { width: 300, margin: 2 });
      } catch (_) {}

      addLog('Scan QR Code berikut via WhatsApp di iPhone Anda:');
      console.log('--------------------------------------------------');
      qrcodeTerminal.generate(qr, { small: true });
      console.log('--------------------------------------------------');
      addLog(`Atau buka antarmuka Web di: http://localhost:${PORT}`);
    }

    if (connection === 'close') {
      const shouldReconnect =
        lastDisconnect?.error?.output?.statusCode !== DisconnectReason.loggedOut;
      connectionStatus = 'disconnected';
      currentQR = null;
      currentQRDataUrl = null;
      addLog(`Koneksi WhatsApp terputus: ${lastDisconnect?.error?.message}. Reconnect=${shouldReconnect}`);
      if (shouldReconnect) {
        setTimeout(connectToWhatsApp, 3000);
      }
    } else if (connection === 'open') {
      connectionStatus = 'connected';
      currentQR = null;
      currentQRDataUrl = null;
      connectedUser = sock.user?.name || sock.user?.id || 'Terhubung';
      addLog(`✅ WhatsApp Multi-Device BERHASIL TERHUBUNG sebagai: ${connectedUser}`);
      addLog(`Target Galaxy Watch: ${WATCH_URL}`);

      // Auto-trigger full avatar synchronization in background
      setTimeout(syncAllContactAvatars, 2000);
    }
  });

  // Handle incoming messages & media
  sock.ev.on('messages.upsert', async (m) => {
    if (m.type !== 'notify') return;

    for (const msg of m.messages) {
      if (msg.key.fromMe) continue; // Skip messages sent by self

      try {
        await handleIncomingMessage(msg);
      } catch (err) {
        addLog(`Error processing incoming message: ${err.message}`);
      }
    }
  });
}

// -------------------------------------------------------------
// Message & Media Processing
// -------------------------------------------------------------
async function handleIncomingMessage(msg) {
  const from = msg.key.remoteJid || '';
  const isGroup = from.endsWith('@g.us');
  const pushName = msg.pushName || '';

  let senderName = pushName;
  if (!senderName) {
    senderName = from.split('@')[0];
  }

  const messageContent = msg.message;
  if (!messageContent) return;

  // 1. Ensure Contact Profile Picture is Synced
  fetchAndPushAvatar(from, senderName);

  // 2. Check if message has media (Photo / Image)
  const isImage = Boolean(messageContent.imageMessage);
  const isSticker = Boolean(messageContent.stickerMessage);

  if (isImage || isSticker) {
    const caption = messageContent.imageMessage?.caption || (isSticker ? '🎭 Stiker' : '📷 Foto');
    addLog(`Media diterima dari ${senderName} (${isGroup ? 'Grup' : 'Personal'}): ${caption}`);

    try {
      const buffer = await downloadMediaMessage(
        msg,
        'buffer',
        {},
        {
          logger: pino({ level: 'silent' }),
          reuploadRequest: sock.updateMediaMessage
        }
      );

      if (buffer && buffer.length > 0) {
        const base64Data = `data:image/jpeg;base64,${buffer.toString('base64')}`;
        await pushMediaToWatch({
          title: isGroup ? `${from.split('@')[0]} (${senderName})` : senderName,
          message: caption,
          appId: 'net.whatsapp.WhatsApp',
          imageBase64: base64Data
        });
        addLog(`✅ Sukses push foto resolusi tinggi ke Galaxy Watch!`);
      }
    } catch (e) {
      addLog(`Gagal download/push media: ${e.message}`);
    }
  }
}

// -------------------------------------------------------------
// Avatar Fetcher & Synchronizer
// -------------------------------------------------------------
const avatarCache = new Set();

async function fetchAndPushAvatar(jid, displayName) {
  if (avatarCache.has(jid)) return;
  avatarCache.add(jid);

  try {
    const pfpUrl = await sock.profilePictureUrl(jid, 'image').catch(() => null);
    if (!pfpUrl) return;

    // Download avatar image
    const response = await axios.get(pfpUrl, { responseType: 'arraybuffer', timeout: 5000 });
    const base64 = `data:image/jpeg;base64,${Buffer.from(response.data).toString('base64')}`;

    // Push to Galaxy Watch
    await axios.post(
      `${WATCH_URL}/api/upload-avatar`,
      {
        name: displayName,
        imageBase64: base64
      },
      { timeout: 4000 }
    );

    // Also push by phone number key if available
    const phone = jid.split('@')[0].replace(/[^0-9]/g, '');
    if (phone.length >= 6) {
      await axios.post(
        `${WATCH_URL}/api/upload-avatar`,
        {
          name: phone,
          imageBase64: base64
        },
        { timeout: 4000 }
      ).catch(() => {});
    }

    syncedAvatarCount++;
    addLog(`📷 Foto profil asli WhatsApp tersimpan di jam untuk: "${displayName}"`);
  } catch (_) {}
}

async function syncAllContactAvatars() {
  if (!sock || connectionStatus !== 'connected') {
    addLog('Tidak dapat sinkronisasi: WhatsApp belum terhubung.');
    return;
  }

  addLog('Memulai sinkronisasi massal seluruh foto profil kontak WhatsApp ke Galaxy Watch...');

  try {
    const chats = await sock.groupFetchAllParticipating().catch(() => ({}));
    const groupJids = Object.keys(chats);

    let bulkContacts = [];

    // 1. Fetch group profile pictures
    for (const gJid of groupJids.slice(0, 30)) {
      try {
        const metadata = chats[gJid];
        const gName = metadata.subject || gJid.split('@')[0];
        const pfpUrl = await sock.profilePictureUrl(gJid, 'image').catch(() => null);
        if (pfpUrl) {
          const res = await axios.get(pfpUrl, { responseType: 'arraybuffer', timeout: 4000 });
          bulkContacts.push({
            name: gName,
            phone: gJid.split('@')[0],
            imageBase64: `data:image/jpeg;base64,${Buffer.from(res.data).toString('base64')}`
          });
        }
      } catch (_) {}
    }

    if (bulkContacts.length > 0) {
      await axios.post(
        `${WATCH_URL}/api/bulk-upload-avatars`,
        { contacts: bulkContacts },
        { timeout: 8000 }
      );
      syncedAvatarCount += bulkContacts.length;
      addLog(`✅ Sukses mengirim ${bulkContacts.length} foto profil grup ke Galaxy Watch!`);
    }
  } catch (err) {
    addLog(`Error saat bulk sync: ${err.message}`);
  }
}

async function pushMediaToWatch(payload) {
  try {
    await axios.post(`${WATCH_URL}/api/push-media`, payload, { timeout: 5000 });
  } catch (e) {
    // Retry with wearbridge.local if IP failed, or vice versa
    addLog(`Push media warning: ${e.message}`);
  }
}

// -------------------------------------------------------------
// Web Dashboard & QR Scan Portal
// -------------------------------------------------------------
app.use(express.json());

app.get('/', (req, res) => {
  res.send(`
<!DOCTYPE html>
<html lang="id">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>WearBridge WhatsApp Multi-Device Portal</title>
  <style>
    body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; background: #0B0F19; color: #F8FAFC; margin: 0; padding: 24px; text-align: center; }
    .card { background: rgba(22, 31, 48, 0.85); border: 1px solid rgba(255,255,255,0.1); border-radius: 20px; padding: 28px; max-width: 500px; margin: 0 auto; box-shadow: 0 10px 30px rgba(0,0,0,0.5); }
    h1 { font-size: 20px; margin: 0 0 10px 0; color: #60A5FA; }
    .status-badge { display: inline-flex; align-items: center; gap: 8px; border-radius: 20px; padding: 6px 16px; font-size: 13px; font-weight: 600; margin-bottom: 20px; }
    .status-connected { background: rgba(16, 185, 129, 0.15); color: #10B981; border: 1px solid rgba(16, 185, 129, 0.3); }
    .status-waiting { background: rgba(245, 158, 11, 0.15); color: #F59E0B; border: 1px solid rgba(245, 158, 11, 0.3); }
    .qr-box { background: white; padding: 16px; border-radius: 16px; display: inline-block; margin: 16px 0; }
    .qr-box img { width: 240px; height: 240px; display: block; }
    .btn { display: inline-block; padding: 10px 20px; background: #2563EB; color: white; border-radius: 10px; text-decoration: none; font-weight: 600; border: none; cursor: pointer; margin-top: 10px; }
    .btn-sync { background: #10B981; }
    .logs-box { background: #0F172A; border-radius: 12px; padding: 14px; text-align: left; font-family: monospace; font-size: 11px; max-height: 200px; overflow-y: auto; color: #94A3B8; margin-top: 20px; }
    .log-item { margin-bottom: 4px; }
  </style>
</head>
<body>
  <div class="card">
    <h1>WearBridge WhatsApp Multi-Device</h1>
    <div style="font-size: 13px; color: #94A3B8; margin-bottom: 16px;">Jembatan Penghubung Sesi WhatsApp Asli ke Samsung Galaxy Watch 6 Classic</div>

    <div class="status-badge ${connectionStatus === 'connected' ? 'status-connected' : 'status-waiting'}">
      ● ${connectionStatus === 'connected' ? `Terhubung (${connectedUser})` : connectionStatus === 'waiting_scan' ? 'Menunggu Scan QR dari iPhone' : 'Menghubungkan...'}
    </div>

    ${
      connectionStatus === 'waiting_scan' && currentQRDataUrl
        ? `
        <div style="font-size: 13px; color: #CBD5E1;">Buka <strong>WhatsApp di iPhone</strong> > <strong>Pengaturan</strong> > <strong>Perangkat Tertaut</strong> > <strong>Tautkan Perangkat</strong>, lalu scan QR ini:</div>
        <div class="qr-box">
          <img src="${currentQRDataUrl}" alt="Scan QR">
        </div>
        <div style="font-size: 12px; color: #94A3B8;">QR akan otomatis refresh jika kedaluwarsa.</div>
      `
        : ''
    }

    ${
      connectionStatus === 'connected'
        ? `
        <div style="background: rgba(16, 185, 129, 0.1); border: 1px solid rgba(16, 185, 129, 0.3); border-radius: 14px; padding: 18px; margin: 16px 0;">
          <div style="font-size: 15px; font-weight: 700; color: #10B981; margin-bottom: 6px;">🎉 Sesi WhatsApp Aktif</div>
          <div style="font-size: 12px; color: #CBD5E1; margin-bottom: 12px;">Foto profil aktual dari kontak & grup WhatsApp akan langsung diteruskan ke Galaxy Watch secara real-time.</div>
          <button class="btn btn-sync" onclick="fetch('/api/sync-all-avatars', {method:'POST'}).then(() => alert('Sinkronisasi massal dimulai! Cek log di bawah.'))">🔄 Sync Seluruh Foto Profil Kontak ke Jam</button>
        </div>
      `
        : ''
    }

    <div style="margin-top: 14px; font-size: 12px; color: #64748B;">
      Target Jam: <strong>${WATCH_URL}</strong> | Total Foto Profil Terkirim: <strong>${syncedAvatarCount}</strong>
    </div>

    <div class="logs-box">
      ${recentLogs.map((l) => `<div class="log-item">${escapeHtml(l)}</div>`).join('')}
    </div>
  </div>

  <script>
    function escapeHtml(text) {
      var map = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#039;' };
      return text.replace(/[&<>"']/g, function(m) { return map[m]; });
    }
    // Auto reload to keep state fresh
    setTimeout(() => { location.reload(); }, 4000);
  </script>
</body>
</html>
  `);
});

app.post('/api/sync-all-avatars', async (req, res) => {
  syncAllContactAvatars();
  res.json({ status: 'started' });
});

app.get('/api/status', (req, res) => {
  res.json({
    status: connectionStatus,
    connectedUser,
    syncedAvatarCount,
    watchUrl: WATCH_URL
  });
});

app.listen(PORT, () => {
  addLog(`WearBridge WhatsApp Multi-Device Bridge berjalan di port ${PORT}`);
  addLog(`Buka http://localhost:${PORT} di browser untuk melihat antarmuka & QR Code.`);
  connectToWhatsApp();
});
