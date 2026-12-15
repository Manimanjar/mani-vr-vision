package com.manivr.vision.cinema

import android.content.Context
import android.net.Uri
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class AirStreamFile(
    val file: File,
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long
) {
    val uri: Uri get() = Uri.fromFile(file)
}

data class AirStreamUploadStatus(
    val active: Boolean = false,
    val fileName: String = "",
    val bytesReceived: Long = 0L,
    val totalBytes: Long = 0L
) {
    val progressPercent: Int
        get() = if (totalBytes > 0L) ((bytesReceived * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
}

/**
 * Lightweight pure-Kotlin ServerSocket HTTP server for Wi-Fi Air-Stream:
 * push LAN/HTTP URLs from PC/phone browser or upload movies with live progress.
 */
class WifiMediaServer(
    private val context: Context,
    private val port: Int = DEFAULT_PORT
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var clientExecutor: ExecutorService? = null

    @Volatile
    var uploadStatus: AirStreamUploadStatus = AirStreamUploadStatus()
        private set

    var onUrlPushed: ((String) -> Unit)? = null
    var onPlayFileRequested: ((AirStreamFile) -> Unit)? = null
    var onLibraryChanged: (() -> Unit)? = null
    var onUploadProgress: ((AirStreamUploadStatus) -> Unit)? = null

    val isRunning: Boolean
        get() = running.get()

    val airStreamDir: File by lazy {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
        File(base, "airstream").apply { if (!exists()) mkdirs() }
    }

    fun getServerUrl(): String? {
        val ip = getDeviceWifiIp() ?: return null
        return "http://$ip:$port"
    }

    fun getDeviceWifiIp(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            var fallbackSiteLocal: String? = null
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress ?: continue
                        if (name.contains("wlan") || name.contains("wifi") || name.contains("ap")) {
                            return host
                        }
                        if (addr.isSiteLocalAddress && fallbackSiteLocal == null) {
                            fallbackSiteLocal = host
                        }
                    }
                }
            }
            fallbackSiteLocal
        } catch (_: Exception) {
            null
        }
    }

    fun start(): Boolean {
        if (running.get()) return true
        return try {
            val ss = ServerSocket(port).apply { reuseAddress = true }
            serverSocket = ss
            running.set(true)
            clientExecutor = Executors.newCachedThreadPool()
            acceptThread = Thread({
                while (running.get()) {
                    try {
                        val socket = ss.accept()
                        clientExecutor?.execute { handleClient(socket) }
                    } catch (_: Exception) {
                        if (!running.get()) break
                    }
                }
            }, "WifiMediaServerAccept").apply {
                isDaemon = true
                start()
            }
            true
        } catch (_: Exception) {
            stop()
            false
        }
    }

    fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
        clientExecutor?.shutdownNow()
        clientExecutor = null
    }

    fun listAirStreamFiles(): List<AirStreamFile> {
        val files = airStreamDir.listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
        return files.sortedByDescending { it.lastModified() }
            .map { AirStreamFile(it, it.name, it.length(), it.lastModified()) }
    }

    fun deleteAirStreamFile(name: String): Boolean {
        val safe = sanitizeFileName(name)
        val f = File(airStreamDir, safe)
        val deleted = f.exists() && f.delete()
        if (deleted) onLibraryChanged?.invoke()
        return deleted
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            try {
                sock.soTimeout = 30_000
                val input = BufferedInputStream(sock.getInputStream(), 65536)
                val out = sock.getOutputStream()

                val requestLine = readLineCrlf(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val rawPath = parts[1]
                val path = rawPath.substringBefore('?')

                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLineCrlf(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val k = line.substring(0, colon).trim().lowercase()
                        val v = line.substring(colon + 1).trim()
                        headers[k] = v
                    }
                }

                when {
                    method == "GET" && path == "/" -> {
                        sendResponse(out, 200, "text/html; charset=utf-8", buildWebUiHtml().toByteArray(Charsets.UTF_8))
                    }
                    method == "GET" && path == "/api/files" -> {
                        val arr = JSONArray()
                        for (item in listAirStreamFiles()) {
                            arr.put(JSONObject().apply {
                                put("name", item.name)
                                put("sizeBytes", item.sizeBytes)
                                put("lastModified", item.lastModifiedMs)
                            })
                        }
                        sendResponse(out, 200, "application/json; charset=utf-8", arr.toString().toByteArray(Charsets.UTF_8))
                    }
                    method == "POST" && path == "/api/push-url" -> {
                        val bodyBytes = readFixedBody(input, headers["content-length"]?.toLongOrNull() ?: 0L, maxBytes = 64 * 1024)
                        val body = bodyBytes.toString(Charsets.UTF_8).trim()
                        val url = extractUrlPayload(body)
                        if (url.isNotBlank()) {
                            onUrlPushed?.invoke(url)
                            sendJsonStatus(out, 200, true, "Playing in VR: $url")
                        } else {
                            sendJsonStatus(out, 400, false, "Missing URL")
                        }
                    }
                    method == "POST" && path == "/api/play" -> {
                        val body = readFixedBody(input, headers["content-length"]?.toLongOrNull() ?: 0L, maxBytes = 16 * 1024)
                            .toString(Charsets.UTF_8)
                        val name = extractJsonOrQueryField(body, "name")
                        val match = listAirStreamFiles().firstOrNull { it.name == name }
                        if (match != null) {
                            onPlayFileRequested?.invoke(match)
                            sendJsonStatus(out, 200, true, "Playing ${match.name}")
                        } else {
                            sendJsonStatus(out, 404, false, "File not found")
                        }
                    }
                    method == "POST" && path == "/api/delete" -> {
                        val body = readFixedBody(input, headers["content-length"]?.toLongOrNull() ?: 0L, maxBytes = 16 * 1024)
                            .toString(Charsets.UTF_8)
                        val name = extractJsonOrQueryField(body, "name")
                        if (deleteAirStreamFile(name)) {
                            sendJsonStatus(out, 200, true, "Deleted $name")
                        } else {
                            sendJsonStatus(out, 404, false, "File not found")
                        }
                    }
                    method == "POST" && path == "/api/upload" -> {
                        handleUpload(input, out, headers)
                    }
                    method == "GET" && path.startsWith("/media/") -> {
                        val encodedName = path.removePrefix("/media/")
                        val decodedName = runCatching { URLDecoder.decode(encodedName, "UTF-8") }.getOrDefault(encodedName)
                        val file = File(airStreamDir, sanitizeFileName(decodedName))
                        if (!file.exists() || !file.isFile) {
                            sendJsonStatus(out, 404, false, "Not found")
                        } else {
                            serveMediaFile(out, file, headers["range"])
                        }
                    }
                    else -> {
                        sendJsonStatus(out, 404, false, "Not found")
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun handleUpload(
        input: BufferedInputStream,
        out: OutputStream,
        headers: Map<String, String>
    ) {
        val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L
        val contentType = headers["content-type"].orEmpty()
        if (contentLength <= 0L) {
            sendJsonStatus(out, 411, false, "Content-Length required")
            return
        }

        val rawNameHeader = headers["x-file-name"]
        if (!rawNameHeader.isNullOrBlank()) {
            val decoded = runCatching { URLDecoder.decode(rawNameHeader, "UTF-8") }.getOrDefault(rawNameHeader)
            val destFile = uniqueTargetFile(sanitizeFileName(decoded))
            streamExactBytesToFile(input, destFile, contentLength)
            onLibraryChanged?.invoke()
            sendJsonStatus(out, 200, true, "Uploaded ${destFile.name}")
            return
        }

        // Fallback for multipart/form-data (e.g. curl -F or standard HTML form)
        val boundaryMatch = Regex("boundary=([^;\\s]+)").find(contentType)
        if (boundaryMatch == null) {
            val destFile = uniqueTargetFile("airstream_${System.currentTimeMillis()}.mp4")
            streamExactBytesToFile(input, destFile, contentLength)
            onLibraryChanged?.invoke()
            sendJsonStatus(out, 200, true, "Uploaded ${destFile.name}")
            return
        }

        val boundary = boundaryMatch.groupValues[1].trim('"')
        val savedName = streamMultipartFile(input, contentLength, boundary)
        if (savedName != null) {
            onLibraryChanged?.invoke()
            sendJsonStatus(out, 200, true, "Uploaded $savedName")
        } else {
            sendJsonStatus(out, 400, false, "Invalid multipart upload")
        }
    }

    private fun streamExactBytesToFile(input: InputStream, destFile: File, totalBytes: Long) {
        val buf = ByteArray(65536)
        var received = 0L
        var lastReportMs = 0L
        updateUploadProgress(AirStreamUploadStatus(true, destFile.name, 0L, totalBytes))
        try {
            FileOutputStream(destFile).use { fos ->
                while (received < totalBytes) {
                    val toRead = minOf(buf.size.toLong(), totalBytes - received).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n <= 0) break
                    fos.write(buf, 0, n)
                    received += n
                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 200L) {
                        lastReportMs = now
                        updateUploadProgress(AirStreamUploadStatus(true, destFile.name, received, totalBytes))
                    }
                }
            }
        } finally {
            updateUploadProgress(AirStreamUploadStatus(false, destFile.name, received, totalBytes))
        }
    }

    private fun streamMultipartFile(input: BufferedInputStream, totalBytes: Long, boundary: String): String? {
        // Read initial part headers up to \r\n\r\n
        val partHeaderBuf = ByteArrayOutputStream()
        var consumed = 0L
        var prev3 = 0
        var prev2 = 0
        var prev1 = 0
        while (consumed < totalBytes && consumed < 16384L) {
            val b = input.read()
            if (b < 0) break
            consumed++
            partHeaderBuf.write(b)
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                break
            }
            prev3 = prev2; prev2 = prev1; prev1 = b
        }
        val partHeaderStr = partHeaderBuf.toString(Charsets.UTF_8.name())
        val fnMatch = Regex("filename=\"([^\"]+)\"").find(partHeaderStr)
        val fileName = sanitizeFileName(fnMatch?.groupValues?.getOrNull(1) ?: "upload_${System.currentTimeMillis()}.mp4")
        val destFile = uniqueTargetFile(fileName)

        val endMarker = "\r\n--$boundary".toByteArray(Charsets.ISO_8859_1)
        val remainingApprox = (totalBytes - consumed).coerceAtLeast(0L)
        updateUploadProgress(AirStreamUploadStatus(true, destFile.name, 0L, remainingApprox))

        val buf = ByteArray(65536)
        val tail = ByteArray(endMarker.size)
        var tailLen = 0
        var written = 0L
        var lastReportMs = 0L

        try {
            FileOutputStream(destFile).use { fos ->
                while (consumed < totalBytes) {
                    val toRead = minOf(buf.size.toLong(), totalBytes - consumed).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n <= 0) break
                    consumed += n

                    val combined = ByteArray(tailLen + n)
                    System.arraycopy(tail, 0, combined, 0, tailLen)
                    System.arraycopy(buf, 0, combined, tailLen, n)

                    val markerIdx = indexOfBytes(combined, endMarker)
                    if (markerIdx >= 0) {
                        if (markerIdx > 0) {
                            fos.write(combined, 0, markerIdx)
                            written += markerIdx
                        }
                        // Drain any trailing bytes of this request
                        while (consumed < totalBytes) {
                            val skipped = input.skip(totalBytes - consumed)
                            if (skipped <= 0) break
                            consumed += skipped
                        }
                        break
                    } else {
                        val safeWrite = (combined.size - endMarker.size).coerceAtLeast(0)
                        if (safeWrite > 0) {
                            fos.write(combined, 0, safeWrite)
                            written += safeWrite
                        }
                        tailLen = combined.size - safeWrite
                        System.arraycopy(combined, safeWrite, tail, 0, tailLen)
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 200L) {
                        lastReportMs = now
                        updateUploadProgress(AirStreamUploadStatus(true, destFile.name, written, remainingApprox))
                    }
                }
            }
        } finally {
            updateUploadProgress(AirStreamUploadStatus(false, destFile.name, written, written))
        }
        return destFile.name
    }

    private fun serveMediaFile(out: OutputStream, file: File, rangeHeader: String?) {
        val total = file.length()
        val mime = guessMime(file.name)
        var start = 0L
        var end = total - 1L
        var isPartial = false

        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            val spec = rangeHeader.removePrefix("bytes=").substringBefore(',')
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val sPart = spec.substring(0, dash).trim()
                val ePart = spec.substring(dash + 1).trim()
                if (sPart.isNotEmpty()) start = sPart.toLongOrNull()?.coerceIn(0L, total - 1L) ?: 0L
                if (ePart.isNotEmpty()) end = ePart.toLongOrNull()?.coerceIn(start, total - 1L) ?: (total - 1L)
                isPartial = true
            }
        }

        val length = (end - start + 1L).coerceAtLeast(0L)
        val statusLine = if (isPartial) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"
        val headers = buildString {
            append(statusLine).append("\r\n")
            append("Content-Type: ").append(mime).append("\r\n")
            append("Content-Length: ").append(length).append("\r\n")
            append("Accept-Ranges: bytes\r\n")
            if (isPartial) {
                append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(total).append("\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(Charsets.US_ASCII))
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(start)
            val buf = ByteArray(65536)
            var rem = length
            while (rem > 0) {
                val n = raf.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                if (n <= 0) break
                out.write(buf, 0, n)
                rem -= n
            }
        }
        out.flush()
    }

    private fun updateUploadProgress(status: AirStreamUploadStatus) {
        uploadStatus = status
        onUploadProgress?.invoke(status)
    }

    private fun uniqueTargetFile(name: String): File {
        val base = name.substringBeforeLast('.', name)
        val ext = if ('.' in name) "." + name.substringAfterLast('.') else ""
        var candidate = File(airStreamDir, name)
        var idx = 1
        while (candidate.exists()) {
            candidate = File(airStreamDir, "${base}_$idx$ext")
            idx++
        }
        return candidate
    }

    private fun sanitizeFileName(raw: String): String {
        val baseName = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^a-zA-Z0-9._\\-() ]"), "_")
            .trim()
        return if (baseName.isEmpty() || baseName == "." || baseName == "..") {
            "movie_${System.currentTimeMillis()}.mp4"
        } else baseName
    }

    private fun guessMime(name: String): String {
        val low = name.lowercase()
        return when {
            low.endsWith(".mp4") || low.endsWith(".m4v") -> "video/mp4"
            low.endsWith(".mkv") -> "video/x-matroska"
            low.endsWith(".webm") -> "video/webm"
            low.endsWith(".mov") -> "video/quicktime"
            low.endsWith(".avi") -> "video/x-msvideo"
            else -> "application/octet-stream"
        }
    }

    private fun readLineCrlf(input: InputStream): String? {
        val baos = ByteArrayOutputStream()
        var any = false
        while (true) {
            val b = input.read()
            if (b == -1) break
            any = true
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
        }
        return if (!any) null else baos.toString(Charsets.UTF_8.name())
    }

    private fun readFixedBody(input: InputStream, length: Long, maxBytes: Int): ByteArray {
        val toRead = length.coerceIn(0L, maxBytes.toLong()).toInt()
        val out = ByteArray(toRead)
        var off = 0
        while (off < toRead) {
            val n = input.read(out, off, toRead - off)
            if (n <= 0) break
            off += n
        }
        return if (off == toRead) out else out.copyOf(off)
    }

    private fun extractUrlPayload(body: String): String {
        if (body.startsWith("{")) {
            return runCatching { JSONObject(body).optString("url", "") }.getOrDefault("").trim()
        }
        if (body.startsWith("url=")) {
            return runCatching { URLDecoder.decode(body.removePrefix("url="), "UTF-8") }.getOrDefault("").trim()
        }
        return body
    }

    private fun extractJsonOrQueryField(body: String, key: String): String {
        if (body.startsWith("{")) {
            return runCatching { JSONObject(body).optString(key, "") }.getOrDefault("")
        }
        return body.trim()
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun sendJsonStatus(out: OutputStream, code: Int, ok: Boolean, message: String) {
        val json = JSONObject().apply {
            put("ok", ok)
            put("message", message)
        }.toString().toByteArray(Charsets.UTF_8)
        sendResponse(out, code, "application/json; charset=utf-8", json)
    }

    private fun sendResponse(out: OutputStream, code: Int, contentType: String, body: ByteArray) {
        val statusText = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            404 -> "Not Found"
            411 -> "Length Required"
            else -> "Error"
        }
        val header = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(statusText).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    private fun buildWebUiHtml(): String = """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1"/>
<title>Mani VR Vision — Wi-Fi Air-Stream</title>
<style>
  body{font-family:-apple-system,BlinkMacSystemFont,Segoe UI,Roboto,sans-serif;background:#0a0e18;color:#e8f0ff;margin:0;padding:24px;}
  .wrap{max-width:720px;margin:0 auto;}
  h1{color:#5ee0ff;margin:0 0 6px;font-size:24px;}
  .sub{color:#8da2c6;margin:0 0 22px;font-size:14px;}
  .card{background:#12192b;border:1px solid #26395c;border-radius:14px;padding:18px;margin-bottom:18px;}
  h2{margin:0 0 12px;font-size:16px;color:#bfe6ff;}
  input[type=text],input[type=file]{width:100%;box-sizing:border-box;padding:12px;border-radius:10px;border:1px solid #304770;background:#0d1322;color:#fff;font-size:14px;margin-bottom:10px;}
  button{background:#1d78d8;color:#fff;border:0;border-radius:10px;padding:11px 18px;font-weight:600;font-size:14px;cursor:pointer;}
  button.sec{background:#26324c;margin-left:6px;}
  button.del{background:#9b2838;margin-left:6px;}
  .prog{height:12px;background:#0d1322;border-radius:8px;overflow:hidden;margin-top:10px;display:none;}
  .bar{height:100%;width:0%;background:linear-gradient(90deg,#259bff,#5ee0ff);transition:width .1s;}
  .status{margin-top:8px;font-size:13px;color:#7de6ff;}
  .file-row{display:flex;align-items:center;justify-content:space-between;padding:10px 0;border-bottom:1px solid #1e2a45;gap:10px;}
  .file-name{word-break:break-all;font-size:14px;}
  .file-meta{color:#8da2c6;font-size:12px;}
</style>
</head>
<body>
<div class="wrap">
  <h1>Mani VR Vision • Wi-Fi Air-Stream</h1>
  <p class="sub">Push local LAN/Jellyfin/Plex video URLs or upload movies wirelessly straight into your VR headset.</p>

  <div class="card">
    <h2>1. Push Video / Stream URL to VR</h2>
    <input id="urlInput" type="text" placeholder="http://192.168.1.50:8096/... or .mp4 / .mkv / .m3u8"/>
    <button onclick="pushUrl()">Play on Headset</button>
    <div id="urlStatus" class="status"></div>
  </div>

  <div class="card">
    <h2>2. Upload Movie to Headset Library</h2>
    <input id="fileInput" type="file" accept="video/*,.mkv,.mp4,.webm,.mov,.avi,.srt,.vtt"/>
    <button onclick="uploadFile()">Upload Movie</button>
    <div id="progWrap" class="prog"><div id="progBar" class="bar"></div></div>
    <div id="uploadStatus" class="status"></div>
  </div>

  <div class="card">
    <h2>3. Air-Stream Library</h2>
    <div id="filesList">Loading...</div>
  </div>
</div>
<script>
function fmtBytes(b){if(b<1024)return b+' B';if(b<1048576)return (b/1024).toFixed(1)+' KB';if(b<1073741824)return (b/1048576).toFixed(1)+' MB';return (b/1073741824).toFixed(2)+' GB';}
async function pushUrl(){
  const u=document.getElementById('urlInput').value.trim();
  if(!u)return;
  const r=await fetch('/api/push-url',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({url:u})});
  const j=await r.json();
  document.getElementById('urlStatus').textContent=j.message||'Sent';
}
function uploadFile(){
  const f=document.getElementById('fileInput').files[0];
  if(!f){alert('Choose a video file first');return;}
  const pw=document.getElementById('progWrap'),pb=document.getElementById('progBar'),st=document.getElementById('uploadStatus');
  pw.style.display='block'; pb.style.width='0%'; st.textContent='Uploading '+f.name+'...';
  const xhr=new XMLHttpRequest();
  xhr.open('POST','/api/upload',true);
  xhr.setRequestHeader('X-File-Name',encodeURIComponent(f.name));
  xhr.upload.onprogress=e=>{
    if(e.lengthComputable){
      const pct=Math.round((e.loaded/e.total)*100);
      pb.style.width=pct+'%';
      st.textContent=pct+'% ('+fmtBytes(e.loaded)+' / '+fmtBytes(e.total)+')';
    }
  };
  xhr.onload=()=>{
    try{const j=JSON.parse(xhr.responseText); st.textContent=j.message||'Uploaded';}catch(_){st.textContent='Upload finished';}
    refreshFiles();
  };
  xhr.onerror=()=>{st.textContent='Upload failed';};
  xhr.send(f);
}
async function playFile(name){
  await fetch('/api/play',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({name})});
}
async function delFile(name){
  await fetch('/api/delete',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({name})});
  refreshFiles();
}
async function refreshFiles(){
  const r=await fetch('/api/files');
  const arr=await r.json();
  const box=document.getElementById('filesList');
  if(!arr.length){box.innerHTML='<div class="file-meta">No uploaded movies yet.</div>';return;}
  box.innerHTML=arr.map(f=>'<div class="file-row"><div><div class="file-name">'+f.name+'</div><div class="file-meta">'+fmtBytes(f.sizeBytes)+'</div></div><div><button onclick="playFile('+JSON.stringify(f.name)+')">Play VR</button><button class="del" onclick="delFile('+JSON.stringify(f.name)+')">Delete</button></div></div>').join('');
}
refreshFiles();
</script>
</body>
</html>"""

    companion object {
        const val DEFAULT_PORT = 8765
    }
}
