# WearBridge WhatsApp Multi-Device Companion Bridge

Jembatan resmi berbasis protokol **WhatsApp Multi-Device Linked Devices** untuk meneruskan foto profil kontak aktual dan media (foto chat) WhatsApp ke **Samsung Galaxy Watch 6 Classic**.

---

## 🌟 Fitur Utama

1. **Foto Profil Asli WhatsApp Langsung dari Server**:
   - Menghubungkan sesi WhatsApp resmi sebagai *Companion Device* (Perangkat Tertaut).
   - Mengambil URL foto profil resolusi tinggi asli langsung dari server CDN WhatsApp (`pps.whatsapp.net`).
   - Meneruskan foto kontak dan foto grup secara otomatis ke penyimpanan lokal Galaxy Watch via API WearBridge.
2. **Media/Foto Chat Masuk Real-Time**:
   - Saat seseorang mengirim foto di chat WhatsApp, bridge ini langsung mengunduh gambar tersebut secara terdekripsi.
   - Mengirimkannya ke endpoint `/api/push-media` di jam tangan sehingga jam langsung bergetar dan menampilkan *rich photo preview* gaya Apple Watch.
3. **1-Tap QR Scan**:
   - Cukup scan QR sekali dari menu **WhatsApp iPhone > Pengaturan > Perangkat Tertaut > Tautkan Perangkat**.
   - Sesi tersimpan permanen di folder `auth_session` sehingga tidak perlu scan ulang setiap kali dijalankan.
4. **Portal Web Terpadu (`http://localhost:3000`)**:
   - Menampilkan QR Code visual, status koneksi, dan tombol sinkronisasi massal seluruh kontak.

---

## 🚀 Cara Menjalankan

### Cara 1: Menggunakan File Batch (Paling Praktis di Windows)
Cukup klik ganda file:
`start_whatsapp_bridge.bat`

### Cara 2: Melalui Terminal / Command Prompt
```bash
cd d:\wearbridgeupgrade\tools\whatsapp_multi_device_bridge
npm start
```

### Langkah Penghubungan:
1. Jalankan bridge dengan salah satu cara di atas.
2. Buka browser di komputer atau iPhone: `http://localhost:3000` (atau scan QR yang muncul di terminal).
3. Di iPhone Anda:
   - Buka aplikasi **WhatsApp**.
   - Buka **Pengaturan (Settings)** > **Perangkat Tertaut (Linked Devices)**.
   - Ketuk **Tautkan Perangkat (Link a Device)**.
   - Arahkan kamera iPhone ke QR Code.
4. Begitu terhubung:
   - Status berubah menjadi hijau (**Terhubung**).
   - Seluruh foto profil kontak dan grup WhatsApp akan disinkronkan secara otomatis ke Galaxy Watch 6 Classic!
