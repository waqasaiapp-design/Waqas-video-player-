package com.example.share

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder

/**
 * Lightweight local offline HTTP server for Cross-Platform sharing:
 * - Android to iPhone (Safari on the same Wi-Fi / Hotspot)
 * - Android to PC (Windows / macOS / Linux browser)
 * - Strictly offline on local subnet, protected by one-time access token.
 * - Never uploads files to any cloud server.
 */
class CrossPlatformWebServer(
    private val context: Context,
    private val localIpProvider: () -> String
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var job: Job? = null

    @Volatile
    private var sharedFiles: List<ShareableFile> = emptyList()

    @Volatile
    private var accessToken: String = ShareCrypto.generateShortId()

    private val _state = MutableStateFlow(WebShareState())
    val state: StateFlow<WebShareState> = _state.asStateFlow()

    fun start(files: List<ShareableFile>) {
        stop()
        sharedFiles = files
        accessToken = ShareCrypto.generateShortId()
        job = scope.launch {
            runCatching {
                val ss = ServerSocket(0)
                ss.reuseAddress = true
                serverSocket = ss
                val ip = localIpProvider()
                val url = "http://$ip:${ss.localPort}/?t=$accessToken"
                _state.value = WebShareState(
                    isRunning = true,
                    url = url,
                    accessToken = accessToken,
                    sharedFileCount = files.size
                )
                while (!ss.isClosed) {
                    val client = runCatching { ss.accept() }.getOrNull() ?: break
                    launch { handleClient(client) }
                }
            }.onFailure {
                _state.value = WebShareState(isRunning = false)
            }
        }
    }

    fun updateFiles(files: List<ShareableFile>) {
        sharedFiles = files
        _state.value = _state.value.copy(sharedFileCount = files.size)
    }

    fun stop() {
        job?.cancel()
        runCatching { serverSocket?.close() }
        serverSocket = null
        _state.value = WebShareState(isRunning = false)
    }

    private suspend fun handleClient(socket: Socket) = withContext(Dispatchers.IO) {
        socket.use { s ->
            s.soTimeout = 20_000
            val reader = BufferedReader(InputStreamReader(BufferedInputStream(s.getInputStream())))
            val out = BufferedOutputStream(s.getOutputStream())
            val requestLine = reader.readLine() ?: return@withContext
            val parts = requestLine.split(" ")
            if (parts.size < 2) return@withContext
            val fullPath = parts[1]

            // Drain headers
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }

            // Verify one-time token in query string
            if (!fullPath.contains("t=$accessToken")) {
                val body = "Unauthorized — scan the latest QR code in Waqas Video Player.".toByteArray(Charsets.UTF_8)
                writeResponse(out, "403 Forbidden", "text/plain; charset=utf-8", body)
                return@withContext
            }

            if (fullPath.startsWith("/download/")) {
                val idxStr = fullPath.substringAfter("/download/").substringBefore("?")
                val idx = idxStr.toIntOrNull()
                val file = idx?.let { sharedFiles.getOrNull(it) }
                if (file == null) {
                    writeResponse(out, "404 Not Found", "text/plain", "File not found".toByteArray())
                    return@withContext
                }
                val encoded = URLEncoder.encode(file.name, "UTF-8").replace("+", "%20")
                val headers = buildString {
                    append("HTTP/1.1 200 OK\r\n")
                    append("Content-Type: ${file.mimeType.ifBlank { "application/octet-stream" }}\r\n")
                    append("Content-Disposition: attachment; filename=\"${ShareCrypto.sanitizeFileName(file.name)}\"; filename*=UTF-8''$encoded\r\n")
                    if (file.sizeBytes > 0L) append("Content-Length: ${file.sizeBytes}\r\n")
                    append("Connection: close\r\n\r\n")
                }
                out.write(headers.toByteArray(Charsets.UTF_8))
                context.contentResolver.openInputStream(file.uri)?.use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                    }
                }
                out.flush()
                return@withContext
            }

            // Render clean local download portal HTML
            val html = buildHtmlPage()
            writeResponse(out, "200 OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
        }
    }

    private fun writeResponse(out: BufferedOutputStream, status: String, contentType: String, body: ByteArray) {
        val header = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.UTF_8))
        out.write(body)
        out.flush()
    }

    private fun buildHtmlPage(): String {
        val itemsHtml = if (sharedFiles.isEmpty()) {
            "<p style='color:#94a3b8;'>No files selected yet. Select files inside WAQAS VIDEO PLAYER &rarr; Share &rarr; Send.</p>"
        } else {
            sharedFiles.mapIndexed { i, f ->
                val safeName = f.name
                    .replace("&", "&amp;")
                    .replace("<", "&lt;")
                    .replace(">", "&gt;")
                    .replace("\"", "&quot;")
                """
                <div class="item">
                  <div>
                    <div class="name">$safeName</div>
                    <div class="meta">${f.category.name} &middot; ${formatTransferSize(f.sizeBytes)}</div>
                  </div>
                  <a class="btn" href="/download/$i?t=$accessToken">Download</a>
                </div>
                """.trimIndent()
            }.joinToString("\n")
        }
        return """
            <!doctype html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1" />
              <title>WAQAS SHARE — Offline Transfer</title>
              <style>
                body{margin:0;padding:20px;background:#0b1220;color:#f8fafc;font-family:-apple-system,Segoe UI,Roboto,sans-serif;}
                .card{max-width:640px;margin:0 auto;background:#131c2e;border-radius:18px;padding:20px;border:1px solid #23324d;}
                h1{margin:0 0 4px;font-size:20px;color:#38bdf8;}
                .sub{font-size:12px;color:#94a3b8;margin-bottom:18px;}
                .item{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:12px 0;border-bottom:1px solid #1e293b;}
                .name{font-size:14px;font-weight:600;word-break:break-word;}
                .meta{font-size:12px;color:#94a3b8;margin-top:2px;}
                .btn{background:#0284c7;color:#fff;text-decoration:none;padding:8px 14px;border-radius:10px;font-size:13px;font-weight:600;white-space:nowrap;}
              </style>
            </head>
            <body>
              <div class="card">
                <h1>WAQAS VIDEO PLAYER</h1>
                <div class="sub">Offline Local Wi-Fi Transfer &middot; WAQAS POS SOFTWARE &middot; Token-Protected</div>
                $itemsHtml
              </div>
            </body>
            </html>
        """.trimIndent()
    }
}
