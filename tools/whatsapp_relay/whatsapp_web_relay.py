#!/usr/bin/env python3
"""
WearBridge WhatsApp Web Relay Daemon (Solusi 4)
-----------------------------------------------
Relay daemon yang menghubungkan WhatsApp Web dengan Samsung Galaxy Watch via Wi-Fi lokal.
Ketika pesan media (foto/gambar) masuk di WhatsApp:
1. Skrip ini mengunduh gambar tersebut.
2. Mengonversi gambar menjadi base64.
3. Mengirimkan HTTP POST ke http://<watch-ip>:8080/api/push-media.
4. Jam tangan Galaxy Watch memunculkan notifikasi Apple Watch Style lengkap dengan foto preview!

Persyaratan:
  pip install flask requests

Mode Webhook / Bridge:
  Jalankan server webhook lokal ini untuk menerima payload dari WhatsApp Web API / Baileys:
  python whatsapp_web_relay.py --watch-ip 192.168.1.50
"""

import argparse
import base64
import json
import logging
from flask import Flask, request, jsonify
import requests

logging.basicConfig(level=logging.INFO, format="%(asctime)s [%(levelname)s] %(message)s")
app = Flask(__name__)

WATCH_IP = "192.168.1.50"
WATCH_PORT = 8080

@app.route("/webhook/whatsapp", methods=["POST"])
def whatsapp_webhook():
    """
    Menerima event incoming message dari WhatsApp Web bot / Baileys / WPPConnect.
    Payload yang didukung:
    {
      "sender": "Budi Santoso",
      "isGroup": false,
      "groupName": "",
      "caption": "Lihat pemandangan ini!",
      "imageBase64": "data:image/jpeg;base64,..."
    }
    """
    data = request.json or {}
    sender = data.get("sender", "WhatsApp Contact")
    is_group = data.get("isGroup", False)
    group_name = data.get("groupName", "")
    caption = data.get("caption", "📷 Foto")
    image_b64 = data.get("imageBase64", "")

    title = f"{group_name} ({sender})" if is_group and group_name else sender
    message = caption

    logging.info(f"Menerima media WhatsApp dari: {title}")

    if not image_b64:
        return jsonify({"status": "ignored", "reason": "No image data"}), 400

    # Kirim ke Galaxy Watch
    watch_url = f"http://{WATCH_IP}:{WATCH_PORT}/api/push-media"
    payload = {
        "title": title,
        "message": message,
        "appId": "net.whatsapp.WhatsApp",
        "imageBase64": image_b64
    }

    try:
        res = requests.post(watch_url, json=payload, timeout=4)
        logging.info(f"Terkirim ke Galaxy Watch! Response status: {res.status_code}")
        return jsonify({"status": "pushed_to_watch", "watch_response": res.text}), 200
    except Exception as e:
        logging.error(f"Gagal push ke jam: {e}")
        return jsonify({"status": "error", "message": str(e)}), 502

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="WearBridge WhatsApp Relay Daemon")
    parser.add_argument("--watch-ip", required=True, help="IP Address Samsung Galaxy Watch di Wi-Fi")
    parser.add_argument("--watch-port", type=int, default=8080, help="Port Web Server WearBridge (default: 8080)")
    parser.add_argument("--listen-port", type=int, default=5000, help="Port Webhook lokal (default: 5000)")
    args = parser.parse_args()

    WATCH_IP = args.watch_ip
    WATCH_PORT = args.watch_port

    logging.info(f"WearBridge WhatsApp Relay aktif!")
    logging.info(f"Target Jam: http://{WATCH_IP}:{WATCH_PORT}")
    logging.info(f"Mendengarkan Webhook di: http://0.0.0.0:{args.listen_port}/webhook/whatsapp")

    app.run(host="0.0.0.0", port=args.listen_port)
