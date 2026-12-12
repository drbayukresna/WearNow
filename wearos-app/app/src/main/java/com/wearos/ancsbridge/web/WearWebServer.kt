package com.wearos.ancsbridge.web

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.Vibrator
import android.util.Base64
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.BuildConfig
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ancs.AncsService
import com.wearos.ancsbridge.ancs.AvatarManager
import com.wearos.ancsbridge.data.AppDatabase
import com.wearos.ancsbridge.data.NotificationEntity
import com.wearos.ancsbridge.model.AppFilterManager
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.ota.OtaUpdateManager
import com.wearos.ancsbridge.ota.OtaUpdateState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.PrintWriter
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

/**
 * On-Demand Embedded HTTP Server running on Wear OS (Port 8080).
 * - Server & Wi-Fi are ON-DEMAND to maximize battery life (Normal Mode).
 * - Auto-stops after 10 minutes of inactivity if no client requests arrive.
 * - Serves a fluid, modern SyncWear-style Web Controller with Light / Dark Mode.
 */
class WearWebServer(private val context: Context) {

    companion object {
        private const val TAG = "WearWebServer"
        const val DEFAULT_PORT = 8080
        private const val INACTIVITY_TIMEOUT_MS = 300_000L // 5 minutes

        fun getLocalIpAddress(): String? {
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces()
                while (interfaces.hasMoreElements()) {
                    val iface = interfaces.nextElement()
                    if (iface.isLoopback || !iface.isUp) continue

                    val addresses = iface.inetAddresses
                    while (addresses.hasMoreElements()) {
                        val addr = addresses.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            return addr.hostAddress
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error resolving IP address: ${e.message}")
            }
            return null
        }

        fun getServerUrl(port: Int = DEFAULT_PORT): String? {
            val ip = getLocalIpAddress() ?: return null
            return "http://$ip:$port"
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null
    private var timeoutJob: Job? = null

    private val _isRunningFlow = MutableStateFlow(false)
    val isRunningFlow: StateFlow<Boolean> = _isRunningFlow.asStateFlow()
    val isRunning: Boolean get() = _isRunningFlow.value

    private val _sessionPinFlow = MutableStateFlow<String?>(null)
    val sessionPinFlow: StateFlow<String?> = _sessionPinFlow.asStateFlow()

    private val appFilterManager = AppFilterManager(context)
    private val database = AppDatabase.getInstance(context)
    private var lastActivityTime = System.currentTimeMillis()

    fun start(port: Int = DEFAULT_PORT) {
        if (serverJob != null && serverJob?.isActive == true) return

        val pin = WebAuthHelper.generateSessionPin()
        _sessionPinFlow.value = pin

        serverJob = scope.launch {
            try {
                serverSocket = ServerSocket(port)
                _isRunningFlow.value = true
                resetInactivityTimer()
                WearNsdManager.registerService(context, port)
                Log.i(TAG, "WearWebServer started on-demand at ${getLocalIpAddress()}:$port (http://wearnow.local:$port)")

                while (isActive) {
                    val socket = serverSocket?.accept() ?: break
                    launch {
                        handleClient(socket)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "WearWebServer stopped: ${e.message}")
            } finally {
                _isRunningFlow.value = false
                _sessionPinFlow.value = null
                WearNsdManager.unregisterService()
            }
        }
    }

    fun stop() {
        timeoutJob?.cancel()
        timeoutJob = null
        try {
            serverSocket?.close()
            serverSocket = null
        } catch (_: Exception) {}
        serverJob?.cancel()
        serverJob = null
        _isRunningFlow.value = false
        _sessionPinFlow.value = null
        WearNsdManager.unregisterService()
        Log.i(TAG, "WearWebServer stopped (Wi-Fi can sleep)")
    }

    private fun resetInactivityTimer() {
        lastActivityTime = System.currentTimeMillis()
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(INACTIVITY_TIMEOUT_MS)
            Log.i(TAG, "Web server inactivity timeout reached (5 min). Auto-stopping to save battery.")
            stop()
        }
    }

    private fun isPassivePollPath(cleanPath: String): Boolean =
        cleanPath == "/api/status" ||
            cleanPath == "/api/notifications" ||
            cleanPath == "/api/wa/status" ||
            cleanPath == "/api/ota/status"

    private suspend fun handleClient(socket: Socket) = withContext(Dispatchers.IO) {
        try {
            socket.soTimeout = 15_000
            val rawIn = BufferedInputStream(socket.getInputStream(), 65536)
            val writer = PrintWriter(socket.getOutputStream(), true)

            val requestLine = readLineFromStream(rawIn) ?: return@withContext
            val parts = requestLine.split(" ")
            if (parts.size < 2) return@withContext

            val method = parts[0].uppercase()
            val rawPath = parts[1]
            val cleanPath = WebAuthHelper.stripQuery(rawPath)
            if (!isPassivePollPath(cleanPath)) {
                resetInactivityTimer()
            }

            var contentLength = 0
            var cookieHeader: String? = null
            var pinHeader: String? = null
            var headerLine = readLineFromStream(rawIn)
            while (!headerLine.isNullOrEmpty()) {
                val colonIdx = headerLine.indexOf(':')
                if (colonIdx > 0) {
                    val key = headerLine.substring(0, colonIdx).trim()
                    val value = headerLine.substring(colonIdx + 1).trim()
                    when {
                        key.equals("Content-Length", ignoreCase = true) -> {
                            contentLength = value.toIntOrNull() ?: -1
                        }
                        key.equals("Cookie", ignoreCase = true) -> {
                            cookieHeader = value
                        }
                        key.equals(WebAuthHelper.HEADER_PIN, ignoreCase = true) -> {
                            pinHeader = value
                        }
                    }
                }
                headerLine = readLineFromStream(rawIn)
            }

            val maxBodyBytes = WebAuthHelper.maxAllowedBodyBytes(cleanPath)
            if (contentLength < 0 || contentLength > maxBodyBytes) {
                sendResponse(
                    writer,
                    413,
                    "application/json",
                    """{"status":"error","message":"Payload terlalu besar (maks ${maxBodyBytes / 1024} KB)"}"""
                )
                return@withContext
            }

            if (cleanPath == "/api/upload-apk" || cleanPath == "/api/bulk-upload-avatars") {
                socket.soTimeout = 60_000
            }

            // Public static routes needed before/without auth (icons, PWA manifest, BLE pairing info)
            if (method == "GET" && cleanPath == "/apple-touch-icon.png") {
                handleAppleTouchIcon(socket.getOutputStream())
                return@withContext
            }
            if (method == "GET" && cleanPath == "/manifest.json") {
                val manifest = """{
  "name": "WearNow Controller",
  "short_name": "WearNow",
  "start_url": "/",
  "display": "standalone",
  "background_color": "#0f172a",
  "theme_color": "#1e293b",
  "icons": [
    {
      "src": "/apple-touch-icon.png",
      "sizes": "192x192",
      "type": "image/png"
    }
  ]
}"""
                sendResponse(writer, 200, "application/json", manifest)
                return@withContext
            }
            if (method == "GET" && cleanPath == "/sw.js") {
                val sw = """
self.addEventListener('install', (e) => { self.skipWaiting(); });
self.addEventListener('activate', (e) => { e.waitUntil(clients.claim()); });
self.addEventListener('fetch', (e) => { e.respondWith(fetch(e.request).catch(() => caches.match(e.request))); });
""".trimIndent()
                sendResponse(writer, 200, "application/javascript", sw)
                return@withContext
            }
            if (method == "GET" && cleanPath == "/pair") {
                sendResponse(writer, 200, "text/html", getPairingHtml())
                return@withContext
            }

            val expectedPin = _sessionPinFlow.value
            val queryPin = WebAuthHelper.extractQueryParam(rawPath, "pin")
            val isQueryPinMatch = WebAuthHelper.constantTimeEquals(expectedPin, queryPin)
            val isAuthorized = WebAuthHelper.isAuthorized(expectedPin, cookieHeader, pinHeader, rawPath)

            // Dashboard landing page: authenticate via ?pin=... from QR scan or show PIN gate
            if (method == "GET" && (cleanPath == "/" || cleanPath == "/index.html")) {
                if (isQueryPinMatch && !expectedPin.isNullOrBlank()) {
                    val cookieHeaderVal = "${WebAuthHelper.COOKIE_NAME}=$expectedPin; Path=/; HttpOnly; SameSite=Strict"
                    sendResponse(
                        writer,
                        200,
                        "text/html",
                        getDashboardHtml(),
                        extraHeaders = listOf("Set-Cookie: $cookieHeaderVal")
                    )
                } else if (isAuthorized) {
                    sendResponse(writer, 200, "text/html", getDashboardHtml())
                } else {
                    sendResponse(writer, 200, "text/html", getPinLoginHtml())
                }
                return@withContext
            }

            // Explicit PIN login endpoint
            if (method == "POST" && cleanPath == "/api/auth") {
                val authBody = readBodyString(rawIn, contentLength)
                val submittedPin = runCatching { JSONObject(authBody).optString("pin", "") }.getOrDefault("")
                if (WebAuthHelper.constantTimeEquals(expectedPin, submittedPin) && !expectedPin.isNullOrBlank()) {
                    val cookieHeaderVal = "${WebAuthHelper.COOKIE_NAME}=$expectedPin; Path=/; HttpOnly; SameSite=Strict"
                    sendResponse(
                        writer,
                        200,
                        "application/json",
                        """{"status":"ok"}""",
                        extraHeaders = listOf("Set-Cookie: $cookieHeaderVal")
                    )
                } else {
                    delay(400)
                    sendResponse(writer, 401, "application/json", """{"status":"error","message":"PIN salah"}""")
                }
                return@withContext
            }

            // Enforce session PIN auth for every API, QR, media, and APK upload endpoint
            if (!isAuthorized) {
                sendResponse(
                    writer,
                    401,
                    "application/json",
                    """{"status":"error","message":"Unauthorized: PIN diperlukan"}"""
                )
                return@withContext
            }

            if (method == "GET" && cleanPath == "/api/wa/qr.png") {
                handleWaQrImage(socket.getOutputStream())
                return@withContext
            }

            if (method == "POST" && cleanPath == "/api/upload-apk") {
                handleBinaryApkUpload(rawIn, contentLength, writer)
                return@withContext
            }

            val body = readBodyString(rawIn, contentLength)
            routeRequest(method, cleanPath, body, writer)
        } catch (e: Exception) {
            Log.w(TAG, "Client handle error: ${e.message}")
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun readBodyString(rawIn: InputStream, contentLength: Int): String {
        if (contentLength <= 0) return ""
        val bodyBytes = ByteArray(contentLength)
        var totalRead = 0
        while (totalRead < contentLength) {
            val r = rawIn.read(bodyBytes, totalRead, contentLength - totalRead)
            if (r <= 0) break
            totalRead += r
        }
        return String(bodyBytes, 0, totalRead, Charsets.UTF_8)
    }

    private fun readLineFromStream(input: InputStream): String? {
        val sb = StringBuilder()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                if (sb.isEmpty()) return null
                break
            }
            if (prev == '\r'.code && b == '\n'.code) {
                sb.setLength(sb.length - 1)
                break
            }
            sb.append(b.toChar())
            prev = b
        }
        return sb.toString()
    }

    private fun handleBinaryApkUpload(input: InputStream, contentLength: Int, writer: PrintWriter) {
        try {
            if (contentLength <= 0) {
                sendResponse(writer, 400, "application/json", """{"status":"error","message":"Ukuran file kosong"}""")
                return
            }

            val apkFile = File(context.cacheDir, "update.apk")
            if (apkFile.exists()) apkFile.delete()

            FileOutputStream(apkFile).use { fos ->
                val buffer = ByteArray(65536)
                var remaining = contentLength
                while (remaining > 0) {
                    val toRead = minOf(buffer.size, remaining)
                    val read = input.read(buffer, 0, toRead)
                    if (read <= 0) break
                    fos.write(buffer, 0, read)
                    remaining -= read
                }
                fos.flush()
            }

            Log.i(TAG, "OTA APK received: ${apkFile.length()} bytes")

            val launchedSession = if (context.packageManager.canRequestPackageInstalls()) {
                OtaUpdateManager.installApkFile(context, apkFile)
            } else {
                false
            }

            if (!launchedSession) {
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apkFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(installIntent)
            }

            sendResponse(writer, 200, "application/json", """{"status":"ok","message":"APK diterima! Proses pemasangan dimulai di jam."}""")
        } catch (e: Exception) {
            Log.e(TAG, "APK upload failed: ${e.message}", e)
            sendResponse(writer, 500, "application/json", """{"status":"error","message":"${e.message}"}""")
        }
    }

    private fun handleAppleTouchIcon(os: java.io.OutputStream) {
        try {
            val bitmap = android.graphics.Bitmap.createBitmap(192, 192, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

            val gradient = android.graphics.LinearGradient(
                0f, 0f, 192f, 192f,
                0xFF2563EB.toInt(), 0xFF0F172A.toInt(),
                android.graphics.Shader.TileMode.CLAMP
            )
            paint.shader = gradient
            val rect = android.graphics.RectF(0f, 0f, 192f, 192f)
            canvas.drawRoundRect(rect, 40f, 40f, paint)

            paint.shader = null
            paint.color = android.graphics.Color.WHITE
            paint.textSize = 68f
            paint.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            paint.textAlign = android.graphics.Paint.Align.CENTER
            val yPos = (192f / 2f) - ((paint.descent() + paint.ascent()) / 2f)
            canvas.drawText("WN", 96f, yPos, paint)

            val baos = java.io.ByteArrayOutputStream()
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, baos)
            val bytes = baos.toByteArray()

            val header = "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
            os.write(header.toByteArray(Charsets.UTF_8))
            os.write(bytes)
            os.flush()
        } catch (_: Exception) {}
    }

    private fun handleWaQrImage(os: java.io.OutputStream) {
        try {
            val qrString = com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.qrString.value
            val bitmap = if (!qrString.isNullOrBlank()) {
                QrCodeHelper.generateQrBitmap(qrString, 320)
            } else {
                val bmp = android.graphics.Bitmap.createBitmap(320, 320, android.graphics.Bitmap.Config.RGB_565)
                bmp.eraseColor(android.graphics.Color.WHITE)
                bmp
            }
            val baos = java.io.ByteArrayOutputStream()
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, baos)
            val bytes = baos.toByteArray()

            val header = "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-cache, no-store, must-revalidate\r\nConnection: close\r\n\r\n"
            os.write(header.toByteArray(Charsets.UTF_8))
            os.write(bytes)
            os.flush()
        } catch (_: Exception) {}
    }

    private suspend fun routeRequest(method: String, path: String, body: String, writer: PrintWriter) {
        when {
            method == "GET" && path == "/api/status" -> {
                sendResponse(writer, 200, "application/json", getStatusJson().toString())
            }
            method == "POST" && path == "/api/power-settings" -> {
                handlePowerSettingsUpdate(body)
                sendResponse(writer, 200, "application/json", getStatusJson().toString())
            }
            method == "POST" && path.startsWith("/api/media/toggle") -> {
                AncsService.mediaTogglePlayPause()
                sendResponse(writer, 200, "application/json", """{"status":"ok"}""")
            }
            method == "POST" && path.startsWith("/api/media/next") -> {
                AncsService.mediaNext()
                sendResponse(writer, 200, "application/json", """{"status":"ok"}""")
            }
            method == "POST" && path.startsWith("/api/media/prev") -> {
                AncsService.mediaPrev()
                sendResponse(writer, 200, "application/json", """{"status":"ok"}""")
            }
            method == "POST" && path.startsWith("/api/media/vol-up") -> {
                AncsService.mediaVolumeUp()
                sendResponse(writer, 200, "application/json", """{"status":"ok"}""")
            }
            method == "POST" && path.startsWith("/api/media/vol-down") -> {
                AncsService.mediaVolumeDown()
                sendResponse(writer, 200, "application/json", """{"status":"ok"}""")
            }
            method == "POST" && path.startsWith("/api/measure-vitals") -> {
                AncsService.measureVitals(15)
                sendResponse(writer, 200, "application/json", """{"status":"measuring","duration":15}""")
            }
            method == "POST" && path.startsWith("/api/filter") -> {
                handleFilterUpdate(body)
                sendResponse(writer, 200, "application/json", """{"status":"ok"}""")
            }
            method == "POST" && path.startsWith("/api/ping") -> {
                val vibrator = context.getSystemService(Vibrator::class.java)
                vibrator?.vibrate(android.os.VibrationEffect.createOneShot(500, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
                sendResponse(writer, 200, "application/json", """{"status":"pinged"}""")
            }
            method == "POST" && path.startsWith("/api/test-notification") -> {
                sendTestNotification()
                sendResponse(writer, 200, "application/json", """{"status":"test_notif_sent"}""")
            }
            method == "GET" && path.startsWith("/api/notifications") -> {
                val list = database.notificationDao().getRecentNotifications(50)
                val array = JSONArray()
                for (item in list) {
                    array.put(JSONObject().apply {
                        put("id", item.id)
                        put("app", item.appDisplayName.ifBlank { item.appIdentifier.substringAfterLast(".") })
                        put("appId", item.appIdentifier)
                        put("title", item.title)
                        put("message", item.message)
                        put("time", item.timestamp)
                    })
                }
                sendResponse(writer, 200, "application/json", array.toString())
            }
            method == "POST" && path.startsWith("/api/clear") -> {
                database.notificationDao().clearAll()
                sendResponse(writer, 200, "application/json", """{"status":"cleared"}""")
            }
            method == "POST" && path.startsWith("/api/sync-icons") -> {
                val list = try {
                    val json = JSONObject(body)
                    val arr = json.optJSONArray("appIds")
                    if (arr != null && arr.length() > 0) {
                        (0 until arr.length()).map { arr.getString(it) }
                    } else {
                        appFilterManager.getKnownAppsList().map { it.id }
                    }
                } catch (_: Exception) {
                    appFilterManager.getKnownAppsList().map { it.id }
                }
                val synced = com.wearos.ancsbridge.ancs.AppIconManager.batchSyncIcons(context, list)
                sendResponse(writer, 200, "application/json", """{"status":"ok","synced":$synced,"total":${list.size}}""")
            }
            method == "GET" && path.startsWith("/api/app-icons") -> {
                val list = com.wearos.ancsbridge.ancs.AppIconManager.listCachedIcons(context)
                val arr = JSONArray()
                for (id in list) arr.put(id)
                sendResponse(writer, 200, "application/json", arr.toString())
            }
            method == "GET" && path.startsWith("/api/avatars") -> {
                val list = AvatarManager.listSavedAvatars(context)
                val arr = JSONArray()
                for (a in list) arr.put(a)
                sendResponse(writer, 200, "application/json", arr.toString())
            }
            method == "POST" && path.startsWith("/api/upload-avatar") -> {
                handleAvatarUpload(body)
                sendResponse(writer, 200, "application/json", """{"status":"ok"}""")
            }
            method == "POST" && path.startsWith("/api/bulk-upload-avatars") -> {
                val count = handleBulkAvatarUpload(body)
                sendResponse(writer, 200, "application/json", """{"status":"ok","count":$count}""")
            }
            method == "POST" && path.startsWith("/api/delete-avatar") -> {
                try {
                    val json = JSONObject(body)
                    val key = json.optString("name", "")
                    val ok = AvatarManager.deleteAvatar(context, key)
                    sendResponse(writer, 200, "application/json", """{"status":"${if (ok) "deleted" else "not_found"}"}""")
                } catch (e: Exception) {
                    sendResponse(writer, 400, "application/json", """{"status":"error"}""")
                }
            }
            method == "POST" && path.startsWith("/api/push-media") -> {
                handlePushMedia(body)
                sendResponse(writer, 200, "application/json", """{"status":"pushed"}""")
            }
            method == "GET" && path.startsWith("/api/wa/status") -> {
                val json = JSONObject().apply {
                    put("connected", com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.isConnected.value)
                    put("paired", com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.isPaired.value)
                    put("status", com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.statusText.value)
                    put("hasQr", !com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.qrString.value.isNullOrBlank())
                    put("accountJid", com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.accountJid.value ?: "")
                }
                sendResponse(writer, 200, "application/json", json.toString())
            }
            method == "POST" && path.startsWith("/api/wa/connect") -> {
                com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.ensureInitialized(context)
                com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.connect(context)
                sendResponse(writer, 200, "application/json", """{"status":"connecting"}""")
            }
            method == "POST" && path.startsWith("/api/wa/disconnect") -> {
                com.wearos.ancsbridge.whatsapp.WhatsAppCompanionManager.logout()
                sendResponse(writer, 200, "application/json", """{"status":"logged_out"}""")
            }
            method == "GET" && path.startsWith("/api/ota/status") -> {
                sendResponse(writer, 200, "application/json", getOtaStatusJson().toString())
            }
            method == "POST" && path.startsWith("/api/ota/config") -> {
                handleOtaConfigUpdate(body)
                sendResponse(writer, 200, "application/json", getOtaStatusJson().toString())
            }
            method == "POST" && path.startsWith("/api/ota/check") -> {
                scope.launch {
                    OtaUpdateManager.checkForUpdate(context, autoDownloadAndInstall = false)
                }
                sendResponse(writer, 200, "application/json", """{"status":"checking"}""")
            }
            method == "POST" && path.startsWith("/api/ota/install") -> {
                scope.launch {
                    val release = (OtaUpdateManager.state.value as? OtaUpdateState.UpdateAvailable)?.release
                        ?: OtaUpdateManager.getLatestKnownRelease()
                    if (release != null) {
                        OtaUpdateManager.downloadAndInstall(context, release)
                    } else {
                        OtaUpdateManager.checkForUpdate(context, autoDownloadAndInstall = true)
                    }
                }
                sendResponse(writer, 200, "application/json", """{"status":"installing"}""")
            }
            else -> {
                sendResponse(writer, 404, "text/plain", "Not Found")
            }
        }
    }

    private fun handleFilterUpdate(body: String) {
        try {
            val json = JSONObject(body)
            if (json.has("enabled")) {
                appFilterManager.isFilterEnabled = json.getBoolean("enabled")
            }
            if (json.has("appId") && json.has("allowed")) {
                appFilterManager.setAppAllowed(json.getString("appId"), json.getBoolean("allowed"))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Filter update error: ${e.message}")
        }
    }

    private fun handleAvatarUpload(body: String) {
        try {
            val json = JSONObject(body)
            val name = json.getString("name").trim()
            val base64 = json.getString("imageBase64").substringAfter("base64,")
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bitmap != null) {
                val key = name.lowercase().replace(Regex("[^a-z0-9]"), "_")
                AvatarManager.saveAvatarToDisk(context, key, bitmap)
                Log.i(TAG, "Uploaded custom avatar for: $name ($key)")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Avatar upload error: ${e.message}")
        }
    }

    private fun handleBulkAvatarUpload(body: String): Int {
        var count = 0
        try {
            val contactsArray: JSONArray = if (body.trim().startsWith("[")) {
                JSONArray(body)
            } else {
                val obj = JSONObject(body)
                obj.optJSONArray("contacts") ?: JSONArray()
            }

            for (i in 0 until contactsArray.length()) {
                val contactObj = contactsArray.getJSONObject(i)
                val name = contactObj.optString("name", "").trim()
                val phone = contactObj.optString("phone", "").trim()
                val base64Raw = contactObj.optString("imageBase64", "")
                if (name.isBlank() && phone.isBlank()) continue
                if (base64Raw.isBlank()) continue

                val base64 = base64Raw.substringAfter("base64,")
                val bytes = Base64.decode(base64, Base64.DEFAULT)
                val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bitmap != null) {
                    if (name.isNotBlank()) {
                        val key = name.lowercase().replace(Regex("[^a-z0-9]"), "_")
                        AvatarManager.saveAvatarToDisk(context, key, bitmap)
                    }
                    if (phone.isNotBlank()) {
                        val phoneKey = phone.replace(Regex("[^0-9]"), "")
                        if (phoneKey.length >= 6) {
                            AvatarManager.saveAvatarToDisk(context, phoneKey, bitmap)
                        }
                    }
                    count++
                }
            }
            Log.i(TAG, "Bulk uploaded $count contact avatars to WearNow cache")
        } catch (e: Exception) {
            Log.w(TAG, "Bulk avatar upload error: ${e.message}")
        }
        return count
    }

    private fun handlePushMedia(body: String) {
        try {
            val json = JSONObject(body)
            val title = json.optString("title", "WhatsApp Media")
            val message = json.optString("message", "📷 Photo")
            val appId = json.optString("appId", "net.whatsapp.WhatsApp")
            val base64 = json.optString("imageBase64", "").substringAfter("base64,")

            if (base64.isNotBlank()) {
                val bytes = Base64.decode(base64, Base64.DEFAULT)
                val imageBitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (imageBitmap != null) {
                    val uid = 800_000L + (System.currentTimeMillis() % 90_000L)
                    kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch {
                        AncsService.instance?.deliverAppleWatchNotification(
                            uid = uid,
                            appIdentifier = appId,
                            appName = "WhatsApp",
                            displayTitle = title,
                            senderInGroup = null,
                            messageBody = "📷 $message",
                            notifTime = System.currentTimeMillis(),
                            categoryId = com.wearos.ancsbridge.ble.AncsConstants.CATEGORY_SOCIAL,
                            isImportant = true,
                            mediaBitmap = imageBitmap
                        )
                    }
                    Log.i(TAG, "Pushed Apple Watch media notification for: $title")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Push media error: ${e.message}")
        }
    }

    private fun sendTestNotification() {
        try {
            val intent = Intent(context, AncsService::class.java).apply {
                action = AncsService.ACTION_TEST_NOTIFICATION
            }
            context.startForegroundService(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Error sending test notif: $e")
        }
    }

    private fun handleOtaConfigUpdate(body: String) {
        try {
            val json = JSONObject(body)
            val owner = json.optString("owner", OtaUpdateManager.getGithubOwner(context))
            val repo = json.optString("repo", OtaUpdateManager.getGithubRepo(context))
            OtaUpdateManager.setGithubRepo(context, owner, repo)
            if (json.has("autoCheck")) {
                OtaUpdateManager.setAutoCheckEnabled(context, json.getBoolean("autoCheck"))
            }
            if (json.has("autoInstallOnCharge")) {
                OtaUpdateManager.setAutoInstallOnChargeEnabled(context, json.getBoolean("autoInstallOnCharge"))
            }
        } catch (e: Exception) {
            Log.w(TAG, "OTA config update error: ${e.message}")
        }
    }

    private data class OtaStatusSummary(
        val state: String,
        val message: String,
        val progress: Int,
        val availableVersion: String,
        val changelog: String
    )

    private fun getOtaStatusJson(): JSONObject {
        val state = OtaUpdateManager.state.value
        val summary = when (state) {
            is OtaUpdateState.Idle -> OtaStatusSummary("idle", "Siap memeriksa GitHub Releases", 0, "", "")
            is OtaUpdateState.Checking -> OtaStatusSummary("checking", "Memeriksa rilis terbaru di GitHub...", 0, "", "")
            is OtaUpdateState.UpToDate -> OtaStatusSummary("up_to_date", "Sudah versi terbaru (v${state.currentVersionName})", 100, "", "")
            is OtaUpdateState.UpdateAvailable -> OtaStatusSummary(
                "update_available",
                "Update v${state.release.versionName} tersedia!",
                0,
                state.release.versionName,
                state.release.changelog
            )
            is OtaUpdateState.Downloading -> OtaStatusSummary(
                "downloading",
                "Mengunduh update: ${state.progress}%",
                state.progress,
                "",
                ""
            )
            is OtaUpdateState.Verifying -> OtaStatusSummary("verifying", "Memverifikasi SHA-256 APK...", 100, "", "")
            is OtaUpdateState.Installing -> OtaStatusSummary("installing", "Memasang APK di jam...", 100, "", "")
            is OtaUpdateState.PermissionRequired -> OtaStatusSummary(
                "permission_required",
                "Izin Install Unknown Apps perlu diaktifkan di jam.",
                0,
                state.release?.versionName ?: "",
                state.release?.changelog ?: ""
            )
            is OtaUpdateState.Installed -> OtaStatusSummary("installed", "Berhasil memasang v${state.versionName}!", 100, state.versionName, "")
            is OtaUpdateState.Error -> OtaStatusSummary("error", state.message, 0, "", "")
        }

        return JSONObject().apply {
            put("currentVersionName", BuildConfig.VERSION_NAME)
            put("currentVersionCode", BuildConfig.VERSION_CODE)
            put("owner", OtaUpdateManager.getGithubOwner(context))
            put("repo", OtaUpdateManager.getGithubRepo(context))
            put("autoCheck", OtaUpdateManager.isAutoCheckEnabled(context))
            put("autoInstallOnCharge", OtaUpdateManager.isAutoInstallOnChargeEnabled(context))
            put("canInstallPackages", context.packageManager.canRequestPackageInstalls())
            put("state", summary.state)
            put("message", summary.message)
            put("progress", summary.progress)
            put("availableVersion", summary.availableVersion)
            put("changelog", summary.changelog)
        }
    }

    private fun handlePowerSettingsUpdate(body: String) {
        try {
            val json = JSONObject(body)
            if (json.has("batterySaverEnabled")) {
                appFilterManager.isBatterySaverEnabled = json.getBoolean("batterySaverEnabled")
            }
            if (json.has("wakeScreenEnabled")) {
                appFilterManager.isWakeScreenEnabled = json.getBoolean("wakeScreenEnabled")
            }
            if (json.has("autoBatterySaverEnabled")) {
                appFilterManager.isAutoBatterySaverEnabled = json.getBoolean("autoBatterySaverEnabled")
            }
            if (json.has("autoBatterySaverThreshold")) {
                appFilterManager.autoBatterySaverThreshold = json.getInt("autoBatterySaverThreshold")
            }
            if (json.has("offBodyPauseEnabled")) {
                val enabled = json.getBoolean("offBodyPauseEnabled")
                appFilterManager.isOffBodyPauseEnabled = enabled
                AncsService.setOffBodyPauseEnabled(enabled)
            }
            if (json.has("quietHoursEnabled")) {
                appFilterManager.isQuietHoursEnabled = json.getBoolean("quietHoursEnabled")
            }
            if (json.has("quietHoursStart")) {
                AppFilterManager.parseHhMmToMinutes(json.getString("quietHoursStart"))?.let {
                    appFilterManager.quietHoursStartMinutes = it
                }
            }
            if (json.has("quietHoursEnd")) {
                AppFilterManager.parseHhMmToMinutes(json.getString("quietHoursEnd"))?.let {
                    appFilterManager.quietHoursEndMinutes = it
                }
            }
            if (json.has("amsEnabled")) {
                val enabled = json.getBoolean("amsEnabled")
                appFilterManager.isAmsEnabled = enabled
                AncsService.setAmsEnabled(enabled)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Power settings update error: ${e.message}")
        }
    }

    private fun getStatusJson(): JSONObject {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val watchBattery = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val iphoneBattery = AncsService.sharedBatteryLevel.value
        val health = AncsService.sharedHealthRecord.value
        val state = AncsService.sharedConnectionState.value
        val isMeasuring = AncsService.isMeasuringVitals.value
        val countdown = AncsService.vitalsCountdown.value

        val remainingTimeoutSec = ((lastActivityTime + INACTIVITY_TIMEOUT_MS - System.currentTimeMillis()) / 1000).coerceAtLeast(0)

        return JSONObject().apply {
            put("connected", state is ConnectionState.Connected)
            put("watchBattery", watchBattery)
            put("iphoneBattery", iphoneBattery ?: -1)
            put("heartRate", health.heartRateBpm)
            put("heartRateZone", health.heartRateZone)
            put("ecgStatus", health.ecgStatus)
            put("isMeasuring", isMeasuring)
            put("countdown", countdown)
            put("healthTimestamp", health.timestamp)
            put("filterEnabled", appFilterManager.isFilterEnabled)
            put("timeoutRemainingSeconds", remainingTimeoutSec)

            put("batterySaverEnabled", appFilterManager.isBatterySaverEnabled)
            put("wakeScreenEnabled", appFilterManager.isWakeScreenEnabled)
            put("effectiveBatterySaver", AncsService.isEffectiveBatterySaverNow())
            put("autoBatterySaverEnabled", appFilterManager.isAutoBatterySaverEnabled)
            put("autoBatterySaverThreshold", appFilterManager.autoBatterySaverThreshold)
            put("offBodyPauseEnabled", appFilterManager.isOffBodyPauseEnabled)
            put("isOnBody", AncsService.isWatchOnBody.value)
            put("quietHoursEnabled", appFilterManager.isQuietHoursEnabled)
            put("quietHoursStart", AppFilterManager.formatMinutesAsHhMm(appFilterManager.quietHoursStartMinutes))
            put("quietHoursEnd", AppFilterManager.formatMinutesAsHhMm(appFilterManager.quietHoursEndMinutes))
            put("quietHoursActiveNow", appFilterManager.isQuietHoursActiveNow())
            put("amsEnabled", appFilterManager.isAmsEnabled)

            val media = AncsService.sharedMediaState.value
            put("media", JSONObject().apply {
                put("title", media.title)
                put("artist", media.artist)
                put("album", media.album)
                put("isPlaying", media.isPlaying)
                put("appName", media.appName)
                put("hasActiveMedia", media.hasActiveMedia)
            })

            val allowedArray = JSONArray()
            appFilterManager.getAllowedApps().forEach { allowedArray.put(it) }
            put("allowedApps", allowedArray)

            val appsArray = JSONArray()
            for (app in appFilterManager.getKnownAppsList()) {
                appsArray.put(JSONObject().apply {
                    put("id", app.id)
                    put("name", app.name)
                    put("allowed", app.allowed)
                })
            }
            put("knownApps", appsArray)
        }
    }

    private fun sendResponse(
        writer: PrintWriter,
        code: Int,
        contentType: String,
        content: String,
        extraHeaders: List<String> = emptyList()
    ) {
        val statusText = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            413 -> "Payload Too Large"
            else -> "Internal Server Error"
        }
        writer.print("HTTP/1.1 $code $statusText\r\n")
        writer.print("Content-Type: $contentType; charset=UTF-8\r\n")
        writer.print("Content-Length: ${content.toByteArray(Charsets.UTF_8).size}\r\n")
        writer.print("Cache-Control: no-store\r\n")
        extraHeaders.forEach { header ->
            writer.print("$header\r\n")
        }
        writer.print("Connection: close\r\n\r\n")
        writer.print(content)
        writer.flush()
    }

    private fun getPinLoginHtml(): String {
        return """
<!DOCTYPE html>
<html lang="id">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no">
<title>WearNow • Masuk dengan PIN</title>
<style>
  body {
    margin: 0; padding: 24px; min-height: 100vh; box-sizing: border-box;
    display: flex; align-items: center; justify-content: center;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
    background: #0B0F19; color: #F8FAFC;
  }
  .card {
    width: 100%; max-width: 360px; background: #161F30;
    border: 1px solid rgba(255,255,255,0.1); border-radius: 20px; padding: 24px;
    text-align: center; box-shadow: 0 12px 32px rgba(0,0,0,0.45);
  }
  .lock { font-size: 36px; margin-bottom: 8px; }
  h1 { margin: 0 0 6px; font-size: 19px; }
  p { margin: 0 0 18px; font-size: 13px; color: #94A3B8; line-height: 1.4; }
  input {
    width: 100%; box-sizing: border-box; padding: 14px; border-radius: 12px;
    border: 1px solid rgba(255,255,255,0.15); background: #0F172A; color: #F8FAFC;
    font-size: 22px; font-weight: 700; letter-spacing: 6px; text-align: center; outline: none;
  }
  input:focus { border-color: #3B82F6; }
  button {
    width: 100%; margin-top: 12px; padding: 13px; border: none; border-radius: 12px;
    background: #3B82F6; color: #FFF; font-size: 14px; font-weight: 700; cursor: pointer;
  }
  .err { margin-top: 10px; font-size: 12px; color: #F87171; min-height: 18px; }
</style>
</head>
<body>
  <div class="card">
    <div class="lock">🔐</div>
    <h1>WearNow Controller</h1>
    <p>Masukkan 6-digit PIN yang tampil di layar smartwatch Anda (atau pindai ulang QR Code di jam).</p>
    <input id="pinInput" type="tel" inputmode="numeric" maxlength="6" placeholder="000000" autofocus>
    <button id="loginBtn" onclick="submitPin()">Buka Dashboard</button>
    <div id="errText" class="err"></div>
  </div>
<script>
  document.getElementById('pinInput').addEventListener('keydown', function(e) {
    if (e.key === 'Enter') submitPin();
  });
  async function submitPin() {
    const pin = document.getElementById('pinInput').value.trim();
    const err = document.getElementById('errText');
    const btn = document.getElementById('loginBtn');
    if (pin.length < 4) { err.innerText = 'Masukkan 6 digit PIN.'; return; }
    btn.disabled = true;
    err.innerText = '';
    try {
      const res = await fetch('/api/auth', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ pin: pin })
      });
      if (res.ok) {
        window.location.href = '/';
      } else {
        err.innerText = 'PIN salah. Cek PIN di layar jam.';
        btn.disabled = false;
      }
    } catch (e) {
      err.innerText = 'Gagal menghubungi smartwatch.';
      btn.disabled = false;
    }
  }
</script>
</body>
</html>
        """.trimIndent()
    }

    private fun getPairingHtml(): String {
        return """
<!DOCTYPE html>
<html lang="id">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no">
<title>Pairing Galaxy Watch 6 Classic</title>
<style>
  body {
    margin: 0; padding: 24px; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
    background: #0B0F19; color: #F8FAFC; text-align: center;
  }
  .card {
    background: rgba(22, 31, 48, 0.85); border: 1px solid rgba(255, 255, 255, 0.1);
    border-radius: 20px; padding: 24px 20px; max-width: 420px; margin: 0 auto;
    box-shadow: 0 10px 30px rgba(0,0,0,0.5); backdrop-filter: blur(16px);
  }
  .watch-icon { font-size: 54px; margin-bottom: 8px; }
  h1 { font-size: 20px; font-weight: 700; margin: 8px 0; color: #FFFFFF; }
  .badge {
    display: inline-flex; align-items: center; gap: 6px;
    background: rgba(16, 185, 129, 0.15); color: #10B981;
    border: 1px solid rgba(16, 185, 129, 0.3); border-radius: 20px;
    padding: 6px 14px; font-size: 13px; font-weight: 600; margin-bottom: 18px;
  }
  .dot { width: 8px; height: 8px; background: #10B981; border-radius: 50%; animation: pulse 1.5s infinite; }
  @keyframes pulse { 0% { opacity: 0.4; } 50% { opacity: 1; } 100% { opacity: 0.4; } }
  .steps { text-align: left; background: #0F172A; border-radius: 14px; padding: 16px; margin-bottom: 20px; border: 1px solid rgba(255,255,255,0.06); }
  .step-item { display: flex; gap: 12px; margin-bottom: 14px; }
  .step-item:last-child { margin-bottom: 0; }
  .step-num {
    background: #2563EB; color: white; width: 24px; height: 24px;
    border-radius: 50%; display: flex; align-items: center; justify-content: center;
    font-size: 12px; font-weight: bold; flex-shrink: 0; margin-top: 2px;
  }
  .step-text { font-size: 13px; line-height: 1.4; color: #CBD5E1; }
  .step-text strong { color: #FFFFFF; }
  .btn {
    display: block; width: 100%; padding: 14px; box-sizing: border-box;
    background: #2563EB; color: white; text-decoration: none;
    font-size: 15px; font-weight: 600; border-radius: 12px; margin-bottom: 12px;
    box-shadow: 0 4px 14px rgba(37, 99, 235, 0.4);
  }
  .connected-box { display: none; background: rgba(16, 185, 129, 0.15); border: 1px solid #10B981; border-radius: 14px; padding: 20px; }
</style>
</head>
<body>
<div class="card">
  <div class="watch-icon">⌚</div>
  <h1>Galaxy Watch 6 Classic</h1>
  <div class="badge"><span class="dot"></span> Siap Dihubungkan (Smartwatch)</div>

  <div id="pairing-flow">
    <div class="steps">
      <div class="step-item">
        <div class="step-num">1</div>
        <div class="step-text">Buka menu <strong>Pengaturan (Settings)</strong> di iPhone Anda.</div>
      </div>
      <div class="step-item">
        <div class="step-num">2</div>
        <div class="step-text">Pilih <strong>Bluetooth</strong> dan lihat bagian <em>PERANGKAT LAIN</em>.</div>
      </div>
      <div class="step-item">
        <div class="step-num">3</div>
        <div class="step-text">Ketuk <strong>Galaxy Watch 6 Classic</strong> (terdeteksi dengan ikon jam tangan ⌚).</div>
      </div>
      <div class="step-item">
        <div class="step-num">4</div>
        <div class="step-text">Saat muncul pop-up, pilih <strong>Pasangkan (Pair)</strong> dan aktifkan <strong>Bagikan Pemberitahuan Sistem</strong>.</div>
      </div>
    </div>

    <a href="App-Prefs:root=Bluetooth" class="btn">Buka Pengaturan Bluetooth</a>
    <div style="font-size: 12px; color: #64748B;">Menunggu koneksi dari iPhone...</div>
  </div>

  <div id="connected-box" class="connected-box">
    <div style="font-size: 38px; margin-bottom: 8px;">🎉</div>
    <div style="font-size: 17px; font-weight: 700; color: #10B981; margin-bottom: 6px;">Berhasil Terhubung!</div>
    <div style="font-size: 13px; color: #CBD5E1; margin-bottom: 16px;">Galaxy Watch 6 Classic kini menerima notifikasi iOS dan panggilan telepon secara real-time.</div>
    <a href="/" class="btn" style="background: #10B981;">Buka Web Controller</a>
  </div>
</div>

<script>
  setInterval(async () => {
    try {
      const res = await fetch('/api/status');
      const data = await res.json();
      if (data.connected) {
        document.getElementById('pairing-flow').style.display = 'none';
        document.getElementById('connected-box').style.display = 'block';
      }
    } catch (_) {}
  }, 1500);
</script>
</body>
</html>
        """.trimIndent()
    }

    private fun getDashboardHtml(): String {
        return """
<!DOCTYPE html>
<html lang="id">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no">
<meta name="apple-mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-status-bar-style" content="black-translucent">
<meta name="apple-mobile-web-app-title" content="WearNow">
<meta name="theme-color" content="#1e293b">
<link rel="manifest" href="/manifest.json">
<link rel="apple-touch-icon" href="/apple-touch-icon.png">
<title>WearNow • SyncWear Controller</title>
<script>
  if ('serviceWorker' in navigator) {
    navigator.serviceWorker.register('/sw.js').catch(()=>{});
  }
</script>
<style>
  :root {
    --bg: #0B0F19;
    --card: rgba(22, 31, 48, 0.75);
    --card-inner: #0F172A;
    --border: rgba(255, 255, 255, 0.08);
    --text: #F8FAFC;
    --muted: #94A3B8;
    --accent: #3B82F6;
    --accent-glow: rgba(59, 130, 246, 0.25);
    --green: #10B981;
    --green-glow: rgba(16, 185, 129, 0.2);
    --red: #EF4444;
    --card-shadow: 0 8px 32px 0 rgba(0, 0, 0, 0.37);
  }

  [data-theme="light"] {
    --bg: #F8FAFC;
    --card: rgba(255, 255, 255, 0.85);
    --card-inner: #F1F5F9;
    --border: rgba(0, 0, 0, 0.08);
    --text: #0F172A;
    --muted: #64748B;
    --accent: #2563EB;
    --accent-glow: rgba(37, 99, 235, 0.15);
    --green: #059669;
    --green-glow: rgba(5, 150, 105, 0.15);
    --red: #DC2626;
    --card-shadow: 0 8px 30px rgba(0, 0, 0, 0.06);
  }

  * { box-sizing: border-box; margin: 0; padding: 0; font-family: -apple-system, BlinkMacSystemFont, "SF Pro Text", "Segoe UI", Roboto, sans-serif; transition: background-color 0.25s ease, color 0.25s ease, border-color 0.25s ease; }
  body { background: var(--bg); color: var(--text); padding: 16px; padding-bottom: 60px; min-height: 100vh; }
  
  .navbar { display: flex; justify-content: space-between; align-items: center; margin-bottom: 20px; padding: 6px 0; }
  .brand { display: flex; align-items: center; gap: 8px; font-size: 20px; font-weight: 800; background: linear-gradient(135deg, #60A5FA, #A78BFA); -webkit-background-clip: text; -webkit-text-fill-color: transparent; }
  .nav-actions { display: flex; align-items: center; gap: 8px; }
  
  .theme-btn, .sync-btn { background: var(--card-inner); border: 1px solid var(--border); border-radius: 20px; padding: 6px 12px; font-size: 12px; font-weight: 600; color: var(--text); cursor: pointer; display: flex; align-items: center; gap: 6px; }
  .theme-btn:active, .sync-btn:active { transform: scale(0.96); }

  .badge { display: inline-flex; align-items: center; gap: 6px; padding: 4px 10px; border-radius: 20px; font-size: 11px; font-weight: 600; }
  .badge-connected { background: var(--green-glow); color: var(--green); }
  .badge-disconnected { background: rgba(239, 68, 68, 0.15); color: var(--red); }
  .badge-pulse { width: 6px; height: 6px; border-radius: 50%; background: currentColor; animation: pulse 1.8s infinite; }
  @keyframes pulse { 0%, 100% { opacity: 1; transform: scale(1); } 50% { opacity: 0.4; transform: scale(0.8); } }

  .card { background: var(--card); backdrop-filter: blur(16px); -webkit-backdrop-filter: blur(16px); border-radius: 20px; padding: 18px; margin-bottom: 16px; border: 1px solid var(--border); box-shadow: var(--card-shadow); }
  .card-title { font-size: 13px; font-weight: 700; color: var(--muted); margin-bottom: 14px; display: flex; justify-content: space-between; align-items: center; letter-spacing: 0.6px; text-transform: uppercase; }

  .grid-2 { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; }
  .stat-box { background: var(--card-inner); padding: 14px; border-radius: 14px; text-align: center; border: 1px solid var(--border); position: relative; overflow: hidden; }
  .stat-val { font-size: 24px; font-weight: 800; margin-top: 4px; }
  .stat-lbl { font-size: 11px; color: var(--muted); font-weight: 600; letter-spacing: 0.4px; }

  .pulse-heart { display: inline-block; animation: heartBeat 1.2s infinite; }
  @keyframes heartBeat { 0% { transform: scale(1); } 14% { transform: scale(1.2); } 28% { transform: scale(1); } 42% { transform: scale(1.15); } 70% { transform: scale(1); } }

  .btn { display: flex; justify-content: center; align-items: center; gap: 6px; width: 100%; padding: 12px; border-radius: 14px; border: none; font-size: 14px; font-weight: 600; cursor: pointer; text-align: center; margin-top: 8px; transition: 0.2s; }
  .btn-primary { background: var(--accent); color: white; box-shadow: 0 4px 14px var(--accent-glow); }
  .btn-primary:active { transform: scale(0.98); }
  .btn-outline { background: transparent; border: 1px solid var(--accent); color: var(--accent); }
  .btn-danger { background: rgba(239, 68, 68, 0.15); color: var(--red); border: 1px solid var(--red); }

  .switch { position: relative; display: inline-block; width: 44px; height: 24px; }
  .switch input { opacity: 0; width: 0; height: 0; }
  .slider { position: absolute; cursor: pointer; top: 0; left: 0; right: 0; bottom: 0; background-color: #334155; transition: .3s; border-radius: 24px; }
  .slider:before { position: absolute; content: ""; height: 18px; width: 18px; left: 3px; bottom: 3px; background-color: white; transition: .3s; border-radius: 50%; }
  input:checked + .slider { background-color: var(--green); }
  input:checked + .slider:before { transform: translateX(20px); }

  .input-text { width: 100%; padding: 12px 14px; background: var(--card-inner); border: 1px solid var(--border); border-radius: 12px; color: var(--text); font-size: 14px; margin-bottom: 8px; outline: none; }
  .input-text:focus { border-color: var(--accent); }
  
  .filter-pills { display: flex; gap: 6px; overflow-x: auto; padding-bottom: 6px; margin-bottom: 10px; }
  .pill-tab { padding: 5px 12px; border-radius: 16px; font-size: 12px; background: var(--card-inner); border: 1px solid var(--border); color: var(--muted); cursor: pointer; white-space: nowrap; font-weight: 500; }
  .pill-tab.active { background: var(--accent); color: white; border-color: var(--accent); }

  .app-item { display: flex; justify-content: space-between; align-items: center; padding: 10px 0; border-bottom: 1px solid var(--border); }
  .app-info { display: flex; align-items: center; gap: 10px; }
  .app-dot { width: 8px; height: 8px; border-radius: 50%; background: var(--accent); }
  .app-name { font-size: 14px; font-weight: 600; }
  .app-id { font-size: 11px; color: var(--muted); }

  .avatar-grid { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 10px; }
  .avatar-card { display: flex; align-items: center; gap: 8px; background: var(--card-inner); padding: 6px 10px; border-radius: 20px; border: 1px solid var(--border); font-size: 12px; font-weight: 600; }
  .avatar-del { background: none; border: none; color: var(--red); font-size: 15px; cursor: pointer; font-weight: bold; margin-left: 4px; }

  .progress-bg { width: 100%; height: 8px; background: var(--card-inner); border-radius: 4px; overflow: hidden; margin-top: 10px; display: none; }
  .progress-bar { height: 100%; width: 0%; background: linear-gradient(90deg, #10B981, #3B82F6); transition: width 0.3s; }

  .notif-card { padding: 12px; background: var(--card-inner); border-radius: 12px; border: 1px solid var(--border); margin-bottom: 8px; }
  .notif-top { display: flex; justify-content: space-between; font-size: 11px; color: var(--muted); margin-bottom: 4px; }
  .notif-title { font-size: 13px; font-weight: 700; margin-bottom: 2px; }
  .notif-body { font-size: 12px; color: var(--muted); line-height: 1.4; }
</style>
</head>
<body>

  <!-- NAVBAR -->
  <div class="navbar">
    <div class="brand">
      <span>⚡ WearNow</span>
    </div>
    <div class="nav-actions">
      <button id="syncToggleBtn" class="sync-btn" onclick="toggleLiveSync()">
        <span class="badge-pulse" style="background: var(--green);"></span>
        <span id="syncText">Sync: ON</span>
      </button>
      <button class="theme-btn" onclick="toggleTheme()">
        <span id="themeIcon">☀️</span>
      </button>
    </div>
  </div>

  <!-- DEVICE STATUS & BATTERY -->
  <div class="card">
    <div class="card-title">
      <span>PERANGKAT & STATUS KONEKSI</span>
      <div id="statusBadge" class="badge badge-connected"><span class="badge-pulse"></span> BLE Connected</div>
    </div>
    <div style="font-size: 13px; font-weight: 700; margin-bottom: 4px;">Samsung Galaxy Watch 6 Classic</div>
    <div style="font-size: 11px; color: var(--muted); margin-bottom: 14px;">Mode Normal (Hemat Daya) • Wi-Fi Server Aktif On-Demand</div>
    
    <div class="grid-2">
      <div class="stat-box">
        <div class="stat-lbl">WATCH BATTERY</div>
        <div id="watchBat" class="stat-val">--%</div>
        <div style="font-size: 10px; color: var(--muted); margin-top: 2px;">Galaxy Watch 6</div>
      </div>
      <div class="stat-box">
        <div class="stat-lbl">IPHONE BATTERY</div>
        <div id="iphoneBat" class="stat-val" style="color: var(--green);">--%</div>
        <div style="font-size: 10px; color: var(--muted); margin-top: 2px;">via BLE ANCS</div>
      </div>
    </div>
    
    <div style="font-size: 11px; color: var(--muted); margin-top: 12px; text-align: center;">
      ⏱️ Auto-sleep server: <span id="timeoutRemaining" style="font-weight: 600; color: var(--text);">10 menit</span>
    </div>
  </div>

  <!-- ON-DEMAND VITALS (ECG & BPM) -->
  <div class="card">
    <div class="card-title">
      <span>DETAK JANTUNG & RITME ECG (ON-DEMAND)</span>
      <span style="font-size: 10px; color: var(--muted); font-weight: normal;">0% DRAIN SAAT IDLE</span>
    </div>
    
    <div class="grid-2" style="margin-bottom: 12px;">
      <div class="stat-box">
        <div class="stat-lbl">HEART RATE</div>
        <div id="hrVal" class="stat-val" style="color: var(--red);"><span class="pulse-heart">❤️</span> <span id="bpmNum">--</span> BPM</div>
        <div id="hrZone" style="font-size: 10px; color: var(--muted); margin-top: 2px;">Resting</div>
      </div>
      <div class="stat-box">
        <div class="stat-lbl">ECG RHYTHM</div>
        <div id="ecgVal" class="stat-val" style="font-size: 13px; margin-top: 8px; color: #60A5FA;">Normal Sinus</div>
        <div id="vitalsTime" style="font-size: 10px; color: var(--muted); margin-top: 4px;">Tersimpan</div>
      </div>
    </div>

    <div class="progress-bg" id="measureProgressBg">
      <div class="progress-bar" id="measureProgressBar"></div>
    </div>
    <div id="measureStatusText" style="display: none; font-size: 12px; color: var(--accent); text-align: center; margin-top: 6px; font-weight: 600;">Mengukur detak jantung... (15 detik)</div>

    <button id="measureBtn" class="btn btn-primary" onclick="requestVitalsMeasurement()">
      💓 Ukur Detak Jantung Sekarang (15 Detik)
    </button>
  </div>

  <!-- SMART BATTERY & QUIET HOURS -->
  <div class="card">
    <div class="card-title">
      <span>HEMAT BATERAI &amp; JAM TIDUR</span>
      <span id="onBodyBadge" class="badge" style="background: rgba(16,185,129,0.15); color: var(--green);">Di Pergelangan</span>
    </div>

    <div class="app-item">
      <div>
        <div class="app-name">Mode Hemat Baterai</div>
        <div class="app-id">Matikan overlay animasi penuh &amp; jaga getaran ringan</div>
      </div>
      <label class="switch">
        <input type="checkbox" id="powerSaverToggle" onchange="updatePowerSetting({ batterySaverEnabled: this.checked })">
        <span class="slider"></span>
      </label>
    </div>

    <div class="app-item">
      <div>
        <div class="app-name">Auto-Hemat (&lt; 20% Baterai)</div>
        <div class="app-id">Aktif otomatis saat baterai jam menipis &amp; tidak di-charge</div>
      </div>
      <label class="switch">
        <input type="checkbox" id="autoBatterySaverToggle" onchange="updatePowerSetting({ autoBatterySaverEnabled: this.checked })">
        <span class="slider"></span>
      </label>
    </div>

    <div class="app-item">
      <div>
        <div class="app-name">Off-Body Auto-Pause</div>
        <div class="app-id">Diamkan layar &amp; getar saat jam dilepas di meja</div>
      </div>
      <label class="switch">
        <input type="checkbox" id="offBodyPauseToggle" onchange="updatePowerSetting({ offBodyPauseEnabled: this.checked })">
        <span class="slider"></span>
      </label>
    </div>

    <div class="app-item">
      <div>
        <div class="app-name">Kontrol Media iPhone (AMS)</div>
        <div class="app-id">Matikan jika hanya butuh notifikasi agar trafik BLE lebih irit</div>
      </div>
      <label class="switch">
        <input type="checkbox" id="amsEnabledToggle" onchange="updatePowerSetting({ amsEnabled: this.checked })">
        <span class="slider"></span>
      </label>
    </div>

    <div class="app-item" style="border-bottom: none;">
      <div>
        <div class="app-name">Jam Tidur (Quiet Hours)</div>
        <div id="quietHoursStatusTxt" class="app-id">Tidak menyalakan layar &amp; getar pada rentang waktu ini</div>
      </div>
      <label class="switch">
        <input type="checkbox" id="quietHoursToggle" onchange="updatePowerSetting({ quietHoursEnabled: this.checked })">
        <span class="slider"></span>
      </label>
    </div>

    <div class="grid-2" style="margin-top: 8px;">
      <div>
        <div style="font-size: 11px; color: var(--muted); margin-bottom: 4px;">Mulai Tidur</div>
        <input type="time" id="quietStartInput" class="input-text" style="margin-bottom: 0;" onchange="updatePowerSetting({ quietHoursStart: this.value })">
      </div>
      <div>
        <div style="font-size: 11px; color: var(--muted); margin-bottom: 4px;">Bangun</div>
        <input type="time" id="quietEndInput" class="input-text" style="margin-bottom: 0;" onchange="updatePowerSetting({ quietHoursEnd: this.value })">
      </div>
    </div>
  </div>

  <!-- QUICK REMOTE ACTIONS -->
  <div class="card">
    <div class="card-title">KONTROL JARAK JAUH</div>
    <div class="grid-2">
      <button class="btn btn-outline" onclick="pingWatch()">🔔 Getarkan Jam</button>
      <button class="btn btn-outline" onclick="sendTestNotification()">🧪 Test Notif Jam</button>
    </div>
  </div>

  <!-- AUTO-SCRAPER & SYNC ICON APLIKASI (APPLE APP STORE) -->
  <div class="card">
    <div class="card-title">
      <span>AUTO-SYNC ICON APLIKASI ASLI (APPLE APP STORE)</span>
      <span style="font-size: 10px; color: var(--accent); font-weight: normal;">OFFICIAL ICONS</span>
    </div>
    <p style="font-size: 12px; color: var(--muted); margin-bottom: 12px;">
      Secara otomatis mencari dan mengunduh logo asli resolusi tinggi dari Apple App Store untuk semua aplikasi iPhone Anda (WhatsApp, Instagram, TikTok, Gmail, Tokopedia, BCA, dll). Notifikasi di Galaxy Watch akan menampilkan logo resmi asli, bukan icon generik bawaan.
    </p>

    <div class="progress-bg" id="syncIconProgressBg">
      <div class="progress-bar" id="syncIconProgressBar"></div>
    </div>
    <div id="syncIconStatusText" style="display: none; font-size: 12px; color: var(--accent); text-align: center; margin-top: 6px; font-weight: 600;"></div>

    <button id="syncIconsBtn" class="btn btn-primary" style="background: linear-gradient(135deg, #3B82F6, #8B5CF6);" onclick="syncAppIcons()">
      🔄 Auto-Scrape & Sinkronkan Semua Icon Aplikasi Sekarang
    </button>

    <div style="margin-top: 14px;">
      <div style="font-size: 11px; font-weight: 700; color: var(--muted); margin-bottom: 6px; letter-spacing: 0.5px;">ICON APLIKASI TER-CACHE DI JAM:</div>
      <div id="cachedIconsList" class="avatar-grid"><span style="font-size: 12px; color: var(--muted);">Belum ada icon ter-cache. Klik tombol sinkronisasi di atas.</span></div>
    </div>
  </div>

  <!-- DUAL OPTION: SINKRONISASI KONTAK & WHATSAPP -->
  <div class="card">
    <div class="card-title">
      <span>SINKRONISASI KONTAK & WHATSAPP</span>
      <span style="font-size: 10px; color: var(--accent); font-weight: normal;">PILIHAN A & C</span>
    </div>
    <p style="font-size: 12px; color: var(--muted); margin-bottom: 12px;">
      Tampilkan foto wajah aktual di notifikasi WhatsApp, Telegram, iMessage & panggilan Galaxy Watch 6. Pilih metode yang paling nyaman bagi Anda:
    </p>

    <!-- TAB SELECTOR -->
    <div class="filter-pills" style="margin-bottom: 14px;">
      <button id="tabOptionC" class="pill-tab active" onclick="switchSyncTab('optionC')">⚡ Opsi C: 1-Tap Shortcut & vCard (Rekomendasi)</button>
      <button id="tabOptionA" class="pill-tab" onclick="switchSyncTab('optionA')">🌐 Opsi A: WhatsApp Web Sync</button>
    </div>

    <!-- CONTENT TAB OPSI C -->
    <div id="contentOptionC">
      <!-- Sub-opsi C1: 1-Tap Apple Shortcut -->
      <div style="background: rgba(16, 185, 129, 0.1); border: 1px solid rgba(16, 185, 129, 0.3); border-radius: 14px; padding: 14px; margin-bottom: 12px;">
        <div style="display: flex; align-items: center; justify-content: space-between; margin-bottom: 6px;">
          <span style="font-size: 13px; font-weight: 700; color: #10B981;">⚡ Pilihan 1: 1-Tap Apple Shortcut (iPhone)</span>
          <span class="badge" style="background: rgba(16, 185, 129, 0.2); color: #10B981; font-size: 10px;">0% BATERAI DRAIN</span>
        </div>
        <p style="font-size: 11px; color: #CBD5E1; line-height: 1.4; margin-bottom: 10px;">
          Otomatis mengambil semua kontak & foto profil dari buku telepon iPhone dan mengirimkannya ke Galaxy Watch hanya dengan 1 ketukan. 100% aman, offline & tanpa risiko banned.
        </p>
        <a href="shortcuts://run-shortcut?name=WearNow%20Sync" class="btn btn-primary" style="background: #10B981; text-decoration: none; margin-bottom: 6px;">
          ▶️ Jalankan Shortcut "WearNow Sync" di iPhone
        </a>
        <button class="btn btn-outline" style="font-size: 11px; padding: 8px;" onclick="showShortcutGuide()">
          📖 Panduan Buat Shortcut (Hanya 1 Menit)
        </button>
        <div id="shortcutGuideBox" style="display: none; margin-top: 10px; background: var(--card-inner); border-radius: 10px; padding: 12px; font-size: 11px; color: var(--muted); text-align: left;">
          <strong style="color: var(--text);">Cara Buat Shortcut 1-Tap di iPhone:</strong>
          <ol style="margin-left: 18px; margin-top: 6px; line-height: 1.6;">
            <li>Buka aplikasi <strong>Pintasan (Shortcuts)</strong> di iPhone > Tekan <strong>+ (Buat Baru)</strong>.</li>
            <li>Beri nama pintasan: <strong>WearNow Sync</strong>.</li>
            <li>Tambahkan tindakan: <strong>Cari Kontak (Find Contacts)</strong> > Filter <em>Memiliki Foto adalah Benar</em>.</li>
            <li>Tambahkan tindakan: <strong>Dapatkan Konten URL (Get Contents of URL)</strong>:
              <br>• URL: <code>http://wearnow.local:8080/api/bulk-upload-avatars</code>
              <br>• Metode: <code>POST</code>
              <br>• Isi Permintaan (Request Body): JSON dengan kontak.
            </li>
            <li>Tekan Selesai. Kini Anda cukup tekan 1 tombol kapan pun ingin menyinkronkan!</li>
          </ol>
        </div>
      </div>

      <!-- Sub-opsi C2: vCard .vcf File Importer -->
      <div style="background: rgba(37, 99, 235, 0.1); border: 1px dashed rgba(96, 165, 250, 0.4); border-radius: 14px; padding: 14px; margin-bottom: 12px; text-align: center;">
        <div style="font-size: 13px; font-weight: 700; color: #60A5FA; margin-bottom: 4px;">📁 Pilihan 2: Ekspor Buku Kontak iPhone (.vcf)</div>
        <div style="font-size: 11px; color: #CBD5E1; margin-bottom: 10px; line-height: 1.4;">
          Di iPhone: Buka aplikasi <strong>Kontak</strong> > Tahan <strong>Semua Kontak</strong> > <strong>Ekspor</strong> > Simpan File. Lalu pilih filenya di sini!
        </div>
        <input type="file" id="vcfInput" accept=".vcf,.vcard" style="display: none;" onchange="importVcfFile(this)">
        <button class="btn btn-primary" onclick="document.getElementById('vcfInput').click()" style="background: #2563EB; width: auto; display: inline-block; padding: 10px 18px; font-size: 12px; margin: 0 auto;">
          📂 Pilih File Kontak iPhone (.vcf)
        </button>
        <div id="vcfProgress" style="display: none; font-size: 11px; color: #10B981; margin-top: 8px; font-weight: 600;">Memproses kontak...</div>
      </div>

      <!-- Sub-opsi C3: Manual Single Avatar Upload -->
      <div style="font-size: 11px; font-weight: 700; color: var(--muted); margin-bottom: 6px; letter-spacing: 0.5px;">ATAU UNGGAH MANUAL PER KONTAK:</div>
      <input type="text" id="avatarName" class="input-text" placeholder="Nama Kontak / No. HP (misal: Budi Santoso, +628123...)">
      <input type="file" id="avatarFile" accept="image/*" class="input-text" onchange="previewAvatar(this)">
      <div id="avatarPreviewContainer" style="display: none; text-align: center; margin: 10px 0;">
        <img id="avatarPreviewImg" style="width: 64px; height: 64px; border-radius: 50%; object-fit: cover; border: 2px solid var(--accent); box-shadow: 0 4px 12px var(--accent-glow);">
      </div>
      <button class="btn btn-primary" onclick="uploadAvatar()">💾 Simpan Foto Profil ke Jam</button>
    </div>

    <!-- CONTENT TAB OPSI A -->
    <div id="contentOptionA" style="display: none;">
      <div style="background: rgba(37, 211, 102, 0.1); border: 1px solid rgba(37, 211, 102, 0.3); border-radius: 14px; padding: 16px; margin-bottom: 12px; text-align: center;">
        <div style="display: flex; align-items: center; justify-content: center; gap: 8px; margin-bottom: 8px;">
          <span style="font-size: 20px;">💬</span>
          <span style="font-size: 14px; font-weight: 700; color: #25D366;">WhatsApp Web Multi-Device Sync</span>
        </div>
        <p style="font-size: 11px; color: #CBD5E1; line-height: 1.4; margin-bottom: 12px;">
          Tautkan WhatsApp langsung via Web Controller. Foto profil kontak pesan masuk akan otomatis tersimpan ke Galaxy Watch Anda.
        </p>

        <!-- Connection Status Card -->
        <div id="waStatusBox" style="background: var(--card-inner); border-radius: 12px; padding: 12px; margin-bottom: 12px; border: 1px solid var(--border);">
          <div style="font-size: 11px; color: var(--muted); margin-bottom: 2px;">STATUS WHATSAPP:</div>
          <div id="waStatusText" style="font-size: 13px; font-weight: 700; color: #60A5FA;">Memeriksa status...</div>
          <div id="waAccountJid" style="font-size: 11px; color: #10B981; margin-top: 4px; display: none;"></div>
        </div>

        <!-- QR Code Display Area -->
        <div id="waQrContainer" style="display: none; margin: 16px auto; text-align: center;">
          <div style="background: white; padding: 12px; border-radius: 16px; display: inline-block; box-shadow: 0 4px 20px rgba(0,0,0,0.4);">
            <img id="waQrImg" style="width: 200px; height: 200px; display: block;" alt="WhatsApp QR">
          </div>
          <div style="font-size: 12px; font-weight: 700; color: #F8FAFC; margin-top: 10px;">
            Pindai dengan WhatsApp di iPhone Anda:
          </div>
          <div style="font-size: 11px; color: var(--muted); margin-top: 2px;">
            Buka WhatsApp > <strong>Pengaturan</strong> > <strong>Perangkat Tertaut</strong> > <strong>Tautkan Perangkat</strong>
          </div>
          <div style="font-size: 10px; color: #94A3B8; margin-top: 6px; font-style: italic;">
            💡 Tips: Buka web controller ini di Laptop/iPad jika ingin memindai langsung menggunakan kamera iPhone.
          </div>
        </div>

        <!-- Action Buttons -->
        <div id="waActionGroup">
          <button id="waConnectBtn" class="btn btn-primary" style="background: #25D366; color: black; font-weight: bold;" onclick="connectWhatsApp()">
            🔗 Mulai Tautkan WhatsApp (Tampilkan QR)
          </button>
          <button id="waDisconnectBtn" class="btn btn-danger" style="display: none; margin-top: 8px;" onclick="disconnectWhatsApp()">
            Putuskan Akun WhatsApp (Logout)
          </button>
        </div>
      </div>
    </div>

    <!-- SAVED AVATARS LIST (APPLIES TO BOTH OPTIONS) -->
    <div style="margin-top: 16px;">
      <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 6px;">
        <span style="font-size: 11px; font-weight: 700; color: var(--muted); letter-spacing: 0.5px;">FOTO KONTAK TERSIMPAN DI JAM:</span>
        <span id="avatarCountBadge" class="badge" style="background: var(--card-inner); color: var(--accent);">0 Foto</span>
      </div>
      <div id="savedAvatarsList" class="avatar-grid"><span style="font-size: 12px; color: var(--muted);">Belum ada foto tersimpan. Gunakan Opsi C atau Opsi A di atas.</span></div>
    </div>
  </div>

  <!-- SOLUSI 4: PUSH MEDIA & FOTO -->
  <div class="card">
    <div class="card-title">KIRIM NOTIFIKASI MEDIA (SOLUSI 4)</div>
    <p style="font-size: 12px; color: var(--muted); margin-bottom: 12px;">
      Uji coba langsung pengiriman gambar / media WhatsApp ke Samsung Galaxy Watch via Local Wi-Fi Bridge.
    </p>
    <input type="text" id="mediaTitle" class="input-text" placeholder="Pengirim / Judul (misal: Budi Santoso)">
    <input type="text" id="mediaMessage" class="input-text" placeholder="Keterangan / Caption foto">
    <input type="file" id="mediaFile" accept="image/*" class="input-text" onchange="previewMedia(this)">
    
    <div id="mediaPreviewContainer" style="display: none; text-align: center; margin: 10px 0;">
      <img id="mediaPreviewImg" style="max-width: 100%; max-height: 140px; border-radius: 12px; object-fit: cover; border: 1px solid var(--border);">
    </div>

    <button class="btn btn-primary" style="background: #8B5CF6;" onclick="pushMediaNotification()">📷 Kirim Foto ke Layar Jam</button>
  </div>

  <!-- WIFI & CLOUD OTA APP UPDATE -->
  <div class="card">
    <div class="card-title">UPDATE APLIKASI (CLOUD & WI-FI OTA)</div>

    <div style="background: var(--card-inner); border: 1px solid var(--border); border-radius: 14px; padding: 14px; margin-bottom: 14px;">
      <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px;">
        <span style="font-size: 12px; font-weight: 700; color: var(--accent);">☁️ CLOUD OTA (GITHUB RELEASES)</span>
        <span id="otaCurrentVersion" class="badge" style="background: rgba(59,130,246,0.15); color: var(--accent);">v--</span>
      </div>
      <div style="display: grid; grid-template-columns: 1fr 1fr; gap: 8px; margin-bottom: 8px;">
        <input type="text" id="otaOwnerInput" class="input-text" style="margin-bottom: 0;" placeholder="GitHub Owner (misal: drbayukresna)">
        <input type="text" id="otaRepoInput" class="input-text" style="margin-bottom: 0;" placeholder="Repo (misal: WearNow)">
      </div>
      <div style="display: flex; justify-content: space-between; align-items: center; margin: 8px 0;">
        <span style="font-size: 12px; color: var(--muted);">Auto-cek update berkala</span>
        <label class="switch">
          <input type="checkbox" id="otaAutoCheckToggle" onchange="saveOtaConfig()">
          <span class="slider"></span>
        </label>
      </div>
      <div id="otaCloudStatus" style="font-size: 12px; color: var(--text); margin: 8px 0;">Memuat status OTA...</div>
      <div class="progress-bg" id="otaCloudProgressBg">
        <div class="progress-bar" id="otaCloudProgressFill"></div>
      </div>
      <div class="grid-2" style="margin-top: 8px;">
        <button class="btn btn-outline" style="margin-top: 0;" onclick="checkGithubOta()">🔍 Cek Update</button>
        <button class="btn btn-primary" style="margin-top: 0;" id="otaInstallBtn" onclick="installGithubOta()">⬇️ Unduh & Pasang</button>
      </div>
    </div>

    <div style="font-size: 11px; font-weight: 700; color: var(--muted); margin-bottom: 6px; letter-spacing: 0.5px;">ATAU UNGGAH APK MANUAL VIA WI-FI:</div>
    <input type="file" id="apkFileInput" accept=".apk" class="input-text">
    <div class="progress-bg" id="apkProgressBg">
      <div class="progress-bar" id="apkProgressFill"></div>
    </div>
    <div id="apkStatusText" style="font-size: 12px; color: var(--muted); margin-top: 6px; display: none;"></div>
    <button class="btn btn-primary" style="background: var(--green);" onclick="uploadApk()">🚀 Unggah & Pasang APK di Jam</button>
  </div>

  <!-- APP FILTER -->
  <div class="card">
    <div class="card-title">
      <span>FILTER NOTIFIKASI APLIKASI</span>
      <label class="switch">
        <input type="checkbox" id="filterMaster" onchange="toggleMasterFilter(this.checked)">
        <span class="slider"></span>
      </label>
    </div>
    <p style="font-size: 12px; color: var(--muted); margin-bottom: 10px;">
      Jika aktif, hanya aplikasi yang dicentang yang akan menggetarkan jam Anda.
    </p>
    
    <input type="text" id="appSearchInput" class="input-text" placeholder="🔍 Cari aplikasi... (WhatsApp, Instagram, Bank)" oninput="filterAppList()">
    
    <div class="filter-pills">
      <button class="pill-tab active" onclick="setAppCategory('all', this)">Semua</button>
      <button class="pill-tab" onclick="setAppCategory('chat', this)">Chat & Sosmed</button>
      <button class="pill-tab" onclick="setAppCategory('bank', this)">Finansial</button>
      <button class="pill-tab" onclick="setAppCategory('system', this)">Sistem</button>
    </div>

    <div id="appList"></div>
  </div>

  <!-- RECENT NOTIFICATIONS -->
  <div class="card">
    <div class="card-title">
      <span>LOG NOTIFIKASI JAM TERAKHIR</span>
      <button onclick="clearNotifs()" style="background: none; border: none; color: var(--red); font-size: 12px; cursor: pointer; font-weight: 700;">Hapus Semua</button>
    </div>
    <div id="notifList"><p style="font-size: 12px; color: var(--muted);">Belum ada notifikasi tersimpan.</p></div>
  </div>

<script>
  function escapeHtml(str) {
    if (!str) return '';
    return String(str).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  }

  // --- THEME MANAGEMENT (LIGHT / DARK) ---
  let currentTheme = localStorage.getItem('wearbridge_theme') || 'dark';
  applyTheme(currentTheme);

  function applyTheme(theme) {
    currentTheme = theme;
    localStorage.setItem('wearbridge_theme', theme);
    document.documentElement.setAttribute('data-theme', theme);
    document.getElementById('themeIcon').innerText = theme === 'light' ? '🌙' : '☀️';
  }

  function toggleTheme() {
    applyTheme(currentTheme === 'light' ? 'dark' : 'light');
  }

  // --- SMART POLLING CONTROL ---
  let isLiveSync = true;
  let statusInterval = null;
  let notifsInterval = null;
  let waInterval = null;

  function toggleLiveSync() {
    isLiveSync = !isLiveSync;
    const btn = document.getElementById('syncToggleBtn');
    const txt = document.getElementById('syncText');
    if (isLiveSync) {
      txt.innerText = 'Sync: ON';
      btn.style.borderColor = 'var(--green)';
      startPolling();
    } else {
      txt.innerText = 'Sync: Jeda';
      btn.style.borderColor = 'var(--muted)';
      stopPolling();
    }
  }

  // Pause polling if user minimizes/hides Safari tab to save watch battery!
  document.addEventListener('visibilitychange', function() {
    if (document.hidden) {
      stopPolling();
    } else if (isLiveSync) {
      startPolling();
      fetchStatus();
      fetchNotifs();
    }
  });

  function startPolling() {
    stopPolling();
    statusInterval = setInterval(fetchStatus, 8000);
    notifsInterval = setInterval(fetchNotifs, 15000);
    waInterval = setInterval(fetchWaStatus, 10000);
  }

  function stopPolling() {
    if (statusInterval) clearInterval(statusInterval);
    if (notifsInterval) clearInterval(notifsInterval);
    if (waInterval) clearInterval(waInterval);
    statusInterval = null;
    notifsInterval = null;
    waInterval = null;
  }

  // --- ON-DEMAND VITALS MEASURING ---
  async function requestVitalsMeasurement() {
    const btn = document.getElementById('measureBtn');
    btn.disabled = true;
    btn.innerText = '⏳ Memulai pengukuran di jam...';
    
    try {
      const res = await fetch('/api/measure-vitals', { method: 'POST' });
      const data = await res.json();
      startMeasuringUI(15);
    } catch(e) {
      btn.disabled = false;
      btn.innerText = '💓 Ukur Detak Jantung Sekarang (15 Detik)';
      alert('Gagal memicu pengukuran. Pastikan jam menyala dan terhubung ke Wi-Fi.');
    }
  }

  function startMeasuringUI(seconds) {
    const bg = document.getElementById('measureProgressBg');
    const bar = document.getElementById('measureProgressBar');
    const txt = document.getElementById('measureStatusText');
    const btn = document.getElementById('measureBtn');

    bg.style.display = 'block';
    txt.style.display = 'block';
    btn.disabled = true;

    let remaining = seconds;
    bar.style.width = '0%';

    const timer = setInterval(function() {
      remaining--;
      const percent = Math.round(((seconds - remaining) / seconds) * 100);
      bar.style.width = percent + '%';
      txt.innerText = 'Mengukur detak jantung di Galaxy Watch... (' + remaining + ' detik)';
      btn.innerText = '💓 Mengukur... (' + remaining + 's)';

      if (remaining <= 0) {
        clearInterval(timer);
        bg.style.display = 'none';
        txt.style.display = 'none';
        btn.disabled = false;
        btn.innerText = '💓 Ukur Detak Jantung Sekarang (15 Detik)';
        fetchStatus();
      }
    }, 1000);
  }

  // --- STATUS & LIVE DATA ---
  let allKnownApps = [];
  let currentCategory = 'all';

  async function fetchStatus() {
    try {
      const res = await fetch('/api/status');
      if (res.status === 401) {
        window.location.reload();
        return;
      }
      const data = await res.json();

      document.getElementById('statusBadge').className = data.connected ? 'badge badge-connected' : 'badge badge-disconnected';
      document.getElementById('statusBadge').innerHTML = data.connected ? '<span class="badge-pulse"></span> BLE Connected' : '○ Standby';
      
      document.getElementById('watchBat').innerText = data.watchBattery >= 0 ? data.watchBattery + '%' : '--%';
      document.getElementById('iphoneBat').innerText = data.iphoneBattery >= 0 ? data.iphoneBattery + '%' : '--%';
      
      document.getElementById('bpmNum').innerText = data.heartRate > 0 ? data.heartRate : '--';
      document.getElementById('hrZone').innerText = data.heartRateZone || 'Resting';
      document.getElementById('ecgVal').innerText = data.ecgStatus || 'Normal Sinus Rhythm';
      
      if (data.healthTimestamp) {
        const timeStr = new Date(data.healthTimestamp).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
        document.getElementById('vitalsTime').innerText = 'Pukul ' + timeStr;
      }

      if (data.timeoutRemainingSeconds !== undefined) {
        const m = Math.floor(data.timeoutRemainingSeconds / 60);
        const s = data.timeoutRemainingSeconds % 60;
        document.getElementById('timeoutRemaining').innerText = m + 'm ' + s + 's';
      }

      if (document.getElementById('powerSaverToggle')) {
        document.getElementById('powerSaverToggle').checked = !!data.batterySaverEnabled;
        document.getElementById('autoBatterySaverToggle').checked = !!data.autoBatterySaverEnabled;
        document.getElementById('offBodyPauseToggle').checked = !!data.offBodyPauseEnabled;
        document.getElementById('amsEnabledToggle').checked = !!data.amsEnabled;
        document.getElementById('quietHoursToggle').checked = !!data.quietHoursEnabled;

        const qStart = document.getElementById('quietStartInput');
        const qEnd = document.getElementById('quietEndInput');
        if (document.activeElement !== qStart && data.quietHoursStart) qStart.value = data.quietHoursStart;
        if (document.activeElement !== qEnd && data.quietHoursEnd) qEnd.value = data.quietHoursEnd;

        const onBodyBadge = document.getElementById('onBodyBadge');
        if (onBodyBadge) {
          onBodyBadge.innerText = data.isOnBody ? 'Di Pergelangan' : 'Dilepas (Pause)';
          onBodyBadge.style.color = data.isOnBody ? 'var(--green)' : '#F59E0B';
          onBodyBadge.style.background = data.isOnBody ? 'rgba(16,185,129,0.15)' : 'rgba(245,158,11,0.15)';
        }
        const quietStatus = document.getElementById('quietHoursStatusTxt');
        if (quietStatus) {
          quietStatus.innerText = data.quietHoursActiveNow
            ? 'Aktif sekarang — notifikasi masuk diam-diam ke tray'
            : 'Tidak menyalakan layar & getar pada rentang waktu ini';
        }
      }

      document.getElementById('filterMaster').checked = data.filterEnabled;
      allKnownApps = data.knownApps || [];
      renderApps();
    } catch(e) {
      document.getElementById('statusBadge').className = 'badge badge-disconnected';
      document.getElementById('statusBadge').innerHTML = '○ Offline (Server Sleep)';
    }
  }

  async function updatePowerSetting(payload) {
    try {
      const res = await fetch('/api/power-settings', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload)
      });
      if (res.status === 401) {
        window.location.reload();
        return;
      }
      await fetchStatus();
    } catch(e) {}
  }

  function setAppCategory(cat, btn) {
    currentCategory = cat;
    document.querySelectorAll('.pill-tab').forEach(function(p) { p.classList.remove('active'); });
    btn.classList.add('active');
    renderApps();
  }

  function filterAppList() {
    renderApps();
  }

  function renderApps() {
    const container = document.getElementById('appList');
    const query = (document.getElementById('appSearchInput').value || '').toLowerCase().trim();
    container.innerHTML = '';

    if (!allKnownApps || allKnownApps.length === 0) {
      container.innerHTML = '<p style="font-size: 12px; color: var(--muted); padding: 10px 0;">Belum ada aplikasi terdaftar.</p>';
      return;
    }

    const filtered = allKnownApps.filter(function(app) {
      const matchQuery = !query || app.name.toLowerCase().includes(query) || app.id.toLowerCase().includes(query);
      if (!matchQuery) return false;
      if (currentCategory === 'all') return true;
      if (currentCategory === 'chat') {
        return app.id.includes('whatsapp') || app.id.includes('telegram') || app.id.includes('instagram') || app.id.includes('line') || app.id.includes('messenger');
      }
      if (currentCategory === 'bank') {
        return app.id.includes('bca') || app.id.includes('mandiri') || app.id.includes('bri') || app.id.includes('jago') || app.id.includes('dana') || app.id.includes('gopay');
      }
      if (currentCategory === 'system') {
        return app.id.startsWith('com.apple.');
      }
      return true;
    });

    if (filtered.length === 0) {
      container.innerHTML = '<p style="font-size: 12px; color: var(--muted); padding: 10px 0;">Tidak ditemukan aplikasi yang cocok.</p>';
      return;
    }

    filtered.forEach(function(app) {
      const row = document.createElement('div');
      row.className = 'app-item';
      const checkedAttr = app.allowed ? 'checked' : '';
      row.innerHTML = 
        '<div class="app-info">' +
          '<div class="app-dot"></div>' +
          '<div>' +
            '<div class="app-name">' + escapeHtml(app.name) + '</div>' +
            '<div class="app-id">' + escapeHtml(app.id) + '</div>' +
          '</div>' +
        '</div>' +
        '<label class="switch">' +
          '<input type="checkbox" ' + checkedAttr + ' onchange="toggleApp(\'' + app.id + '\', this.checked)">' +
          '<span class="slider"></span>' +
        '</label>';
      container.appendChild(row);
    });
  }

  async function toggleMasterFilter(enabled) {
    await fetch('/api/filter', { method: 'POST', body: JSON.stringify({ enabled: enabled }) });
  }

  async function toggleApp(appId, allowed) {
    await fetch('/api/filter', { method: 'POST', body: JSON.stringify({ appId: appId, allowed: allowed }) });
  }

  async function pingWatch() {
    await fetch('/api/ping', { method: 'POST' });
  }

  async function sendTestNotification() {
    await fetch('/api/test-notification', { method: 'POST' });
  }

  // --- AVATAR MANAGEMENT ---
  let selectedAvatarBase64 = null;

  function previewAvatar(input) {
    if (input.files && input.files[0]) {
      const reader = new FileReader();
      reader.onload = function(e) {
        selectedAvatarBase64 = e.target.result;
        document.getElementById('avatarPreviewImg').src = selectedAvatarBase64;
        document.getElementById('avatarPreviewContainer').style.display = 'block';
      };
      reader.readAsDataURL(input.files[0]);
    }
  }

  async function uploadAvatar() {
    const name = document.getElementById('avatarName').value.trim();
    if (!name) { alert('Masukkan nama kontak!'); return; }
    if (!selectedAvatarBase64) { alert('Pilih foto terlebih dahulu!'); return; }

    const res = await fetch('/api/upload-avatar', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name: name, imageBase64: selectedAvatarBase64 })
    });
    const data = await res.json();
    if (data.status === 'ok') {
      alert('Foto profil untuk "' + name + '" berhasil disimpan ke jam!');
      document.getElementById('avatarName').value = '';
      document.getElementById('avatarFile').value = '';
      document.getElementById('avatarPreviewContainer').style.display = 'none';
      selectedAvatarBase64 = null;
      fetchAvatars();
    }
  }

  async function importVcfFile(input) {
    const file = input.files[0];
    if (!file) return;
    const progressEl = document.getElementById('vcfProgress');
    progressEl.style.display = 'block';
    progressEl.innerText = 'Membaca kontak dari file ' + file.name + '...';

    try {
      const text = await file.text();
      const vcards = text.split(/BEGIN:VCARD/i).filter(b => b.trim().length > 0);
      const contacts = [];

      for (const vcard of vcards) {
        // Extract Full Name
        const fnMatch = vcard.match(/(?:^|\n)FN(?:;[^:]*)?:([^\r\n]+)/i);
        const name = fnMatch ? fnMatch[1].trim() : '';

        // Extract Phone
        const telMatch = vcard.match(/(?:^|\n)TEL(?:;[^:]*)?:([^\r\n]+)/i);
        const phone = telMatch ? telMatch[1].trim() : '';

        // Extract Photo Base64
        const photoMatch = vcard.match(/(?:^|\n)PHOTO[^:]*:([A-Za-z0-9+/=\r\n\s]+?)(?=\n[A-Z-]+:|\nEND:VCARD)/i);
        if (photoMatch && (name || phone)) {
          const rawBase64 = photoMatch[1].replace(/[\r\n\s]/g, '');
          if (rawBase64.length > 50) {
            contacts.push({
              name: name,
              phone: phone,
              imageBase64: 'data:image/jpeg;base64,' + rawBase64
            });
          }
        }
      }

      if (contacts.length === 0) {
        alert('File kontak ini tidak memiliki kontak dengan foto profil.');
        progressEl.style.display = 'none';
        return;
      }

      progressEl.innerText = 'Mengunggah ' + contacts.length + ' foto profil kontak ke Galaxy Watch...';

      const res = await fetch('/api/bulk-upload-avatars', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ contacts: contacts })
      });
      const data = await res.json();
      alert('Berhasil menyinkronkan ' + (data.count || contacts.length) + ' foto profil kontak iPhone ke Galaxy Watch!');
      progressEl.style.display = 'none';
      fetchAvatars();
    } catch (e) {
      alert('Gagal memproses file vCard: ' + e.message);
      progressEl.style.display = 'none';
    } finally {
      input.value = '';
    }
  }

  // --- DUAL OPTION SYNC: OPTION C & OPTION A ---
  function switchSyncTab(tab) {
    const tabC = document.getElementById('tabOptionC');
    const tabA = document.getElementById('tabOptionA');
    const contentC = document.getElementById('contentOptionC');
    const contentA = document.getElementById('contentOptionA');

    if (tab === 'optionC') {
      tabC.classList.add('active');
      tabA.classList.remove('active');
      contentC.style.display = 'block';
      contentA.style.display = 'none';
    } else {
      tabA.classList.add('active');
      tabC.classList.remove('active');
      contentA.style.display = 'block';
      contentC.style.display = 'none';
      fetchWaStatus();
    }
  }

  function showShortcutGuide() {
    const box = document.getElementById('shortcutGuideBox');
    box.style.display = box.style.display === 'none' ? 'block' : 'none';
  }

  async function fetchWaStatus() {
    try {
      const res = await fetch('/api/wa/status');
      const data = await res.json();
      const statusTxt = document.getElementById('waStatusText');
      const jidTxt = document.getElementById('waAccountJid');
      const qrBox = document.getElementById('waQrContainer');
      const qrImg = document.getElementById('waQrImg');
      const connectBtn = document.getElementById('waConnectBtn');
      const disconnectBtn = document.getElementById('waDisconnectBtn');

      if (!statusTxt) return false;
      statusTxt.innerText = data.status || 'Belum Ditautkan';

      if (data.connected) {
        if (waPollTimer) { clearInterval(waPollTimer); waPollTimer = null; }
        statusTxt.innerText = '✅ Terhubung ke WhatsApp';
        statusTxt.style.color = '#10B981';
        if (jidTxt) {
          jidTxt.style.display = 'block';
          jidTxt.innerText = 'Akun: ' + (data.accountJid ? data.accountJid.split('@')[0] : 'Aktif');
        }
        if (qrBox) qrBox.style.display = 'none';
        if (connectBtn) connectBtn.style.display = 'none';
        if (disconnectBtn) disconnectBtn.style.display = 'block';
        return true;
      } else {
        if (jidTxt) jidTxt.style.display = 'none';
        if (disconnectBtn) disconnectBtn.style.display = 'none';
        if (connectBtn) connectBtn.style.display = 'block';

        if (data.hasQr) {
          if (qrBox) qrBox.style.display = 'block';
          if (qrImg) qrImg.src = '/api/wa/qr.png?t=' + Date.now();
          if (connectBtn) connectBtn.innerText = '🔄 Muat Ulang QR Tautan';
          return true;
        } else {
          if (qrBox) qrBox.style.display = 'none';
          if (connectBtn) connectBtn.innerText = '🔗 Mulai Tautkan WhatsApp (Tampilkan QR)';
          return false;
        }
      }
    } catch(e) {
      return false;
    }
  }

  let waPollTimer = null;
  async function connectWhatsApp() {
    const btn = document.getElementById('waConnectBtn');
    if (btn) {
      btn.disabled = true;
      btn.innerText = '⏳ Menghubungkan...';
    }
    const statusTxt = document.getElementById('waStatusText');
    if (statusTxt) statusTxt.innerText = 'Mengaktifkan Wi-Fi Jam & Menghubungi WhatsApp...';
    try {
      await fetch('/api/wa/connect', { method: 'POST' });
      if (waPollTimer) clearInterval(waPollTimer);
      let pollCount = 0;
      waPollTimer = setInterval(async () => {
        pollCount++;
        const done = await fetchWaStatus();
        if (done || pollCount > 40) {
          clearInterval(waPollTimer);
          waPollTimer = null;
        }
      }, 1500);
      setTimeout(fetchWaStatus, 800);
    } catch (e) {
      alert('Gagal memulai koneksi WhatsApp. Pastikan Wi-Fi jam aktif.');
    } finally {
      if (btn) btn.disabled = false;
    }
  }

  async function disconnectWhatsApp() {
    if (!confirm('Putuskan akun WhatsApp dari Galaxy Watch?')) return;
    await fetch('/api/wa/disconnect', { method: 'POST' });
    fetchWaStatus();
  }

  async function fetchAvatars() {
    try {
      const res = await fetch('/api/avatars');
      const list = await res.json();
      const container = document.getElementById('savedAvatarsList');
      const badge = document.getElementById('avatarCountBadge');
      if (badge && list) badge.innerText = list.length + ' Foto';
      if (!list || list.length === 0) {
        container.innerHTML = '<span style="font-size: 12px; color: var(--muted);">Belum ada foto tersimpan.</span>';
        return;
      }
      container.innerHTML = list.map(function(item) {
        return '<div class="avatar-card"><span>' + escapeHtml(item) + '</span><button class="avatar-del" onclick="deleteAvatar(\'' + item + '\')">×</button></div>';
      }).join('');
    } catch(e) {}
  }

  async function deleteAvatar(name) {
    if (!confirm('Hapus foto profil untuk ' + name + '?')) return;
    await fetch('/api/delete-avatar', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name: name })
    });
    fetchAvatars();
  }

  // --- MEDIA PUSH (SOLUSI 4) ---
  let selectedMediaBase64 = null;

  function previewMedia(input) {
    if (input.files && input.files[0]) {
      const reader = new FileReader();
      reader.onload = function(e) {
        selectedMediaBase64 = e.target.result;
        document.getElementById('mediaPreviewImg').src = selectedMediaBase64;
        document.getElementById('mediaPreviewContainer').style.display = 'block';
      };
      reader.readAsDataURL(input.files[0]);
    }
  }

  async function pushMediaNotification() {
    const title = document.getElementById('mediaTitle').value.trim() || 'WhatsApp Media';
    const message = document.getElementById('mediaMessage').value.trim() || '📷 Foto baru diterima';
    if (!selectedMediaBase64) { alert('Pilih foto yang ingin dikirim ke jam!'); return; }

    const res = await fetch('/api/push-media', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        title: title,
        message: message,
        appId: 'net.whatsapp.WhatsApp',
        imageBase64: selectedMediaBase64
      })
    });
    const data = await res.json();
    if (data.status === 'pushed') {
      alert('Foto berhasil dikirim ke layar Galaxy Watch!');
      document.getElementById('mediaFile').value = '';
      document.getElementById('mediaPreviewContainer').style.display = 'none';
      selectedMediaBase64 = null;
    }
  }

  // --- CLOUD GITHUB OTA ---
  async function fetchOtaStatus() {
    try {
      const res = await fetch('/api/ota/status');
      const data = await res.json();
      document.getElementById('otaCurrentVersion').innerText = 'v' + data.currentVersionName + ' (#' + data.currentVersionCode + ')';
      const ownerEl = document.getElementById('otaOwnerInput');
      const repoEl = document.getElementById('otaRepoInput');
      if (document.activeElement !== ownerEl) ownerEl.value = data.owner || '';
      if (document.activeElement !== repoEl) repoEl.value = data.repo || '';
      document.getElementById('otaAutoCheckToggle').checked = !!data.autoCheck;
      document.getElementById('otaCloudStatus').innerText = data.message || 'Siap memeriksa GitHub Releases';

      const pBg = document.getElementById('otaCloudProgressBg');
      const pFill = document.getElementById('otaCloudProgressFill');
      if (data.state === 'downloading') {
        pBg.style.display = 'block';
        pFill.style.width = (data.progress || 0) + '%';
      } else {
        pBg.style.display = 'none';
      }
    } catch(e) {}
  }

  async function saveOtaConfig() {
    const owner = document.getElementById('otaOwnerInput').value.trim();
    const repo = document.getElementById('otaRepoInput').value.trim();
    const autoCheck = document.getElementById('otaAutoCheckToggle').checked;
    await fetch('/api/ota/config', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ owner: owner, repo: repo, autoCheck: autoCheck })
    });
    fetchOtaStatus();
  }

  async function checkGithubOta() {
    await saveOtaConfig();
    document.getElementById('otaCloudStatus').innerText = 'Memeriksa GitHub Releases...';
    await fetch('/api/ota/check', { method: 'POST' });
    pollOtaUntilSettled();
  }

  async function installGithubOta() {
    await saveOtaConfig();
    document.getElementById('otaCloudStatus').innerText = 'Memulai unduhan & instalasi OTA...';
    await fetch('/api/ota/install', { method: 'POST' });
    pollOtaUntilSettled();
  }

  function pollOtaUntilSettled() {
    let ticks = 0;
    const timer = setInterval(async function() {
      ticks++;
      await fetchOtaStatus();
      if (ticks > 40) clearInterval(timer);
    }, 1000);
  }

  // --- OTA APK INSTALLER ---
  function uploadApk() {
    const fileInput = document.getElementById('apkFileInput');
    if (!fileInput.files || fileInput.files.length === 0) {
      alert('Pilih file APK terlebih dahulu!');
      return;
    }
    const file = fileInput.files[0];
    const progressBg = document.getElementById('apkProgressBg');
    const progressFill = document.getElementById('apkProgressFill');
    const statusText = document.getElementById('apkStatusText');

    progressBg.style.display = 'block';
    statusText.style.display = 'block';
    statusText.innerText = 'Mengunggah APK ke jam (' + (file.size / 1024 / 1024).toFixed(1) + ' MB)...';

    const xhr = new XMLHttpRequest();
    xhr.open('POST', '/api/upload-apk', true);
    xhr.setRequestHeader('Content-Type', 'application/vnd.android.package-archive');

    xhr.upload.onprogress = function(e) {
      if (e.lengthComputable) {
        const percent = Math.round((e.loaded / e.total) * 100);
        progressFill.style.width = percent + '%';
        statusText.innerText = 'Mengunggah: ' + percent + '% (' + (e.loaded / 1024 / 1024).toFixed(1) + 'MB)';
      }
    };

    xhr.onload = function() {
      if (xhr.status === 200) {
        progressFill.style.width = '100%';
        statusText.innerText = '✅ Selesai! Lihat layar Samsung Galaxy Watch untuk konfirmasi update.';
        alert('APK berhasil diunggah! Silakan lihat layar jam Anda untuk menekan tombol "Update".');
      } else {
        statusText.innerText = '❌ Gagal mengunggah APK (' + xhr.status + ')';
      }
    };

    xhr.onerror = function() {
      statusText.innerText = '❌ Terjadi kesalahan jaringan saat mengunggah.';
    };

    xhr.send(file);
  }

  // --- NOTIFICATION HISTORY ---
  async function fetchNotifs() {
    try {
      const res = await fetch('/api/notifications');
      const data = await res.json();
      const container = document.getElementById('notifList');
      if (!data || data.length === 0) {
        container.innerHTML = '<p style="font-size: 12px; color: var(--muted); padding: 10px 0;">Belum ada notifikasi tersimpan.</p>';
        return;
      }
      container.innerHTML = data.map(function(n) {
        return '<div class="notif-card">' +
          '<div class="notif-top"><span style="color: var(--accent); font-weight: 700;">' + escapeHtml(n.app) + '</span><span>' + new Date(n.time).toLocaleTimeString([], {hour: '2-digit', minute:'2-digit'}) + '</span></div>' +
          '<div class="notif-title">' + escapeHtml(n.title) + '</div>' +
          '<div class="notif-body">' + escapeHtml(n.message) + '</div>' +
        '</div>';
      }).join('');
    } catch(e) {}
  }

  async function clearNotifs() {
    await fetch('/api/clear', { method: 'POST' });
    fetchNotifs();
  }

  // --- AUTO-SCRAPER & SYNC APP ICONS ---
  async function syncAppIcons() {
    const btn = document.getElementById('syncIconsBtn');
    const bg = document.getElementById('syncIconProgressBg');
    const bar = document.getElementById('syncIconProgressBar');
    const txt = document.getElementById('syncIconStatusText');

    btn.disabled = true;
    bg.style.display = 'block';
    txt.style.display = 'block';
    bar.style.width = '35%';
    txt.innerText = 'Mengunduh icon resmi Apple App Store untuk semua aplikasi...';

    try {
      const res = await fetch('/api/sync-icons', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({})
      });
      const data = await res.json();
      bar.style.width = '100%';
      txt.innerText = '✅ Selesai! ' + data.synced + ' dari ' + data.total + ' icon aplikasi berhasil di-cache ke jam!';
      alert('Selesai! ' + data.synced + ' icon resmi Apple App Store berhasil disinkronkan ke Galaxy Watch.');
      fetchCachedIcons();
    } catch(e) {
      txt.innerText = '❌ Terjadi kesalahan saat sinkronisasi icon.';
    } finally {
      btn.disabled = false;
      setTimeout(function() {
        bg.style.display = 'none';
        txt.style.display = 'none';
      }, 5000);
    }
  }

  async function fetchCachedIcons() {
    try {
      const res = await fetch('/api/app-icons');
      const list = await res.json();
      const container = document.getElementById('cachedIconsList');
      if (!list || list.length === 0) {
        container.innerHTML = '<span style="font-size: 12px; color: var(--muted);">Belum ada icon ter-cache. Klik tombol sinkronisasi di atas.</span>';
        return;
      }
      container.innerHTML = list.map(function(item) {
        return '<div class="avatar-card"><span style="color: var(--accent);">📱</span><span>' + escapeHtml(item) + '</span></div>';
      }).join('');
    } catch(e) {}
  }

  // INITIAL RUN
  if (window.location.search.indexOf('pin=') !== -1) {
    window.history.replaceState(null, '', '/');
  }
  fetchStatus();
  fetchOtaStatus();
  fetchNotifs();
  fetchAvatars();
  fetchCachedIcons();
  fetchWaStatus();
  startPolling();
</script>
</body>
</html>
        """.trimIndent()
    }
}
