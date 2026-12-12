# WearBridge WhatsApp Media Relay (Solusi 4)

Modul ini adalah implementasi dari **Solusi 4**: Menampilkan foto/media WhatsApp dan Telegram pada Samsung Galaxy Watch 6 Classic ketika dipasangkan dengan iPhone melalui protokol ANCS + Local Wi-Fi HTTP Bridge.

---

## 1. Latar Belakang & Mengapa Butuh Solusi 4

Protokol **Apple Notification Center Service (ANCS)** di atas Bluetooth Low Energy (BLE) secara standar dari Apple **hanya mengirimkan teks** (`Title`, `Subtitle`, `Message`, `Date`, dsb). Apple tidak pernah menyediakan atribut biner untuk foto atau gambar media melalui ANCS publik (fitur gambar media tersebut diproteksi oleh Apple eksklusif untuk Apple Watch melalui IDS/APNs bridge milik Apple).

Oleh karena itu, ketika seseorang mengirim foto di WhatsApp atau Telegram ke iPhone Anda, yang dikirimkan iOS ke jam via BLE ANCS hanyalah teks string:
> `"📷 Foto"` atau `"📷 Photo"`

**Solusi 4** memecahkan batasan ini dengan memanfaatkan **Local Wi-Fi HTTP Bridge** yang tertanam di WearBridge Galaxy Watch:
1. Jam menjalankan HTTP Server internal pada port `8080`.
2. Endpoint `/api/push-media` menerima payload JSON dengan `imageBase64`.
3. Jam langsung menampilkan heads-up notification fluid Apple Watch style lengkap dengan foto resolusi tinggi!

---

## 2. Cara Penggunaan

### A. Pengujian Cepat via CLI (Mengirim Gambar Manual ke Jam)
Anda dapat langsung menguji pengiriman foto apa saja ke jam dengan skrip `push_media_cli.py`:

```bash
# Kirim notifikasi WhatsApp dengan foto:
python push_media_cli.py --ip 192.168.1.50 --title "Budi Santoso" --message "Lihat pemandangan liburan ini!" --image ./pantai.jpg

# Unggah foto profil kontak secara permanen ke jam:
python push_media_cli.py --ip 192.168.1.50 --avatar --name "Budi Santoso" --image ./foto_budi.png
```

### B. Otomatisasi via WhatsApp Relay Daemon
Jalankan daemon lokal:
```bash
python whatsapp_web_relay.py --watch-ip 192.168.1.50 --listen-port 5000
```
Hubungkan webhook bot WhatsApp (Baileys / Node.js / Python Playwright) ke:
`POST http://localhost:5000/webhook/whatsapp`

Format payload:
```json
{
  "sender": "Budi Santoso",
  "isGroup": false,
  "caption": "Pemandangan hari ini",
  "imageBase64": "data:image/jpeg;base64,..."
}
```

Jam akan bergetar dan menampilkan pop-up notifikasi terpusat dengan foto terlampir secara fluid!
