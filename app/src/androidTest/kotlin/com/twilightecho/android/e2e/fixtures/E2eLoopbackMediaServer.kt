package com.twilightecho.android.e2e.fixtures

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * In-process loopback HTTP/1.1 media server on `127.0.0.1:<port>` supporting:
 * - WebDAV (`OPTIONS`, `PROPFIND`, `HEAD`, `GET` Range + ETag)
 * - Subsonic / OpenSubsonic (`/rest/ping.view`, `getAlbumList2.view`, `getAlbum.view`,
 *   `search3.view`, `stream.view`, `getCoverArt.view`, `getLyrics.view`, `getLyricsBySongId.view`)
 * - Jellyfin (`/System/Info/Public`, `/Users/AuthenticateByName`, `/Users/{uid}/Items`,
 *   `/Audio/{id}/stream`, `/Items/{id}/Images/Primary`)
 *
 * Includes protocol-aware auth, RFC 9110 Range handling (including 0-byte, suffix, and 416),
 * deterministic fault injection, and tracked socket/thread lifecycle shutdown.
 */
class E2eLoopbackMediaServer : Closeable {

    data class MediaItem(
        val id: String,
        val fileName: String,
        val title: String,
        val artist: String,
        val album: String,
        val durationSec: Int,
        val bytes: ByteArray,
        val mimeType: String,
        val coverBytes: ByteArray? = null,
        val lyrics: String? = null
    )

    data class LoggedRequest(
        val method: String,
        val path: String,
        val query: String,
        val headers: Map<String, String>,
        val timestampMs: Long
    )

    private val serverSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val running = AtomicBoolean(true)
    private val items = ConcurrentHashMap<String, MediaItem>()
    private val extraLyrics = ConcurrentHashMap<String, String>()
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val workerExecutor = Executors.newCachedThreadPool { r ->
        Thread(r, "E2eLoopbackMediaServer-Worker").apply { isDaemon = true }
    }

    val port: Int get() = serverSocket.localPort
    val baseUrl: String get() = "http://127.0.0.1:$port"

    val recordedRequests = CopyOnWriteArrayList<LoggedRequest>()
    val forcedAuthFailure = AtomicBoolean(false)
    val forcedSearchErrorCode = AtomicInteger(0)
    val stallAfterBytes = AtomicInteger(-1)
    val etagVersion = AtomicInteger(1)

    @Volatile var expectedUser: String? = null
    @Volatile var expectedPassword: String? = null

    private val acceptThread = thread(isDaemon = true, name = "E2eLoopbackMediaServer-$port") {
        while (running.get()) {
            try {
                val client = serverSocket.accept()
                activeSockets.add(client)
                try {
                    workerExecutor.execute {
                        try {
                            handleClient(client)
                        } finally {
                            activeSockets.remove(client)
                            runCatching { client.close() }
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    activeSockets.remove(client)
                    runCatching { client.close() }
                }
            } catch (_: Throwable) {
                if (!running.get()) break
            }
        }
    }

    fun registerMedia(item: MediaItem) {
        items[item.id] = item
        item.lyrics?.let { extraLyrics[item.id] = it }
    }

    fun registerLyrics(songId: String, lyrics: String) {
        extraLyrics[songId] = lyrics
    }

    fun clearRequests() {
        recordedRequests.clear()
    }

    fun streamRequestCount(): Int = recordedRequests.count {
        it.path.contains("/stream") || it.path.startsWith("/files/") || it.path.contains("/Audio/")
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.use { s ->
                s.soTimeout = 10_000
                val input = BufferedInputStream(s.getInputStream())
                val output = s.getOutputStream()
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val rawTarget = parts[1]
                val qIdx = rawTarget.indexOf('?')
                val path = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
                val query = if (qIdx >= 0) rawTarget.substring(qIdx + 1) else ""

                val headers = LinkedHashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase()] =
                            line.substring(colon + 1).trim()
                    }
                }
                val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                val requestBody = if (contentLength > 0) readExact(input, contentLength) else ByteArray(0)

                recordedRequests.add(LoggedRequest(method, path, query, headers, System.currentTimeMillis()))

                if (forcedAuthFailure.get() || !checkAuth(path, headers, query, requestBody)) {
                    if (path.startsWith("/rest/")) {
                        sendJson(
                            output,
                            401,
                            """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":40,"message":"Wrong username or password"}}}"""
                        )
                    } else {
                        sendResponse(
                            output, 401, "Unauthorized", "text/plain",
                            "Authentication failed".toByteArray(),
                            extraHeaders = mapOf("WWW-Authenticate" to "Basic realm=\"TwilightE2E\"")
                        )
                    }
                    return
                }

                when {
                    // WebDAV
                    method == "OPTIONS" -> sendResponse(
                        output, 200, "OK", "text/plain", ByteArray(0),
                        mapOf("DAV" to "1, 2", "Allow" to "OPTIONS, GET, HEAD, PROPFIND")
                    )
                    method == "PROPFIND" -> handleWebDavPropfind(output, path)
                    path.startsWith("/files/") -> handleWebDavFile(output, method, path, headers)

                    // Subsonic / OpenSubsonic
                    path == "/rest/ping.view" -> sendJson(
                        output, 200,
                        """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true}}"""
                    )
                    path == "/rest/getAlbumList2.view" -> handleSubsonicAlbumList(output)
                    path == "/rest/getAlbum.view" -> handleSubsonicAlbum(output, query)
                    path == "/rest/search3.view" -> handleSubsonicSearch(output, query)
                    path == "/rest/stream.view" -> handleSubsonicStream(output, method, query, headers)
                    path == "/rest/getCoverArt.view" -> handleSubsonicCover(output, query)
                    path == "/rest/getLyrics.view" -> handleSubsonicLyrics(output, query)
                    path == "/rest/getLyricsBySongId.view" -> handleSubsonicLyricsBySongId(output, query)

                    // Jellyfin
                    path == "/System/Info/Public" -> sendJson(
                        output, 200,
                        """{"ServerName":"TwilightE2E-Jellyfin","Version":"10.9.0","Id":"e2e-jf-1"}"""
                    )
                    path == "/Users/AuthenticateByName" -> handleJellyfinAuth(output, requestBody)
                    path.matches(Regex("^/Users/[^/]+/Items$")) -> handleJellyfinItems(output, query)
                    path.matches(Regex("^/Audio/[^/]+/stream$")) -> handleJellyfinStream(output, method, path, headers)
                    path.matches(Regex("^/Items/[^/]+/Images/Primary$")) -> handleJellyfinCover(output, path)

                    else -> sendResponse(output, 404, "Not Found", "text/plain", "Not found".toByteArray())
                }
            }
        } catch (_: SocketException) {
            // Expected on abrupt stall or close()
        }
    }

    private fun checkAuth(
        path: String,
        headers: Map<String, String>,
        query: String,
        requestBody: ByteArray
    ): Boolean {
        val user = expectedUser ?: return true
        val pass = expectedPassword ?: return true

        if (path == "/System/Info/Public" || path == "/Users/AuthenticateByName") {
            return true
        }
        if (path.startsWith("/rest/")) {
            if (checkBasicAuthHeader(headers, user, pass)) return true
            val params = LinkedHashMap<String, String>()
            params.putAll(parseQuery(query))
            val contentType = headers["content-type"].orEmpty()
            if (contentType.contains("application/x-www-form-urlencoded", ignoreCase = true) && requestBody.isNotEmpty()) {
                params.putAll(parseQuery(String(requestBody, Charsets.UTF_8)))
            }
            val u = params["u"] ?: return false
            if (u != user) return false
            val p = params["p"]
            if (p != null) {
                val decodedPass = if (p.startsWith("enc:")) decodeHexUtf8(p.removePrefix("enc:")) else p
                return decodedPass == pass
            }
            val token = params["t"] ?: return false
            val salt = params["s"] ?: return false
            val expectedToken = md5Hex(pass + salt)
            return token.equals(expectedToken, ignoreCase = true)
        }
        if (path.startsWith("/Users/") || path.startsWith("/Audio/") || path.startsWith("/Items/")) {
            val embyToken = headers["x-emby-token"] ?: headers["x-mediabrowser-token"]
            if (embyToken == "e2e-jf-token") return true
            val authHeader = headers["authorization"].orEmpty()
            if (authHeader.contains("Token=\"e2e-jf-token\"") || authHeader.contains("Token=e2e-jf-token")) {
                return true
            }
            return checkBasicAuthHeader(headers, user, pass)
        }
        return checkBasicAuthHeader(headers, user, pass)
    }

    private fun checkBasicAuthHeader(headers: Map<String, String>, user: String, pass: String): Boolean {
        val auth = headers["authorization"] ?: return false
        if (!auth.startsWith("Basic ", ignoreCase = true)) return false
        val rawBytes = runCatching { Base64.getDecoder().decode(auth.substring(6).trim()) }.getOrNull()
            ?: return false
        val decoded = String(rawBytes, Charsets.UTF_8)
        return decoded == "$user:$pass"
    }

    private fun handleWebDavPropfind(output: OutputStream, path: String) {
        val safeRootHref = escapeXml(encodeUrlPath(path.ifEmpty { "/" }))
        val xml = buildString {
            append("""<?xml version="1.0" encoding="utf-8"?>""")
            append("""<D:multistatus xmlns:D="DAV:">""")
            append("""<D:response><D:href>$safeRootHref</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>""")
            for (item in items.values) {
                val encodedHref = "/files/${encodeUrlPathSegment(item.fileName)}"
                append("""<D:response>""")
                append("""<D:href>${escapeXml(encodedHref)}</D:href>""")
                append("""<D:propstat><D:prop>""")
                append("""<D:displayname>${escapeXml(item.fileName)}</D:displayname>""")
                append("""<D:getcontentlength>${item.bytes.size}</D:getcontentlength>""")
                append("""<D:getcontenttype>${escapeXml(item.mimeType)}</D:getcontenttype>""")
                append("""<D:getetag>"v${etagVersion.get()}"</D:getetag>""")
                append("""<D:resourcetype/>""")
                append("""</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat>""")
                append("""</D:response>""")
            }
            append("""</D:multistatus>""")
        }
        sendResponse(output, 207, "Multi-Status", "application/xml; charset=utf-8", xml.toByteArray(Charsets.UTF_8))
    }

    private fun handleWebDavFile(
        output: OutputStream,
        method: String,
        path: String,
        headers: Map<String, String>
    ) {
        val fileName = decodeUrlPath(path.removePrefix("/files/"))
        val item = items.values.firstOrNull { it.fileName == fileName }
        if (item == null) {
            sendResponse(output, 404, "Not Found", "text/plain", "Missing file".toByteArray())
            return
        }
        sendMediaBytes(output, method, item.bytes, item.mimeType, headers)
    }

    private fun handleSubsonicAlbumList(output: OutputStream) {
        val albumsJson = items.values.groupBy { it.album }.entries.joinToString(",") { (album, list) ->
            val first = list.first()
            """{"id":"alb_${album.hashCode()}","name":"${escapeJson(album)}","artist":"${escapeJson(first.artist)}","songCount":${list.size},"duration":${list.sumOf { it.durationSec }}}"""
        }
        sendJson(output, 200, """{"subsonic-response":{"status":"ok","version":"1.16.1","albumList2":{"album":[$albumsJson]}}}""")
    }

    private fun handleSubsonicAlbum(output: OutputStream, query: String) {
        val params = parseQuery(query)
        val albumId = params["id"].orEmpty()
        val matching = items.values.filter { "alb_${it.album.hashCode()}" == albumId }.ifEmpty { items.values.toList() }
        val first = matching.firstOrNull()
        val songsJson = matching.joinToString(",") { songJson(it) }
        val name = escapeJson(first?.album ?: "TwilightE2E")
        sendJson(
            output,
            200,
            """{"subsonic-response":{"status":"ok","version":"1.16.1","album":{"id":"${escapeJson(albumId)}","name":"$name","song":[$songsJson]}}}"""
        )
    }

    private fun handleSubsonicSearch(output: OutputStream, query: String) {
        val errCode = forcedSearchErrorCode.get()
        if (errCode >= 400) {
            sendResponse(output, errCode, "Injected Error", "text/plain", "Fault injected".toByteArray())
            return
        }
        val params = parseQuery(query)
        val q = params["query"].orEmpty().trim()
        val matched = if (q.isEmpty()) items.values.toList() else items.values.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.artist.contains(q, ignoreCase = true) ||
                it.album.contains(q, ignoreCase = true)
        }
        val songsJson = matched.joinToString(",") { songJson(it) }
        sendJson(output, 200, """{"subsonic-response":{"status":"ok","version":"1.16.1","searchResult3":{"song":[$songsJson]}}}""")
    }

    private fun handleSubsonicStream(
        output: OutputStream,
        method: String,
        query: String,
        headers: Map<String, String>
    ) {
        val id = parseQuery(query)["id"]
        val item = id?.let { items[it] } ?: items.values.firstOrNull()
        if (item == null) {
            sendResponse(output, 404, "Not Found", "text/plain", "Missing track".toByteArray())
            return
        }
        sendMediaBytes(output, method, item.bytes, item.mimeType, headers)
    }

    private fun handleSubsonicCover(output: OutputStream, query: String) {
        val id = parseQuery(query)["id"]
        val item = id?.let { items[it] } ?: items.values.firstOrNull()
        val bytes = item?.coverBytes ?: E2eAudioBinaryGenerator.buildTestCoverPng(0x1C1C1E, 0xFA2D48)
        sendResponse(output, 200, "OK", "image/png", bytes)
    }

    private fun handleSubsonicLyrics(output: OutputStream, query: String) {
        val params = parseQuery(query)
        val artist = params["artist"].orEmpty()
        val title = params["title"].orEmpty()
        val item = items.values.firstOrNull {
            (title.isEmpty() || it.title.equals(title, ignoreCase = true)) &&
                (artist.isEmpty() || it.artist.equals(artist, ignoreCase = true))
        } ?: items.values.firstOrNull()
        val content = item?.let { it.lyrics ?: extraLyrics[it.id] }.orEmpty()
        sendJson(
            output,
            200,
            """{"subsonic-response":{"status":"ok","version":"1.16.1","lyrics":{"artist":"${escapeJson(item?.artist ?: artist)}","title":"${escapeJson(item?.title ?: title)}","value":"${escapeJson(content)}"}}}"""
        )
    }

    private fun handleSubsonicLyricsBySongId(output: OutputStream, query: String) {
        val id = parseQuery(query)["id"].orEmpty()
        val item = items[id] ?: items.values.firstOrNull()
        val content = (item?.lyrics ?: extraLyrics[id] ?: extraLyrics[item?.id.orEmpty()]).orEmpty()
        val structuredLines = content.lines()
            .filter { it.isNotBlank() }
            .joinToString(",") { line ->
                """{"start":0,"value":"${escapeJson(line)}"}"""
            }
        sendJson(
            output,
            200,
            """{"subsonic-response":{"status":"ok","version":"1.16.1","lyricsList":{"structuredLyrics":[{"displayArtist":"${escapeJson(item?.artist.orEmpty())}","displayTitle":"${escapeJson(item?.title.orEmpty())}","synced":true,"line":[$structuredLines]}]}}}"""
        )
    }

    private fun handleJellyfinAuth(output: OutputStream, body: ByteArray) {
        val text = String(body, Charsets.UTF_8)
        val pass = expectedPassword
        if (pass != null && !text.contains(pass)) {
            sendResponse(output, 401, "Unauthorized", "text/plain", "Invalid credentials".toByteArray())
            return
        }
        sendJson(output, 200, """{"AccessToken":"e2e-jf-token","User":{"Id":"jf-user-1","Name":"e2e"}}""")
    }

    private fun handleJellyfinItems(output: OutputStream, query: String) {
        val errCode = forcedSearchErrorCode.get()
        if (errCode >= 400) {
            sendResponse(output, errCode, "Injected Error", "text/plain", "Fault injected".toByteArray())
            return
        }
        val searchTerm = parseQuery(query)["SearchTerm"].orEmpty()
        val matched = if (searchTerm.isBlank()) items.values.toList() else items.values.filter {
            it.title.contains(searchTerm, ignoreCase = true) || it.album.contains(searchTerm, ignoreCase = true)
        }
        val itemsJson = matched.joinToString(",") {
            """{"Id":"${escapeJson(it.id)}","Name":"${escapeJson(it.title)}","Album":"${escapeJson(it.album)}","Artists":["${escapeJson(it.artist)}"],"RunTimeTicks":${it.durationSec * 10_000_000L},"Type":"Audio"}"""
        }
        sendJson(output, 200, """{"Items":[$itemsJson],"TotalRecordCount":${matched.size}}""")
    }

    private fun handleJellyfinStream(
        output: OutputStream,
        method: String,
        path: String,
        headers: Map<String, String>
    ) {
        val id = path.removePrefix("/Audio/").removeSuffix("/stream")
        val item = items[id] ?: items.values.firstOrNull()
        if (item == null) {
            sendResponse(output, 404, "Not Found", "text/plain", "Missing item".toByteArray())
            return
        }
        sendMediaBytes(output, method, item.bytes, item.mimeType, headers)
    }

    private fun handleJellyfinCover(output: OutputStream, path: String) {
        val id = path.removePrefix("/Items/").removeSuffix("/Images/Primary")
        val item = items[id] ?: items.values.firstOrNull()
        val bytes = item?.coverBytes ?: E2eAudioBinaryGenerator.buildTestCoverPng(0x2C2C2E, 0x4ECDC4)
        sendResponse(output, 200, "OK", "image/png", bytes)
    }

    private fun sendMediaBytes(
        output: OutputStream,
        method: String,
        bytes: ByteArray,
        mimeType: String,
        headers: Map<String, String>
    ) {
        val etag = "\"v${etagVersion.get()}\""
        val rangeHeader = headers["range"]
        val total = bytes.size
        val extra = linkedMapOf(
            "Accept-Ranges" to "bytes",
            "ETag" to etag
        )

        if (rangeHeader != null && rangeHeader.startsWith("bytes=", ignoreCase = true)) {
            if (total == 0) {
                sendResponse(
                    output, 416, "Range Not Satisfiable", "text/plain", ByteArray(0),
                    extraHeaders = extra + ("Content-Range" to "bytes */0")
                )
                return
            }
            val spec = rangeHeader.substring(6).trim().substringBefore(',').split('-')
            if (spec.size != 2) {
                sendResponse(
                    output, 416, "Range Not Satisfiable", "text/plain", ByteArray(0),
                    extraHeaders = extra + ("Content-Range" to "bytes */$total")
                )
                return
            }
            val startStr = spec[0].trim()
            val endStr = spec[1].trim()
            val start: Int
            val end: Int
            if (startStr.isEmpty() && endStr.isNotEmpty()) {
                val suffixLen = endStr.toLongOrNull()
                if (suffixLen == null || suffixLen <= 0L) {
                    sendResponse(
                        output, 416, "Range Not Satisfiable", "text/plain", ByteArray(0),
                        extraHeaders = extra + ("Content-Range" to "bytes */$total")
                    )
                    return
                }
                start = maxOf(0L, total.toLong() - suffixLen).toInt()
                end = total - 1
            } else if (startStr.isNotEmpty()) {
                val parsedStart = startStr.toLongOrNull()
                if (parsedStart == null || parsedStart < 0L || parsedStart >= total.toLong()) {
                    sendResponse(
                        output, 416, "Range Not Satisfiable", "text/plain", ByteArray(0),
                        extraHeaders = extra + ("Content-Range" to "bytes */$total")
                    )
                    return
                }
                val parsedEnd = if (endStr.isEmpty()) (total - 1).toLong() else endStr.toLongOrNull()
                if (parsedEnd == null || parsedEnd < parsedStart) {
                    sendResponse(
                        output, 416, "Range Not Satisfiable", "text/plain", ByteArray(0),
                        extraHeaders = extra + ("Content-Range" to "bytes */$total")
                    )
                    return
                }
                start = parsedStart.toInt()
                end = minOf(parsedEnd, (total - 1).toLong()).toInt()
            } else {
                sendResponse(
                    output, 416, "Range Not Satisfiable", "text/plain", ByteArray(0),
                    extraHeaders = extra + ("Content-Range" to "bytes */$total")
                )
                return
            }

            extra["Content-Range"] = "bytes $start-$end/$total"
            val slice = if (method == "HEAD") ByteArray(0) else bytes.copyOfRange(start, end + 1)
            val declaredLen = if (method == "HEAD") (end - start + 1) else slice.size
            val stall = stallAfterBytes.get()
            if (stall in 1 until slice.size && method != "HEAD") {
                val headBytes = buildHeaderBytes(206, "Partial Content", mimeType, slice.size, extra)
                output.write(headBytes)
                output.write(slice, 0, stall)
                output.flush()
                return
            }
            sendResponse(output, 206, "Partial Content", mimeType, slice, extra, declaredLength = declaredLen)
            return
        }

        if (total == 0) {
            sendResponse(output, 200, "OK", mimeType, ByteArray(0), extra, declaredLength = 0)
            return
        }
        val slice = if (method == "HEAD") ByteArray(0) else bytes
        val stall = stallAfterBytes.get()
        if (stall in 1 until slice.size && method != "HEAD") {
            val headBytes = buildHeaderBytes(200, "OK", mimeType, slice.size, extra)
            output.write(headBytes)
            output.write(slice, 0, stall)
            output.flush()
            return
        }
        sendResponse(output, 200, "OK", mimeType, slice, extra, declaredLength = total)
    }

    private fun songJson(item: MediaItem): String =
        """{"id":"${escapeJson(item.id)}","title":"${escapeJson(item.title)}","artist":"${escapeJson(item.artist)}","album":"${escapeJson(item.album)}","duration":${item.durationSec},"contentType":"${escapeJson(item.mimeType)}","suffix":"${escapeJson(item.fileName.substringAfterLast('.', ""))}","coverArt":"${escapeJson(item.id)}","size":${item.bytes.size}}"""

    private fun sendJson(output: OutputStream, status: Int, json: String) {
        val reason = if (status == 401) "Unauthorized" else "OK"
        sendResponse(output, status, reason, "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))
    }

    private fun sendResponse(
        output: OutputStream,
        status: Int,
        reason: String,
        contentType: String,
        body: ByteArray,
        extraHeaders: Map<String, String> = emptyMap(),
        declaredLength: Int = body.size
    ) {
        output.write(buildHeaderBytes(status, reason, contentType, declaredLength, extraHeaders))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private fun buildHeaderBytes(
        status: Int,
        reason: String,
        contentType: String,
        contentLength: Int,
        extraHeaders: Map<String, String>
    ): ByteArray {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $status $reason\r\n")
        sb.append("Content-Type: $contentType\r\n")
        sb.append("Content-Length: $contentLength\r\n")
        sb.append("Connection: close\r\n")
        for ((k, v) in extraHeaders) {
            sb.append("$k: $v\r\n")
        }
        sb.append("\r\n")
        return sb.toString().toByteArray(Charsets.US_ASCII)
    }

    private fun readLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream()
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
            b = input.read()
        }
        return baos.toString("UTF-8")
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(buf, read, count - read)
            if (n <= 0) break
            read += n
        }
        return buf
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else runCatching {
                URLDecoder.decode(pair.substring(0, idx), "UTF-8") to
                    URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
            }.getOrNull()
        }.toMap()
    }

    private fun encodeUrlPath(path: String): String =
        path.split('/').joinToString("/") { seg -> if (seg.isEmpty()) "" else encodeUrlPathSegment(seg) }

    private fun encodeUrlPathSegment(segment: String): String =
        URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    private fun decodeUrlPath(raw: String): String =
        runCatching { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw)

    private fun decodeHexUtf8(hex: String): String = runCatching {
        val clean = hex.trim()
        val bytes = ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        String(bytes, Charsets.UTF_8)
    }.getOrDefault("")

    private fun md5Hex(input: String): String =
        MessageDigest.getInstance("MD5")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun escapeJson(s: String): String = buildString(s.length) {
        for (ch in s) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        runCatching { serverSocket.close() }
        activeSockets.forEach { sock -> runCatching { sock.close() } }
        activeSockets.clear()
        workerExecutor.shutdownNow()
        runCatching { acceptThread.join(1000) }
        runCatching { workerExecutor.awaitTermination(1000, TimeUnit.MILLISECONDS) }
    }
}
