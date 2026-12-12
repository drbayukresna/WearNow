#!/usr/bin/env python3
"""
WearBridge Media Push CLI (Solusi 4)
Sends rich photo/media notifications and contact avatars directly to Samsung Galaxy Watch running WearBridge.

Usage:
  # Push an image notification to watch:
  python push_media_cli.py --ip 192.168.1.50 --title "Budi Santoso" --message "Foto pemandangan" --image ./sample.jpg

  # Upload a contact avatar to watch:
  python push_media_cli.py --ip 192.168.1.50 --avatar --name "Budi Santoso" --image ./budi.png
"""

import argparse
import base64
import json
import os
import sys
import urllib.request
import urllib.error

def image_to_base64(image_path: str) -> str:
    if not os.path.exists(image_path):
        print(f"Error: File tidak ditemukan: {image_path}")
        sys.exit(1)
    with open(image_path, "rb") as f:
        encoded = base64.b64encode(f.read()).decode("utf-8")
    return f"data:image/jpeg;base64,{encoded}"

def push_media(ip: str, port: int, title: str, message: str, image_base64: str, app_id: str = "net.whatsapp.WhatsApp"):
    url = f"http://{ip}:{port}/api/push-media"
    payload = {
        "title": title,
        "message": message,
        "appId": app_id,
        "imageBase64": image_base64
    }
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=5) as response:
            res_body = response.read().decode("utf-8")
            print(f"✅ Sukses mengirim notifikasi media ke Galaxy Watch ({url})")
            print(f"Response: {res_body}")
    except urllib.error.URLError as e:
        print(f"❌ Gagal menghubungi jam di {url}: {e.reason}")

def upload_avatar(ip: str, port: int, name: str, image_base64: str):
    url = f"http://{ip}:{port}/api/upload-avatar"
    payload = {
        "name": name,
        "imageBase64": image_base64
    }
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=5) as response:
            res_body = response.read().decode("utf-8")
            print(f"✅ Sukses mengunggah foto profil untuk '{name}' ke Galaxy Watch ({url})")
            print(f"Response: {res_body}")
    except urllib.error.URLError as e:
        print(f"❌ Gagal menghubungi jam di {url}: {e.reason}")

def main():
    parser = argparse.ArgumentParser(description="WearBridge Media Push Client")
    parser.add_argument("--ip", required=True, help="IP address Samsung Galaxy Watch di jaringan Wi-Fi lokal")
    parser.add_argument("--port", type=int, default=8080, help="Port Web Server WearBridge (default: 8080)")
    parser.add_argument("--avatar", action="store_true", help="Mode upload foto profil avatar kontak")
    parser.add_argument("--name", help="Nama kontak jika mode avatar aktif")
    parser.add_argument("--title", default="WhatsApp Media", help="Judul notifikasi / Pengirim")
    parser.add_argument("--message", default="📷 Foto baru diterima", help="Isi pesan notifikasi")
    parser.add_argument("--image", required=True, help="Path file gambar (JPEG / PNG)")
    parser.add_argument("--app-id", default="net.whatsapp.WhatsApp", help="Bundle ID aplikasi")

    args = parser.parse_args()

    img_b64 = image_to_base64(args.image)

    if args.avatar:
        contact_name = args.name or args.title
        upload_avatar(args.ip, args.port, contact_name, img_b64)
    else:
        push_media(args.ip, args.port, args.title, args.message, img_b64, args.app_id)

if __name__ == "__main__":
    main()
