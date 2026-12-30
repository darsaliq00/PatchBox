/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.domain.share

import android.util.Log
import app.morphe.manager.util.LOG_TAG
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder

data class WifiShareState(
    val running: Boolean = false,
    val url: String? = null,
    val fileName: String? = null,
    val sizeBytes: Long = 0L,
    val downloadsServed: Int = 0,
    val error: String? = null
)

/**
 * Tiny single-file embedded HTTP server for sharing an exported `.apk`, `.apks`, or `.patchbox`
 * backup over local Wi-Fi. Pair with a QR code so another phone scans and downloads directly.
 */
class LocalWifiShareServer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var activeFile: File? = null
    private var activeTempCleanup: Boolean = false

    private val _state = MutableStateFlow(WifiShareState())
    val state: StateFlow<WifiShareState> = _state.asStateFlow()

    fun start(file: File, displayName: String = file.name, deleteOnStop: Boolean = false) {
        stop()
        if (!file.exists() || file.length() == 0L) {
            _state.value = WifiShareState(error = "File does not exist or is empty")
            return
        }
        val lanIp = findLanIpv4()
        if (lanIp == null) {
            _state.value = WifiShareState(error = "Connect to Wi-Fi or hotspot to share on local network")
            return
        }
        runCatching {
            val socket = ServerSocket(0)
            serverSocket = socket
            activeFile = file
            activeTempCleanup = deleteOnStop
            val encodedName = URLEncoder.encode(displayName, "UTF-8").replace("+", "%20")
            val shareUrl = "http://$lanIp:${socket.localPort}/$encodedName"
            _state.value = WifiShareState(
                running = true,
                url = shareUrl,
                fileName = displayName,
                sizeBytes = file.length(),
                downloadsServed = 0
            )
            acceptJob = scope.launch {
                while (isActive && !socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    launch { handleClient(client, file, displayName) }
                }
            }
        }.onFailure { err ->
            Log.w(LOG_TAG, "Failed to start Wi-Fi share server", err)
            _state.value = WifiShareState(error = err.message ?: "Could not start local server")
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        if (activeTempCleanup) {
            activeFile?.delete()
        }
        activeFile = null
        activeTempCleanup = false
        _state.value = WifiShareState()
    }

    private fun handleClient(client: Socket, file: File, displayName: String) {
        client.use { sock ->
            sock.soTimeout = 30_000
            val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(' ')
            val method = parts.getOrNull(0).orEmpty().uppercase()
            // Drain request headers
            while (true) {
                val line = reader.readLine()
                if (line.isNullOrEmpty()) break
            }

            val out = sock.getOutputStream()
            if (method != "GET" && method != "HEAD") {
                val body = "Method Not Allowed".toByteArray()
                val hdr = "HTTP/1.1 405 Method Not Allowed\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                out.write(hdr.toByteArray())
                out.write(body)
                out.flush()
                return
            }

            val safeName = displayName.replace("\"", "").replace("\r", "").replace("\n", "")
            val mime = when {
                safeName.endsWith(".apk", true) -> "application/vnd.android.package-archive"
                safeName.endsWith(".apks", true) || safeName.endsWith(".xapk", true) -> "application/zip"
                else -> "application/octet-stream"
            }
            val length = file.length()
            val header = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: $mime\r\n")
                append("Content-Length: $length\r\n")
                append("Content-Disposition: attachment; filename=\"$safeName\"\r\n")
                append("Cache-Control: no-store\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(header.toByteArray())
            if (method == "GET") {
                file.inputStream().use { input ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val r = input.read(buf)
                        if (r == -1) break
                        out.write(buf, 0, r)
                    }
                }
                val current = _state.value
                _state.value = current.copy(downloadsServed = current.downloadsServed + 1)
            }
            out.flush()
        }
    }

    private fun findLanIpv4(): String? = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
        val candidates = mutableListOf<String>()
        for (iface in interfaces) {
            if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
            for (addr in iface.inetAddresses) {
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    val host = addr.hostAddress ?: continue
                    if (iface.name.startsWith("wlan") || iface.name.startsWith("ap") || host.startsWith("192.168.")) {
                        return@runCatching host
                    }
                    candidates += host
                }
            }
        }
        candidates.firstOrNull()
    }.getOrNull()
}
