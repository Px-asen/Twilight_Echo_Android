package com.twilightecho.android.plugins

import kotlinx.serialization.json.*
import okhttp3.Dns
import org.junit.Assert.*
import org.junit.Test
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.Closeable
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.URLDecoder
import java.nio.file.Files
import java.util.Base64
import java.util.zip.ZipFile

class BundledPluginsTest {
    private fun assetsPluginsDir(): File {
        val candidates = listOf(
            File("src/main/assets/plugins"),
            File("plugin-host/src/main/assets/plugins")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Cannot locate plugin-host/src/main/assets/plugins from ${File(".").absolutePath}")
    }

    private fun findNodeBinary(): String {
        val candidates = listOf(
            "node",
            """C:\Program Files\nodejs\node.exe""",
            """D:\TwilightEchoDependencies\node\node.exe"""
        )
        for (candidate in candidates) {
            if (candidate == "node" || File(candidate).isFile) return candidate
        }
        error("Node binary not found for QuickJS-parity JS harness")
    }

    /**
     * Executes JS inside a QuickJS-parity V8 vm context (explicitly omitting btoa, atob, TextEncoder,
     * TextDecoder, URL, fetch, Buffer, and require) wired synchronously to Kotlin's [PluginHostApi].
     */
    private class QuickJsParityRunner(
        nodePath: String,
        private val host: PluginHostApi? = null,
        private val http: ((JsonObject) -> JsonObject)? = null
    ) : Closeable {
        private val process = ProcessBuilder(nodePath, "-e", BRIDGE_SCRIPT)
            .redirectErrorStream(false)
            .start()
        private val writer = BufferedWriter(OutputStreamWriter(process.outputStream, Charsets.UTF_8))
        private val reader = BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8))

        fun loadScript(script: String) {
            sendAndPump(buildJsonObject { put("op", "eval"); put("script", script) })
        }

        fun evalExpr(expr: String): String {
            val res = sendAndPump(buildJsonObject { put("op", "eval"); put("script", expr) })
            return res["value"]?.let { if (it is JsonPrimitive) it.content else it.toString() }.orEmpty()
        }

        fun invokePlugin(input: JsonObject): JsonElement {
            val raw = evalExpr("__TWILIGHT_PLUGIN__.invoke(" + JsonPrimitive(input.toString()).toString() + ")")
            val envelope = pluginJson.parseToJsonElement(raw).jsonObject
            assertEquals("Plugin invocation failed: $raw", JsonPrimitive(true), envelope["ok"])
            return envelope["value"] ?: JsonNull
        }

        fun invokePluginExpectError(input: JsonObject): String {
            val raw = evalExpr("__TWILIGHT_PLUGIN__.invoke(" + JsonPrimitive(input.toString()).toString() + ")")
            val envelope = pluginJson.parseToJsonElement(raw).jsonObject
            assertEquals("Expected error envelope: $raw", JsonPrimitive(false), envelope["ok"])
            return envelope.string("error")
        }

        private fun sendAndPump(cmd: JsonObject): JsonObject {
            writer.write(cmd.toString())
            writer.newLine()
            writer.flush()
            while (true) {
                val line = reader.readLine()
                    ?: error("JS bridge exited unexpectedly: ${process.errorStream.bufferedReader().readText()}")
                val msg = pluginJson.parseToJsonElement(line).jsonObject
                when (msg.string("kind")) {
                    "host" -> {
                        val method = msg.string("method")
                        val args = msg.string("args")
                        val reply = if (method == "http.request" && http != null) {
                            val response = http.invoke(pluginJson.parseToJsonElement(args).jsonObject)
                            buildJsonObject { put("ok", true); put("value", response) }.toString()
                        } else host?.call(method, args, System.nanoTime() + 30_000_000_000L)
                            ?: """{"ok":false,"error":"No host attached"}"""
                        writer.write(buildJsonObject { put("op", "hostReply"); put("reply", reply) }.toString())
                        writer.newLine()
                        writer.flush()
                    }
                    "result" -> {
                        if (msg["ok"]?.jsonPrimitive?.booleanOrNull != true) {
                            error("JS eval error: ${msg.string("error")}")
                        }
                        return msg
                    }
                    else -> error("Unexpected bridge frame: $line")
                }
            }
        }

        override fun close() {
            runCatching {
                writer.write("""{"op":"exit"}""")
                writer.newLine()
                writer.flush()
            }
            process.destroy()
        }

        companion object {
            private val BRIDGE_SCRIPT = """
                const fs = require('fs');
                const vm = require('vm');
                let buf = Buffer.alloc(0);
                function readLineSync() {
                  const chunk = Buffer.alloc(65536);
                  while (true) {
                    const idx = buf.indexOf(10);
                    if (idx !== -1) {
                      const line = buf.subarray(0, idx).toString('utf8').replace(/\r$/, '');
                      buf = buf.subarray(idx + 1);
                      return line;
                    }
                    let n = 0;
                    try { n = fs.readSync(0, chunk, 0, chunk.length, null); } catch (e) {
                      if (e.code === 'EAGAIN') continue;
                      return null;
                    }
                    if (n === 0) return null;
                    buf = Buffer.concat([buf, chunk.subarray(0, n)]);
                  }
                }
                function writeLine(obj) {
                  fs.writeSync(1, JSON.stringify(obj) + '\n');
                }
                const sandbox = {
                  console, JSON, Math, Object, Array, String, Number, Boolean, Date, RegExp, Error,
                  TypeError, RangeError, SyntaxError, Set, Map, WeakMap, WeakSet, Uint8Array, Int32Array,
                  parseInt, parseFloat, isNaN, isFinite, encodeURIComponent, decodeURIComponent, encodeURI, decodeURI,
                  btoa: undefined, atob: undefined, TextEncoder: undefined, TextDecoder: undefined,
                  URL: undefined, URLSearchParams: undefined, fetch: undefined, Buffer: undefined, require: undefined,
                  __PLUGIN_HOST__: {
                    call(method, args) {
                      writeLine({ kind: 'host', method: String(method), args: String(args) });
                      const line = readLineSync();
                      if (line === null) throw new Error('Host closed');
                      const msg = JSON.parse(line);
                      return msg.reply;
                    }
                  }
                };
                sandbox.globalThis = sandbox;
                const ctx = vm.createContext(sandbox);
                while (true) {
                  const line = readLineSync();
                  if (line === null) break;
                  const msg = JSON.parse(line);
                  if (msg.op === 'exit') break;
                  if (msg.op === 'eval') {
                    try {
                      const val = vm.runInContext(msg.script, ctx);
                      writeLine({ kind: 'result', ok: true, value: val === undefined ? null : val });
                    } catch (e) {
                      writeLine({ kind: 'result', ok: false, error: String((e && e.stack) || e) });
                    }
                  }
                }
            """.trimIndent()
        }
    }

    private fun assertMinimalTrackSafe(track: JsonObject) {
        val minimal = minimalTrack(track)
        val json = minimal.toString()
        assertFalse("minimalTrack leaked http URL: $json", json.contains("http://", ignoreCase = true))
        assertFalse("minimalTrack leaked https URL: $json", json.contains("https://", ignoreCase = true))
        for ((k, v) in minimal) {
            if (v is JsonPrimitive && v.isString) {
                assertTrue("Field $k exceeds 512 chars", v.content.length <= 512)
            }
        }
    }

    @Test fun bundledCatalogAndArchivesPassRepositoryJsValidationAndSha256() {
        val dir = assetsPluginsDir()
        val catalogFile = File(dir, "catalog.json")
        val repoScript = File(dir, "repository.js").readText()
        val catalogJson = pluginJson.parseToJsonElement(catalogFile.readText()).jsonObject
        val entries = catalogJson.getValue("plugins").jsonArray
        val ids = entries.map { it.jsonObject.string("id") }.toSet()
        assertEquals(
            setOf(
                "com.twilightecho.provider.ncm",
                "com.twilightecho.provider.webdav",
                "com.twilightecho.provider.subsonic",
                "com.twilightecho.provider.jellyfin"
            ),
            ids
        )

        QuickJsParityRunner(findNodeBinary()).use { runner ->
            runner.loadScript(repoScript)
            val catalogReq = buildJsonObject {
                put("operation", "catalog")
                put("index", catalogJson)
                put("installed", JsonArray(emptyList()))
            }
            val catalogReply = pluginJson.parseToJsonElement(
                runner.evalExpr("__TWILIGHT_PLUGIN_REPOSITORY__(" + JsonPrimitive(catalogReq.toString()).toString() + ")")
            ).jsonObject
            assertEquals("repository.js catalog failed: $catalogReply", JsonPrimitive(true), catalogReply["ok"])
            val validatedList = catalogReply.getValue("value").jsonArray
            assertEquals(4, validatedList.size)
            validatedList.forEach { item ->
                assertEquals(JsonNull, item.jsonObject["unsupportedReason"] ?: JsonNull)
            }

            for (rawEntry in entries) {
                val entry = rawEntry.jsonObject
                val sourceUrl = entry.string("sourceUrl")
                assertTrue("Expected asset: sourceUrl in $entry", sourceUrl.startsWith("asset:"))
                val assetName = sourceUrl.removePrefix("asset:")
                assertTrue(Regex("[a-z0-9][a-z0-9._-]*\\.tep").matches(assetName))
                val tepFile = File(dir, assetName)
                assertTrue("Missing .tep archive: ${tepFile.absolutePath}", tepFile.isFile)

                val bytes = tepFile.readBytes()
                assertEquals(entry.string("checksumSha256").lowercase(), digest("SHA-256", bytes).hex())

                val staging = Files.createTempDirectory("tep-verify-$assetName").toFile()
                try {
                    extractPlugin(bytes, staging)
                    val manifest = pluginJson.parseToJsonElement(File(staging, "plugin.json").readText()).jsonObject
                    val verifyReq = buildJsonObject {
                        put("operation", "verifyIdentity")
                        put("manifest", manifest)
                        put("expected", entry)
                    }
                    val verifyReply = pluginJson.parseToJsonElement(
                        runner.evalExpr("__TWILIGHT_PLUGIN_REPOSITORY__(" + JsonPrimitive(verifyReq.toString()).toString() + ")")
                    ).jsonObject
                    assertEquals("verifyIdentity failed for $assetName: $verifyReply", JsonPrimitive(true), verifyReply["ok"])
                    val runtime = pluginJson.decodeFromJsonElement<AndroidPluginRuntime>(manifest.getValue("androidRuntime"))
                    assertTrue(File(staging, runtime.entry).isFile)
                } finally {
                    staging.deleteRecursively()
                }
            }
        }
    }

    @Test fun bundledQqRequestsTranslationAfterQueueRoundTrip() {
        val dir = assetsPluginsDir()
        val entry = pluginJson.parseToJsonElement(File(dir, "qqmusic.json").readText()).jsonObject
        val archive = File(dir, "qqmusic.tep")
        assertEquals(entry.string("checksumSha256"), digest("SHA-256", archive.readBytes()).hex())
        ZipFile(archive).use { zip ->
            fun read(name: String) = zip.getInputStream(zip.getEntry(name)).bufferedReader().use { it.readText() }
            val manifest = pluginJson.parseToJsonElement(read("plugin.json")).jsonObject
            assertEquals(entry["version"], manifest["version"])
            val runtime = pluginJson.decodeFromJsonElement<AndroidPluginRuntime>(manifest.getValue("androidRuntime"))
            val settings = MemorySettings().apply { write("""{"disclaimer":{"disclaimerVersion":"qqmusic-v1"}}""") }
            val requests = mutableListOf<JsonObject>()
            PluginHostApi(runtime, settings, PluginNetwork()).use { host ->
                QuickJsParityRunner(findNodeBinary(), host) { request ->
                    requests.add(request)
                    val body = if (requests.size == 1) {
                        """{"data":{"song":{"list":[{"songmid":"003iQOlN1uiKVI","songid":2635602,"songname":"Fixture"}]}}}"""
                    } else {
                        """{"req_0":{"code":0,"data":{"lyric":"[00:53.30]夕空","trans":"[00:01.00]//\n[00:53.30]晚霞"}}}"""
                    }
                    buildJsonObject {
                        put("status", 200); put("url", request.string("url")); put("encoding", "utf8")
                        put("headers", JsonArray(emptyList())); put("body", body)
                    }
                }.use { runner ->
                    runner.loadScript(read(runtime.entry))
                    val provider = runner.invokePlugin(buildJsonObject { put("operation", "activate"); put("manifest", manifest) })
                    val search = runner.invokePlugin(buildJsonObject {
                        put("operation", "call"); put("method", "searchSongs"); putJsonArray("args") { add("Fixture") }
                    })
                    val track = providerTrackView(provider.jsonObject.string("id"), search.jsonObject.getValue("items").jsonArray.single().jsonObject)
                    val queued = requireNotNull(parseProviderSource(requireNotNull(track.source)))
                    val result = runner.invokePlugin(buildJsonObject {
                        put("operation", "call"); put("method", "getLyrics"); putJsonArray("args") { add(queued.track) }
                    })
                    assertEquals(2, requests.size)
                    val json = pluginJson.parseToJsonElement(requests.last().string("text")).jsonObject
                    val param = json.getValue("req_0").jsonObject.getValue("param").jsonObject
                    assertEquals("003iQOlN1uiKVI", param.string("songMID"))
                    assertEquals(JsonPrimitive(2635602), param["songID"])
                    assertEquals(JsonPrimitive(1), param["trans"])
                    assertEquals(ProviderLyrics("[00:53.300]夕空", "[00:53.300]晚霞"), providerLyricsResult(result))
                }
            }
        }
    }

    @Test fun webdavPluginEndToEndWithPropfindBasicAuthArtworkAndLyrics() {
        val dir = assetsPluginsDir()
        val staging = Files.createTempDirectory("webdav-test").toFile()
        val expectedAuth = "Basic " + Base64.getEncoder().encodeToString("alice:s3cr3t!".toByteArray(Charsets.UTF_8))
        val coverPng = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
        )
        val server = TestHttpServer { req ->
            if (req.header("Authorization") != expectedAuth) {
                return@TestHttpServer TestReply(401, headers = listOf("WWW-Authenticate" to "Basic realm=\"DAV\""))
            }
            val depth = req.header("Depth") ?: "0"
            when (req.path) {
                "/dav", "/dav/" -> if (req.method == "PROPFIND") {
                    val xml = if (depth == "0") {
                        """<?xml version="1.0" encoding="utf-8"?><D:multistatus xmlns:D="DAV:"><D:response><D:href>/dav/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response></D:multistatus>"""
                    } else {
                        """<?xml version="1.0" encoding="utf-8"?><D:multistatus xmlns:D="DAV:">
                            <D:response><D:href>/dav/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response>
                            <D:response><D:href>/dav/CityPop/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response>
                            <D:response><D:href>/dav/cover.png</D:href><D:propstat><D:prop><D:resourcetype/><D:getcontentlength>${coverPng.size}</D:getcontentlength></D:prop></D:propstat></D:response>
                            <D:response><D:href>/dav/Root%20Artist%20-%20Root%20Song.flac</D:href><D:propstat><D:prop><D:resourcetype/><D:getcontentlength>4096</D:getcontentlength></D:prop></D:propstat></D:response>
                        </D:multistatus>"""
                    }
                    TestReply(207, xml.utf8(), listOf("Content-Type" to "application/xml; charset=utf-8"))
                } else TestReply(405)
                "/dav/CityPop", "/dav/CityPop/" -> if (req.method == "PROPFIND") {
                    val xml = """<?xml version="1.0" encoding="utf-8"?><D:multistatus xmlns:D="DAV:">
                        <D:response><D:href>/dav/CityPop/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response>
                        <D:response><D:href>/dav/CityPop/Tatsuro%20-%20Sparkle.flac</D:href><D:propstat><D:prop><D:resourcetype/><D:getcontentlength>123456</D:getcontentlength></D:prop></D:propstat></D:response>
                        <D:response><D:href>/dav/CityPop/Tatsuro%20-%20Sparkle.lrc</D:href><D:propstat><D:prop><D:resourcetype/><D:getcontentlength>32</D:getcontentlength></D:prop></D:propstat></D:response>
                    </D:multistatus>"""
                    TestReply(207, xml.utf8(), listOf("Content-Type" to "application/xml; charset=utf-8"))
                } else TestReply(405)
                "/dav/CityPop/Tatsuro%20-%20Sparkle.lrc" -> TestReply(200, "[00:01.000]Sparkle\n".utf8(), listOf("Content-Type" to "text/plain"))
                "/dav/CityPop/Tatsuro%20-%20Sparkle.translated.lrc" -> TestReply(200, "[00:01.000]闪耀\n".utf8(), listOf("Content-Type" to "text/plain; charset=utf-8"))
                "/dav/Root%20Artist%20-%20Root%20Song.lrc" -> TestReply(200, "[00:02.000]Root".utf8(), listOf("Content-Type" to "text/plain"))
                "/dav/cover.png" -> TestReply(200, coverPng, listOf("Content-Type" to "image/png"))
                else -> TestReply(404)
            }
        }
        try {
            extractPlugin(File(dir, "webdav.tep").readBytes(), staging)
            val manifest = pluginJson.parseToJsonElement(File(staging, "plugin.json").readText()).jsonObject
            val runtime = pluginJson.decodeFromJsonElement<AndroidPluginRuntime>(manifest.getValue("androidRuntime"))
            val settings = MemorySettings()
            val loopback = object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getLoopbackAddress()) }
            val address = "http://127.0.0.1:${server.port}/dav"
            val host = PluginHostApi(runtime, settings, PluginNetwork(publicDns = loopback, serverDns = loopback)).apply {
                userServerOrigin = serverOriginOf(address)
            }
            val script = File(staging, runtime.entry).readText()
            QuickJsParityRunner(findNodeBinary(), host).use { runner ->
                runner.loadScript(script)
                val desc = runner.invokePlugin(buildJsonObject { put("operation", "activate") }).jsonObject
                assertEquals("webdav", desc.string("id"))

                // Wrong password fails
                val badErr = runner.invokePluginExpectError(buildJsonObject {
                    put("operation", "call"); put("method", "loginWithServer")
                    put("args", buildJsonArray { add(address); add("alice"); add("wrong") })
                })
                assertTrue(badErr, badErr.contains("认证失败"))

                // Valid login
                val login = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "loginWithServer")
                    put("args", buildJsonArray { add(address); add("alice"); add("s3cr3t!") })
                }).jsonObject
                assertEquals(JsonPrimitive(true), login["loggedIn"])
                assertEquals(JsonPrimitive(true), runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "checkLogin")
                }).jsonObject["loggedIn"])

                // Library listing
                val lib = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "fetchUserLibrary")
                    put("args", buildJsonArray { add(false) })
                }).jsonObject
                val playlists = lib.getValue("playlists").jsonArray
                assertEquals(2, playlists.size)
                assertEquals("__root__", playlists[0].jsonObject.string("id"))
                val rootCoverUrl = playlists[0].jsonObject.string("cover")
                assertTrue(rootCoverUrl.endsWith("/dav/cover.png"))
                assertEquals("/CityPop", playlists[1].jsonObject.string("id"))

                // Verify scoped mediaHeadersFor returns Authorization ONLY for userServerOrigin
                assertEquals(listOf("authorization" to expectedAuth), host.mediaHeadersFor(rootCoverUrl))
                assertTrue(host.mediaHeadersFor("https://other.example.com/cover.png").isEmpty())
                host.openMedia(rootCoverUrl, host.mediaHeadersFor(rootCoverUrl), null, 5_000).use { resp ->
                    assertEquals(200, resp.code)
                    assertArrayEquals(coverPng, resp.body!!.bytes())
                }

                // Playlist tracks page + minimalTrack safety
                val page = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "fetchPlaylistTracksPage")
                    put("args", buildJsonArray { add("/CityPop"); add(0); add(50); add(false) })
                }).jsonObject
                val items = page.getValue("items").jsonArray
                assertEquals(1, items.size)
                val track = items[0].jsonObject
                assertEquals("Sparkle", track.string("title"))
                assertEquals("Tatsuro", track.string("artist"))
                assertEquals("FLAC", track.string("format"))
                assertMinimalTrackSafe(track)

                // Search
                val search = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "searchSongs")
                    put("args", buildJsonArray { add("sparkle"); add(30); add(0) })
                }).jsonObject
                assertEquals(1, search.getValue("items").jsonArray.size)

                // Playback URL + Authorization header
                val playback = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "getPlaybackUrl")
                    put("args", buildJsonArray { add(minimalTrack(track)) })
                }).jsonObject
                assertEquals("http://127.0.0.1:${server.port}/dav/CityPop/Tatsuro%20-%20Sparkle.flac", playback.string("url"))
                val headers = playback.getValue("headers").jsonArray
                assertEquals("Authorization", headers[0].jsonArray[0].jsonPrimitive.content)
                assertEquals(expectedAuth, headers[0].jsonArray[1].jsonPrimitive.content)

                // Original and an optional sibling translation share the same song path.
                val lrc = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "getLyrics")
                    put("args", buildJsonArray { add(minimalTrack(track)) })
                }).jsonObject
                assertEquals("[00:01.000]Sparkle\n", lrc.string("lyrics"))
                assertEquals(ProviderLyrics("[00:01.000]Sparkle", "[00:01.000]闪耀"), providerLyricsResult(lrc))
                val originalOnly = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "getLyrics")
                    put("args", buildJsonArray { addJsonObject { put("id", "/Root Artist - Root Song.flac") } })
                })
                assertEquals(ProviderLyrics("[00:02.000]Root", null), providerLyricsResult(originalOnly))

                // Settings panel
                val panel = runner.invokePlugin(buildJsonObject {
                    put("operation", "command"); put("command", "webdav.settingsPanel")
                    put("args", JsonArray(emptyList()))
                }).jsonObject
                assertEquals("settings-form", panel.string("kind"))
                runner.invokePlugin(buildJsonObject {
                    put("operation", "command"); put("command", "webdav.saveSettings")
                    put("args", buildJsonArray { addJsonObject { put("rootPath", "/CityPop") } })
                })

                // Logout clears auth
                runner.invokePlugin(buildJsonObject { put("operation", "call"); put("method", "logout") })
                assertEquals(JsonPrimitive(false), runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "checkLogin")
                }).jsonObject["loggedIn"])
                assertTrue(host.mediaHeadersFor(rootCoverUrl).isEmpty())
            }
            host.close()
        } finally {
            server.close()
            staging.deleteRecursively()
        }
    }

    @Test fun subsonicPluginEndToEndWithMd5SaltAuthSectionsSearchAndLyrics() {
        val dir = assetsPluginsDir()
        val staging = Files.createTempDirectory("subsonic-test").toFile()
        val seenQueries = mutableListOf<String>()
        fun parseQuery(q: String): Map<String, String> = q.split('&').filter { it.isNotEmpty() }.associate { part ->
            val k = URLDecoder.decode(part.substringBefore('='), "UTF-8")
            val v = URLDecoder.decode(part.substringAfter('=', ""), "UTF-8")
            k to v
        }
        val songObj = buildJsonObject {
            put("id", "s1"); put("title", "Plastic Love"); put("artist", "Mariya"); put("album", "Variety")
            put("albumId", "al1"); put("duration", 293); put("size", 32000000); put("suffix", "flac")
            put("bitRate", 960); put("coverArt", "cov1")
        }
        val server = TestHttpServer { req ->
            seenQueries += "${req.path}?${req.query}"
            val params = parseQuery(req.query)
            if (params["u"] != "bob") {
                return@TestHttpServer TestReply(200, """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Wrong username or password"}}}""".utf8())
            }
            val s = params["s"]; val t = params["t"]; val p = params["p"]
            val validToken = s != null && t == digest("MD5", ("hunter2$s").utf8()).hex()
            val validLegacy = p == "enc:" + "hunter2".utf8().hex()
            if (!validToken && !validLegacy) {
                return@TestHttpServer TestReply(200, """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Bad credentials"}}}""".utf8())
            }
            val payload = when (req.path) {
                "/rest/ping.view" -> buildJsonObject {}
                "/rest/getAlbumList2.view" -> buildJsonObject {
                    putJsonObject("albumList2") { putJsonArray("album") { addJsonObject { put("id", "al1"); put("name", "Variety") } } }
                }
                "/rest/getAlbum.view" -> buildJsonObject {
                    putJsonObject("album") { put("id", "al1"); put("name", "Variety"); putJsonArray("song") { add(songObj) } }
                }
                "/rest/getRandomSongs.view" -> buildJsonObject {
                    putJsonObject("randomSongs") { putJsonArray("song") { add(songObj) } }
                }
                "/rest/getStarred2.view" -> buildJsonObject {
                    putJsonObject("starred2") { putJsonArray("song") { add(songObj) } }
                }
                "/rest/getPlaylists.view" -> buildJsonObject {
                    putJsonObject("playlists") {
                        putJsonArray("playlist") {
                            addJsonObject { put("id", "pl1"); put("name", "Evening Mix"); put("songCount", 1); put("owner", "bob") }
                        }
                    }
                }
                "/rest/getPlaylist.view" -> buildJsonObject {
                    putJsonObject("playlist") { put("id", "pl1"); put("name", "Evening Mix"); putJsonArray("entry") { add(songObj) } }
                }
                "/rest/search3.view" -> buildJsonObject {
                    putJsonObject("searchResult3") {
                        putJsonArray("song") { add(songObj) }
                        putJsonArray("artist") { addJsonObject { put("id", "ar1"); put("name", "Mariya"); put("albumCount", 3) } }
                        putJsonArray("album") { addJsonObject { put("id", "al1"); put("name", "Variety"); put("artist", "Mariya"); put("songCount", 11) } }
                    }
                }
                "/rest/getArtist.view" -> buildJsonObject {
                    putJsonObject("artist") {
                        put("id", "ar1"); put("name", "Mariya")
                        putJsonArray("album") { addJsonObject { put("id", "al1") } }
                    }
                }
                "/rest/getTopSongs.view" -> buildJsonObject {
                    putJsonObject("topSongs") { putJsonArray("song") { add(songObj) } }
                }
                "/rest/getLyricsBySongId.view" -> when (params["id"]) {
                    "s1" -> buildJsonObject {
                        putJsonObject("lyricsList") {
                            putJsonArray("structuredLyrics") {
                                if (params["enhanced"] == "true") {
                                    addJsonObject {
                                        put("kind", "pronunciation"); put("synced", true)
                                        putJsonArray("line") { addJsonObject { put("start", 12340); put("value", "Dancing") } }
                                    }
                                    addJsonObject {
                                        put("kind", "translation"); put("lang", "zho"); put("synced", true); put("offset", 160)
                                        putJsonArray("line") { addJsonObject { put("start", 12500); put("value", "在雨中跳舞") } }
                                    }
                                }
                                addJsonObject {
                                    put("kind", "main"); put("lang", "eng"); put("synced", true)
                                    putJsonArray("line") { addJsonObject { put("start", 12340); put("value", "Dancing in the rain") } }
                                }
                            }
                        }
                    }
                    "old" -> {
                        if (params["enhanced"] != null) return@TestHttpServer TestReply(400)
                        pluginJson.parseToJsonElement(
                            """{"lyricsList":{"structuredLyrics":[{"synced":true,"line":[{"start":8000,"value":"Old server"}]}]}}"""
                        ).jsonObject
                    }
                    else -> buildJsonObject { putJsonObject("lyricsList") {} }
                }
                "/rest/getLyrics.view" -> buildJsonObject {
                    putJsonObject("lyrics") { put("value", "[00:05.000]Fallback line") }
                }
                else -> return@TestHttpServer TestReply(404)
            }
            val envelope = buildJsonObject {
                putJsonObject("subsonic-response") {
                    put("status", "ok")
                    put("version", "1.16.1")
                    payload.forEach { (k, v) -> put(k, v) }
                }
            }
            TestReply(200, envelope.toString().utf8(), listOf("Content-Type" to "application/json"))
        }
        try {
            extractPlugin(File(dir, "subsonic.tep").readBytes(), staging)
            val manifest = pluginJson.parseToJsonElement(File(staging, "plugin.json").readText()).jsonObject
            val runtime = pluginJson.decodeFromJsonElement<AndroidPluginRuntime>(manifest.getValue("androidRuntime"))
            val address = "http://127.0.0.1:${server.port}"
            val loopback = object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getLoopbackAddress()) }
            val host = PluginHostApi(runtime, MemorySettings(), PluginNetwork(publicDns = loopback, serverDns = loopback)).apply {
                userServerOrigin = serverOriginOf(address)
            }
            QuickJsParityRunner(findNodeBinary(), host).use { runner ->
                runner.loadScript(File(staging, runtime.entry).readText())
                val desc = runner.invokePlugin(buildJsonObject { put("operation", "activate") }).jsonObject
                assertEquals("subsonic", desc.string("id"))
                assertEquals(3, desc.getValue("ui").jsonObject.getValue("streamingSections").jsonArray.size)

                val login = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "loginWithServer")
                    put("args", buildJsonArray { add(address); add("bob"); add("hunter2") })
                }).jsonObject
                assertEquals(JsonPrimitive(true), login["loggedIn"])

                val recent = runner.invokePlugin(buildJsonObject { put("operation", "call"); put("method", "getRecentTracks") }).jsonObject
                assertEquals(1, recent.getValue("tracks").jsonArray.size)
                val random = runner.invokePlugin(buildJsonObject { put("operation", "call"); put("method", "getRandomTracks") }).jsonObject
                assertEquals(1, random.getValue("tracks").jsonArray.size)

                val lib = runner.invokePlugin(buildJsonObject { put("operation", "call"); put("method", "fetchUserLibrary") }).jsonObject
                assertEquals("__starred__", lib.getValue("likedPlaylist").jsonObject.string("id"))
                assertEquals("pl1", lib.getValue("playlists").jsonArray[0].jsonObject.string("id"))

                val plPage = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "fetchPlaylistTracksPage")
                    put("args", buildJsonArray { add("pl1"); add(0); add(50) })
                }).jsonObject
                val track = plPage.getValue("items").jsonArray[0].jsonObject
                assertMinimalTrackSafe(track)

                assertEquals(1, runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "searchSongs"); put("args", buildJsonArray { add("plastic"); add(30); add(0) })
                }).jsonObject.getValue("items").jsonArray.size)
                assertEquals(1, runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "searchArtists"); put("args", buildJsonArray { add("mariya"); add(30); add(0) })
                }).jsonObject.getValue("items").jsonArray.size)
                assertEquals(1, runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "searchAlbums"); put("args", buildJsonArray { add("variety"); add(30); add(0) })
                }).jsonObject.getValue("items").jsonArray.size)
                assertEquals(1, runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "fetchAlbumTracks"); put("args", buildJsonArray { add("al1") })
                }).jsonObject.getValue("tracks").jsonArray.size)
                assertEquals(1, runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "fetchArtistTopSongs"); put("args", buildJsonArray { add("ar1") })
                }).jsonObject.getValue("tracks").jsonArray.size)

                val playback = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "getPlaybackUrl")
                    put("args", buildJsonArray { add(minimalTrack(track)) })
                }).jsonObject
                assertTrue(playback.string("url").contains("/rest/stream.view?id=s1&format=raw&"))

                val lrc = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "getLyrics")
                    put("args", buildJsonArray { add(minimalTrack(track)) })
                }).jsonObject
                assertEquals("[00:12.340]Dancing in the rain", lrc.string("lyrics"))
                assertEquals(ProviderLyrics("[00:12.340]Dancing in the rain", "[00:12.340]在雨中跳舞"), providerLyricsResult(lrc))

                val oldStructuredLyrics = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "getLyrics")
                    put("args", buildJsonArray { addJsonObject { put("id", "old") } })
                })
                assertEquals(ProviderLyrics("[00:08.000]Old server", null), providerLyricsResult(oldStructuredLyrics))

                val fallbackLrc = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "getLyrics")
                    put("args", buildJsonArray { addJsonObject { put("id", "s2"); put("artist", "Mariya"); put("title", "Fallback") } })
                }).jsonObject
                assertEquals("[00:05.000]Fallback line", fallbackLrc.string("lyrics"))

                // Legacy auth toggle sends p=enc:...
                runner.invokePlugin(buildJsonObject {
                    put("operation", "command"); put("command", "subsonic.saveSettings")
                    put("args", buildJsonArray { addJsonObject { put("useLegacyAuth", true) } })
                })
                runner.invokePlugin(buildJsonObject { put("operation", "call"); put("method", "getRandomTracks") })
                assertTrue(seenQueries.last().contains("p=enc%3A"))

                runner.invokePlugin(buildJsonObject { put("operation", "call"); put("method", "logout") })
                assertEquals(JsonPrimitive(false), runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "checkLogin")
                }).jsonObject["loggedIn"])
            }
            host.close()
        } finally {
            server.close()
            staging.deleteRecursively()
        }
    }

    @Test fun jellyfinPluginEndToEndWithAuthSectionsPaginationSearchAndTicksLyrics() {
        val dir = assetsPluginsDir()
        val staging = Files.createTempDirectory("jellyfin-test").toFile()
        val itemObj = buildJsonObject {
            put("Id", "jf-song-1")
            put("Name", "Midnight Pretenders")
            putJsonArray("Artists") { add("Tomoko Aran") }
            put("Album", "Fuyukukan")
            put("AlbumId", "jf-album-1")
            put("RunTimeTicks", 3450000000L) // 345.0s
            put("Container", "flac")
            put("Bitrate", 921000)
            put("Size", 39000000L)
            putJsonObject("ImageTags") { put("Primary", "tag1") }
        }
        val server = TestHttpServer { req ->
            if (req.path == "/Users/AuthenticateByName" && req.method == "POST") {
                val emby = req.header("X-Emby-Authorization").orEmpty()
                assertTrue(emby.contains("MediaBrowser Client=\"Twilight Echo\""))
                val body = pluginJson.parseToJsonElement(req.body.toString(Charsets.UTF_8)).jsonObject
                if (body.string("Username") != "claire" || body.string("Pw") != "pass123") {
                    return@TestHttpServer TestReply(401)
                }
                return@TestHttpServer TestReply(
                    200,
                    buildJsonObject {
                        put("AccessToken", "tok-abc-123")
                        putJsonObject("User") { put("Id", "user-42"); put("Name", "Claire") }
                    }.toString().utf8(),
                    listOf("Content-Type" to "application/json")
                )
            }
            if (req.header("X-Emby-Token") != "tok-abc-123") {
                return@TestHttpServer TestReply(401)
            }
            val payload: JsonElement = when (req.path) {
                "/Users/user-42/Items/Latest" -> buildJsonArray { add(itemObj) }
                "/Users/user-42/Views" -> buildJsonObject {
                    putJsonArray("Items") {
                        addJsonObject { put("Id", "lib-music"); put("Name", "Music"); put("CollectionType", "music") }
                    }
                }
                "/Users/user-42/Items" -> when {
                    req.query.contains("IncludeItemTypes=Playlist") -> buildJsonObject {
                        putJsonArray("Items") {
                            addJsonObject { put("Id", "jf-pl-1"); put("Name", "Late Night"); put("ChildCount", 12) }
                        }
                    }
                    req.query.contains("IncludeItemTypes=MusicAlbum") -> buildJsonObject {
                        put("TotalRecordCount", 1)
                        putJsonArray("Items") {
                            addJsonObject { put("Id", "jf-album-1"); put("Name", "Fuyukukan"); put("AlbumArtist", "Tomoko Aran"); put("ChildCount", 8) }
                        }
                    }
                    req.query.contains("Filters=IsFavorite") && req.query.contains("Limit=1") -> buildJsonObject {
                        put("TotalRecordCount", 1); putJsonArray("Items") { add(itemObj) }
                    }
                    else -> buildJsonObject {
                        put("TotalRecordCount", 2)
                        putJsonArray("Items") { add(itemObj) }
                    }
                }
                "/Artists" -> buildJsonObject {
                    put("TotalRecordCount", 1)
                    putJsonArray("Items") {
                        addJsonObject { put("Id", "jf-artist-1"); put("Name", "Tomoko Aran"); put("AlbumCount", 4) }
                    }
                }
                "/Audio/jf-song-1/Lyrics" -> buildJsonObject {
                    putJsonArray("Lyrics") {
                        addJsonObject { put("Start", 25000000L); put("Text", "Neon lights") }
                    }
                }
                else -> return@TestHttpServer TestReply(404)
            }
            TestReply(200, payload.toString().utf8(), listOf("Content-Type" to "application/json"))
        }
        try {
            extractPlugin(File(dir, "jellyfin.tep").readBytes(), staging)
            val manifest = pluginJson.parseToJsonElement(File(staging, "plugin.json").readText()).jsonObject
            val runtime = pluginJson.decodeFromJsonElement<AndroidPluginRuntime>(manifest.getValue("androidRuntime"))
            val address = "http://127.0.0.1:${server.port}"
            val loopback = object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getLoopbackAddress()) }
            val host = PluginHostApi(runtime, MemorySettings(), PluginNetwork(publicDns = loopback, serverDns = loopback)).apply {
                userServerOrigin = serverOriginOf(address)
            }
            QuickJsParityRunner(findNodeBinary(), host).use { runner ->
                runner.loadScript(File(staging, runtime.entry).readText())
                val desc = runner.invokePlugin(buildJsonObject { put("operation", "activate") }).jsonObject
                assertEquals("jellyfin", desc.string("id"))
                assertEquals(2, desc.getValue("ui").jsonObject.getValue("streamingSections").jsonArray.size)

                val login = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "loginWithServer")
                    put("args", buildJsonArray { add(address); add("claire"); add("pass123") })
                }).jsonObject
                assertEquals(JsonPrimitive(true), login["loggedIn"])
                assertEquals("Claire", login.getValue("profile").jsonObject.string("nickname"))

                assertEquals(1, runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "getLatestTracks")
                }).jsonObject.getValue("tracks").jsonArray.size)
                assertEquals(1, runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "getFrequentTracks")
                }).jsonObject.getValue("tracks").jsonArray.size)

                val lib = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "fetchUserLibrary")
                }).jsonObject
                assertEquals("__favorites__", lib.getValue("likedPlaylist").jsonObject.string("id"))
                assertEquals(2, lib.getValue("playlists").jsonArray.size)

                val page = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "fetchPlaylistTracksPage")
                    put("args", buildJsonArray { add("jf-pl-1"); add(0); add(1) })
                }).jsonObject
                assertEquals(2, page.getValue("total").jsonPrimitive.int)
                assertEquals(true, page.getValue("hasMore").jsonPrimitive.boolean)
                assertEquals(1, page.getValue("nextOffset").jsonPrimitive.int)
                val track = page.getValue("items").jsonArray[0].jsonObject
                assertEquals(345.0, track.getValue("duration").jsonPrimitive.double, 0.01)
                assertMinimalTrackSafe(track)

                assertEquals(1, runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "searchSongs"); put("args", buildJsonArray { add("midnight"); add(30); add(0) })
                }).jsonObject.getValue("items").jsonArray.size)
                assertEquals(1, runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "searchArtists"); put("args", buildJsonArray { add("tomoko"); add(30); add(0) })
                }).jsonObject.getValue("items").jsonArray.size)
                assertEquals(1, runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "searchAlbums"); put("args", buildJsonArray { add("fuyukukan"); add(30); add(0) })
                }).jsonObject.getValue("items").jsonArray.size)
                assertEquals(1, runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "fetchAlbumTracks"); put("args", buildJsonArray { add("jf-album-1") })
                }).jsonObject.getValue("tracks").jsonArray.size)
                assertEquals(1, runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "fetchArtistTopSongs"); put("args", buildJsonArray { add("jf-artist-1") })
                }).jsonObject.getValue("tracks").jsonArray.size)

                val playback = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "getPlaybackUrl")
                    put("args", buildJsonArray { add(minimalTrack(track)) })
                }).jsonObject
                assertEquals("http://127.0.0.1:${server.port}/Audio/jf-song-1/stream?static=true&api_key=tok-abc-123", playback.string("url"))
                assertEquals("X-Emby-Token", playback.getValue("headers").jsonArray[0].jsonArray[0].jsonPrimitive.content)

                val lrc = runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "getLyrics")
                    put("args", buildJsonArray { add(minimalTrack(track)) })
                }).jsonObject
                assertEquals("[00:02.500]Neon lights", lrc.string("lyrics"))

                runner.invokePlugin(buildJsonObject { put("operation", "call"); put("method", "logout") })
                assertEquals(JsonPrimitive(false), runner.invokePlugin(buildJsonObject {
                    put("operation", "call"); put("method", "checkLogin")
                }).jsonObject["loggedIn"])
            }
            host.close()
        } finally {
            server.close()
            staging.deleteRecursively()
        }
    }
}
