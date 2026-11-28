package com.twilightecho.android.playbackhost

import com.twilightecho.android.playbackhost.smb.AesGcmCredentialCipher
import com.twilightecho.android.playbackhost.smb.Smb2Client
import com.twilightecho.android.playbackhost.smb.Smb2Protocol
import com.twilightecho.android.playbackhost.smb.SmbCredentialsStore
import com.twilightecho.android.playbackhost.smb.SmbCrypto
import com.twilightecho.android.playbackhost.smb.SmbMediaReader
import com.twilightecho.android.playbackhost.smb.SmbMusicProvider
import com.twilightecho.android.plugins.StreamingMediaCache
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class SmbCryptoAndProtocolTest {

    private fun hexToBytes(hex: String): ByteArray =
        hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun md4MatchesRfc1320TestVectors() {
        assertEquals("31d6cfe0d16ae931b73c59d7e0c089c0", bytesToHex(SmbCrypto.md4(byteArrayOf())))
        assertEquals("bde52cb31de33e46245e05fbdbd6fb24", bytesToHex(SmbCrypto.md4("a".toByteArray())))
        assertEquals("a448017aaf21d8525fc10ae87aa6729d", bytesToHex(SmbCrypto.md4("abc".toByteArray())))
        assertEquals("d9130a8164549fe818874806e1c7014b", bytesToHex(SmbCrypto.md4("message digest".toByteArray())))
        assertEquals(
            "d79e1c308aa5bbcdeea8ed63df412da9",
            bytesToHex(SmbCrypto.md4("abcdefghijklmnopqrstuvwxyz".toByteArray()))
        )
    }

    @Test
    fun aesCmacMatchesRfc4493TestVectors() {
        val key = hexToBytes("2b7e151628aed2a6abf7158809cf4f3c")
        assertEquals("bb1d6929e95937287fa37d129b756746", bytesToHex(SmbCrypto.aesCmac(key, byteArrayOf())))
        assertEquals(
            "070a16b46b4d4144f79bdd9dd04a287c",
            bytesToHex(SmbCrypto.aesCmac(key, hexToBytes("6bc1bee22e409f96e93d7e117393172a")))
        )
        assertEquals(
            "dfa66747de9ae63030ca32611497c827",
            bytesToHex(
                SmbCrypto.aesCmac(
                    key,
                    hexToBytes(
                        "6bc1bee22e409f96e93d7e117393172aae2d8a571e03ac9c9eb76fac45af8e5130c81c46a35ce411"
                    )
                )
            )
        )
    }

    @Test
    fun ntlmV2AndSpnegoRoundTripAndCredentialsStore() {
        val type1 = SmbCrypto.buildNtlmType1()
        val spnegoInit = SmbCrypto.wrapSpnegoNegTokenInit(type1)
        val unwrapped1 = SmbCrypto.unwrapNtlmToken(spnegoInit)!!
        assertArrayEquals(type1, unwrapped1)

        val challenge = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val type2 = SmbCrypto.NtlmType2(challenge, SmbCrypto.NTLMSSP_NEGOTIATE_UNICODE, ByteArray(0))
        val type3 = SmbCrypto.buildNtlmType3("alice", "WORKGROUP", "secret", type2, timestampFileTime = 133000000000000000L)
        val spnegoResp = SmbCrypto.wrapSpnegoNegTokenResp(type3.message)
        assertArrayEquals(type3.message, SmbCrypto.unwrapNtlmToken(spnegoResp))
        assertEquals(16, type3.sessionBaseKey.size)
        assertTrue(type3.sessionBaseKey.any { it != 0.toByte() })

        val dir = Files.createTempDirectory("smb-creds-").toFile()
        try {
            val store = SmbCredentialsStore(File(dir, "smb.bin"), AesGcmCredentialCipher.forTesting())
            assertNull(store.load())
            val cfg = com.twilightecho.android.playbackhost.smb.SmbServerConfig(
                address = "smb://192.168.1.50/Music",
                host = "192.168.1.50",
                port = 445,
                share = "Music",
                username = "alice",
                password = "secret"
            )
            store.save(cfg)
            assertEquals(cfg, store.load())
            store.clear()
            assertNull(store.load())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun smb2ClientAndMusicProviderWorkAgainstLoopbackServerWithStreamingCache() = runBlocking {
        val audioBytes = ByteArray(700_000) { (it * 13 % 251).toByte() }
        val lrcBytes = "[00:01.00]你好 SMB\n".toByteArray(Charset.forName("GBK"))
        val server = LoopbackSmb2Server(
            expectedUser = "nasuser",
            expectedPassword = "naspassword",
            audioFileBytes = audioBytes,
            lrcFileBytes = lrcBytes
        )
        val serverThread = thread(isDaemon = true) { server.serve() }
        val tempRoot = Files.createTempDirectory("smb-provider-test-").toFile()
        try {
            val store = SmbCredentialsStore(File(tempRoot, "creds.bin"), AesGcmCredentialCipher.forTesting())
            val cache = StreamingMediaCache(File(tempRoot, "cache"), File(tempRoot, "tmp"), 2L * 1024 * 1024)
            cache.initialize()

            val provider = SmbMusicProvider(store) { cfg ->
                Smb2Client(cfg.host, cfg.port).apply {
                    connectAndAuthenticate(cfg.domain, cfg.username, cfg.password)
                }
            }

            // Wrong password fails cleanly
            val badLogin = runCatching {
                provider.loginWithServer("smb://127.0.0.1:${server.port}/Music", "nasuser", "wrong")
            }
            assertTrue(badLogin.isFailure)
            assertFalse(provider.isLoggedIn())

            // Valid login succeeds
            val loginRes = provider.loginWithServer("smb://127.0.0.1:${server.port}/Music", "nasuser", "naspassword")
            assertEquals("true", loginRes["loggedIn"]?.toString())
            assertTrue(provider.isLoggedIn())

            // Directory listing
            val rootListing = provider.listDirectory("")
            assertEquals(1, rootListing.directories.size)
            assertEquals("Albums", rootListing.directories.single().name)
            assertTrue(rootListing.tracks.isEmpty())

            val albumListing = provider.listDirectory("Albums")
            assertEquals(1, albumListing.tracks.size)
            val track = albumListing.tracks.single()
            assertEquals("Night Train", track.title)
            assertEquals("Blue Quartet", track.artist)
            assertTrue(track.source!!.startsWith("provider://smb/"))

            // Search
            val found = provider.searchSongs("Night")
            assertEquals(1, found.size)

            // Lyrics (GBK fallback)
            val lyrics = provider.getLyrics(track.source!!)
            assertEquals("[00:01.00]你好 SMB", lyrics?.trim())

            // Stream read & cache population
            var allowNetwork = true
            val readCountBefore = server.readRequests.get()
            val handle = provider.openDownloadReader(track.source!!, cache) {
                check(allowNetwork) { "metered blocked" }
            }
            val buffer = ByteArray(audioBytes.size)
            var pos = 0
            while (pos < audioBytes.size) {
                val n = handle.readAt(pos.toLong(), buffer, pos, minOf(131_072, audioBytes.size - pos))
                if (n <= 0) break
                pos += n
            }
            handle.close()
            assertEquals(audioBytes.size, pos)
            assertArrayEquals(audioBytes, buffer)
            assertTrue(server.readRequests.get() > readCountBefore)
            assertEquals(audioBytes.size.toLong(), cache.usageBytes())

            // Metered-blocked / offline subsequent open serves 100% from StreamingMediaCache
            allowNetwork = false
            val readsBeforeCacheHit = server.readRequests.get()
            val cachedHandle = provider.openDownloadReader(track.source!!, cache) {
                check(allowNetwork) { "metered blocked" }
            }
            val cachedBuffer = ByteArray(audioBytes.size)
            val n2 = cachedHandle.readAt(0L, cachedBuffer, 0, audioBytes.size)
            cachedHandle.close()
            assertEquals(audioBytes.size, n2)
            assertArrayEquals(audioBytes, cachedBuffer)
            assertEquals(readsBeforeCacheHit, server.readRequests.get())

            provider.logout()
            assertFalse(provider.isLoggedIn())
            assertEquals(0, server.messageIdViolations.get())
        } finally {
            server.close()
            serverThread.join(1_000)
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun smb2ClientAdvancesMessageIdByCreditChargeOnLargeMtuReads() = runBlocking {
        val audioBytes = ByteArray(700_000) { (it * 17 % 251).toByte() }
        val server = LoopbackSmb2Server(
            expectedUser = "nasuser",
            expectedPassword = "naspassword",
            audioFileBytes = audioBytes,
            lrcFileBytes = ByteArray(0)
        )
        val serverThread = thread(isDaemon = true) { server.serve() }
        try {
            val client = Smb2Client("127.0.0.1", server.port)
            client.connectAndAuthenticate("", "nasuser", "naspassword")
            val file = client.openFile("Music", "Albums/Blue Quartet - Night Train.flac")
            val chunk = client.readAt(file, 0L, 600_000)
            client.closeFile(file)
            client.close()

            assertArrayEquals(audioBytes.copyOf(600_000), chunk)
            assertEquals(0, server.messageIdViolations.get())

            val readMsgs = server.recordedRequests.filter { it.command == Smb2Protocol.CMD_READ }
            assertEquals(3, readMsgs.size)
            assertEquals(listOf(4, 4, 2), readMsgs.map { it.creditCharge })
            assertEquals(readMsgs[0].messageId + 4L, readMsgs[1].messageId)
            assertEquals(readMsgs[1].messageId + 4L, readMsgs[2].messageId)

            val closeAfterRead = server.recordedRequests.first {
                it.command == Smb2Protocol.CMD_CLOSE && it.messageId > readMsgs[2].messageId
            }
            assertEquals(readMsgs[2].messageId + 2L, closeAfterRead.messageId)
        } finally {
            server.close()
            serverThread.join(1_000)
        }
    }

    @Test
    fun smb2ClientListDirectoryContinuesPastDotAndDotDotPagesUntilNoMoreFiles() = runBlocking {
        val audioBytes = ByteArray(1024) { 1 }
        val server = LoopbackSmb2Server(
            expectedUser = "nasuser",
            expectedPassword = "naspassword",
            audioFileBytes = audioBytes,
            lrcFileBytes = ByteArray(0)
        )
        val serverThread = thread(isDaemon = true) { server.serve() }
        try {
            val client = Smb2Client("127.0.0.1", server.port)
            client.connectAndAuthenticate("", "nasuser", "naspassword")

            val pagedEntries = client.listDirectory("Music", "DotDotPaged")
            assertEquals(
                listOf("Track 1.flac", "Track 1.lrc", "Track 2.wav"),
                pagedEntries.map { it.name }.sorted()
            )

            // Broken server returning STATUS_SUCCESS with empty output buffer breaks cleanly
            val emptyBrokenEntries = client.listDirectory("Music", "EmptyBroken")
            assertTrue(emptyBrokenEntries.isEmpty())

            client.close()
            assertEquals(0, server.messageIdViolations.get())
        } finally {
            server.close()
            serverThread.join(1_000)
        }
    }

    private class LoopbackSmb2Server(
        private val expectedUser: String,
        private val expectedPassword: String,
        private val audioFileBytes: ByteArray,
        private val lrcFileBytes: ByteArray
    ) {
        data class ObservedRequest(val command: Short, val messageId: Long, val creditCharge: Int)

        private val serverSocket = ServerSocket(0)
        val port: Int get() = serverSocket.localPort
        val readRequests = AtomicInteger(0)
        val messageIdViolations = AtomicInteger(0)
        val recordedRequests: MutableList<ObservedRequest> = java.util.Collections.synchronizedList(mutableListOf())
        @Volatile private var running = true
        private val serverChallenge = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88.toByte())

        fun serve() {
            while (running) {
                val sock = try {
                    serverSocket.accept()
                } catch (_: Exception) {
                    break
                }
                thread(isDaemon = true) {
                    sock.use { s ->
                        val inp = DataInputStream(s.getInputStream())
                        val out = s.getOutputStream()
                        var authenticated = false
                        var sessionKey = ByteArray(16)
                        var dialect = Smb2Protocol.DIALECT_0210
                        val openFiles = HashMap<Long, ByteArray>()
                        val openPaths = HashMap<Long, String>()
                        val dirPagesServed = HashMap<Long, Int>()
                        var nextHandle = 100L
                        var expectedMessageId = 0L

                        while (running) {
                            val nb = ByteArray(4)
                            try {
                                inp.readFully(nb)
                            } catch (_: EOFException) {
                                break
                            } catch (_: Exception) {
                                break
                            }
                            val len = ((nb[1].toInt() and 0xFF) shl 16) or
                                ((nb[2].toInt() and 0xFF) shl 8) or
                                (nb[3].toInt() and 0xFF)
                            val req = ByteArray(len)
                            inp.readFully(req)
                            val hdr = Smb2Protocol.parseHeader(req)
                            val creditCharge = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN)
                                .getShort(6).toInt() and 0xFFFF
                            recordedRequests += ObservedRequest(hdr.command, hdr.messageId, creditCharge)
                            if (hdr.messageId != expectedMessageId) {
                                messageIdViolations.incrementAndGet()
                            }
                            expectedMessageId = hdr.messageId + creditCharge.coerceAtLeast(1)

                            val (status, respBody, respTreeId, respSessionId) = when (hdr.command) {
                                Smb2Protocol.CMD_NEGOTIATE -> {
                                    dialect = Smb2Protocol.DIALECT_0210
                                    val body = ByteBuffer.allocate(65).order(ByteOrder.LITTLE_ENDIAN).apply {
                                        putShort(65)
                                        putShort(Smb2Protocol.SECURITY_SIGNING_ENABLED.toShort())
                                        putShort(dialect)
                                        putShort(0)
                                        put(ByteArray(16)) // ServerGuid
                                        putInt(Smb2Protocol.GLOBAL_CAP_LARGE_MTU)
                                        putInt(1048576) // maxTransact
                                        putInt(1048576) // maxRead
                                        putInt(1048576) // maxWrite
                                        putLong(0L); putLong(0L)
                                        putShort(0) // secOffset
                                        putShort(0) // secLen
                                        putInt(0)
                                    }.array()
                                    Quad(Smb2Protocol.STATUS_SUCCESS, body, 0, 0L)
                                }

                                Smb2Protocol.CMD_SESSION_SETUP -> {
                                    val buf = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN)
                                    val secOff = buf.getShort(Smb2Protocol.HEADER_SIZE + 12).toInt() and 0xFFFF
                                    val secLen = buf.getShort(Smb2Protocol.HEADER_SIZE + 14).toInt() and 0xFFFF
                                    val secBuf = req.copyOfRange(secOff, secOff + secLen)
                                    val ntlm = SmbCrypto.unwrapNtlmToken(secBuf)!!
                                    val msgType = ByteBuffer.wrap(ntlm).order(ByteOrder.LITTLE_ENDIAN).getInt(8)
                                    if (msgType == 1) {
                                        val type2 = buildType2(serverChallenge)
                                        val token = SmbCrypto.wrapSpnegoNegTokenResp(type2)
                                        val body = ByteBuffer.allocate(8 + token.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                                            putShort(9)
                                            putShort(0)
                                            putShort((Smb2Protocol.HEADER_SIZE + 8).toShort())
                                            putShort(token.size.toShort())
                                            put(token)
                                        }.array()
                                        Quad(Smb2Protocol.STATUS_MORE_PROCESSING_REQUIRED, body, 0, 0x10001L)
                                    } else {
                                        val expected = SmbCrypto.buildNtlmType3(
                                            username = expectedUser,
                                            domain = "",
                                            password = expectedPassword,
                                            type2 = SmbCrypto.NtlmType2(serverChallenge, SmbCrypto.NTLMSSP_NEGOTIATE_UNICODE, ByteArray(0)),
                                            clientChallenge = extractClientChallenge(ntlm),
                                            timestampFileTime = extractClientTimestamp(ntlm)
                                        )
                                        val ntProofActual = extractNtProof(ntlm)
                                        val ntProofExpected = extractNtProof(expected.message)
                                        if (ntProofActual.contentEquals(ntProofExpected)) {
                                            authenticated = true
                                            sessionKey = expected.sessionBaseKey
                                            val body = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
                                                putShort(9)
                                                putShort(0)
                                                putShort(0)
                                                putShort(0)
                                            }.array()
                                            Quad(Smb2Protocol.STATUS_SUCCESS, body, 0, 0x10001L)
                                        } else {
                                            Quad(Smb2Protocol.STATUS_LOGON_FAILURE, ByteArray(9), 0, 0x10001L)
                                        }
                                    }
                                }

                                Smb2Protocol.CMD_TREE_CONNECT -> {
                                    if (!authenticated) {
                                        Quad(Smb2Protocol.STATUS_ACCESS_DENIED, ByteArray(9), 0, hdr.sessionId)
                                    } else {
                                        val body = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply {
                                            putShort(16)
                                            put(1) // Disk
                                            put(0)
                                            putInt(0)
                                            putInt(0)
                                            putInt(0x001F01FF)
                                        }.array()
                                        Quad(Smb2Protocol.STATUS_SUCCESS, body, 1, hdr.sessionId)
                                    }
                                }

                                Smb2Protocol.CMD_CREATE -> {
                                    val buf = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN)
                                    val nameOff = buf.getShort(Smb2Protocol.HEADER_SIZE + 44).toInt() and 0xFFFF
                                    val nameLen = buf.getShort(Smb2Protocol.HEADER_SIZE + 46).toInt() and 0xFFFF
                                    val path = if (nameLen > 0) {
                                        String(req, nameOff, nameLen, Charsets.UTF_16LE)
                                    } else ""
                                    val content = when (path) {
                                        "", "Albums", "DotDotPaged", "EmptyBroken" -> ByteArray(0)
                                        "Albums\\Blue Quartet - Night Train.flac" -> audioFileBytes
                                        "Albums\\Blue Quartet - Night Train.lrc" -> lrcFileBytes
                                        else -> null
                                    }
                                    if (content == null) {
                                        Quad(Smb2Protocol.STATUS_OBJECT_NAME_NOT_FOUND, ByteArray(9), hdr.treeId, hdr.sessionId)
                                    } else {
                                        val fid = nextHandle++
                                        openFiles[fid] = content
                                        openPaths[fid] = path
                                        val isDir = path == "" || path == "Albums" || path == "DotDotPaged" || path == "EmptyBroken"
                                        val body = ByteBuffer.allocate(89).order(ByteOrder.LITTLE_ENDIAN).apply {
                                            putShort(89)
                                            put(0); put(0) // OplockLevel, Flags
                                            putInt(1)      // CreateAction (FILE_OPENED)
                                            putLong(0L)    // CreationTime (off+8)
                                            putLong(0L)    // LastAccessTime (off+16)
                                            putLong(777L)  // LastWriteTime (off+24)
                                            putLong(0L)    // ChangeTime (off+32)
                                            putLong(content.size.toLong()) // AllocationSize (off+40)
                                            putLong(content.size.toLong()) // EndOfFile (off+48)
                                            putInt(if (isDir) Smb2Protocol.FILE_ATTRIBUTE_DIRECTORY else 0) // FileAttributes (off+56)
                                            putInt(0)      // Reserved2 (off+60)
                                            putLong(fid)   // Persistent FileId (off+64)
                                            putLong(fid)   // Volatile FileId (off+72)
                                            putInt(0); putInt(0) // CreateContextsOffset/Length (off+80,84)
                                            put(0)         // Buffer (off+88)
                                        }.array()
                                        Quad(Smb2Protocol.STATUS_SUCCESS, body, hdr.treeId, hdr.sessionId)
                                    }
                                }

                                Smb2Protocol.CMD_QUERY_DIRECTORY -> {
                                    val buf = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN)
                                    val flags = req[Smb2Protocol.HEADER_SIZE + 3]
                                    val fid = buf.getLong(Smb2Protocol.HEADER_SIZE + 8)
                                    val dirPath = openPaths[fid].orEmpty()
                                    val restart = (flags.toInt() and Smb2Protocol.SMB2_RESTART_SCANS.toInt()) != 0
                                    val pageIndex = if (restart) 0 else (dirPagesServed[fid] ?: 0)
                                    dirPagesServed[fid] = pageIndex + 1

                                    when {
                                        dirPath == "EmptyBroken" -> {
                                            val body = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
                                                putShort(9)
                                                putShort(0)
                                                putInt(0) // empty output buffer
                                            }.array()
                                            Quad(Smb2Protocol.STATUS_SUCCESS, body, hdr.treeId, hdr.sessionId)
                                        }
                                        dirPath == "DotDotPaged" -> {
                                            when (pageIndex) {
                                                0 -> {
                                                    val dirBlob = encodeDirEntries(
                                                        listOf(
                                                            Smb2Protocol.DirEntry(".", true, 0L, 100L),
                                                            Smb2Protocol.DirEntry("..", true, 0L, 100L)
                                                        )
                                                    )
                                                    val body = ByteBuffer.allocate(8 + dirBlob.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                                                        putShort(9)
                                                        putShort((Smb2Protocol.HEADER_SIZE + 8).toShort())
                                                        putInt(dirBlob.size)
                                                        put(dirBlob)
                                                    }.array()
                                                    Quad(Smb2Protocol.STATUS_SUCCESS, body, hdr.treeId, hdr.sessionId)
                                                }
                                                1 -> {
                                                    val dirBlob = encodeDirEntries(
                                                        listOf(
                                                            Smb2Protocol.DirEntry("Track 1.flac", false, 4096L, 200L),
                                                            Smb2Protocol.DirEntry("Track 2.wav", false, 8192L, 200L),
                                                            Smb2Protocol.DirEntry("Track 1.lrc", false, 128L, 200L)
                                                        )
                                                    )
                                                    val body = ByteBuffer.allocate(8 + dirBlob.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                                                        putShort(9)
                                                        putShort((Smb2Protocol.HEADER_SIZE + 8).toShort())
                                                        putInt(dirBlob.size)
                                                        put(dirBlob)
                                                    }.array()
                                                    Quad(Smb2Protocol.STATUS_SUCCESS, body, hdr.treeId, hdr.sessionId)
                                                }
                                                else -> Quad(Smb2Protocol.STATUS_NO_MORE_FILES, ByteArray(9), hdr.treeId, hdr.sessionId)
                                            }
                                        }
                                        !restart -> {
                                            Quad(Smb2Protocol.STATUS_NO_MORE_FILES, ByteArray(9), hdr.treeId, hdr.sessionId)
                                        }
                                        else -> {
                                            val entries = if (dirPath == "") {
                                                listOf(Smb2Protocol.DirEntry("Albums", true, 0L, 100L))
                                            } else {
                                                listOf(
                                                    Smb2Protocol.DirEntry("Blue Quartet - Night Train.flac", false, audioFileBytes.size.toLong(), 777L),
                                                    Smb2Protocol.DirEntry("Blue Quartet - Night Train.lrc", false, lrcFileBytes.size.toLong(), 777L)
                                                )
                                            }
                                            val dirBlob = encodeDirEntries(entries)
                                            val body = ByteBuffer.allocate(8 + dirBlob.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                                                putShort(9)
                                                putShort((Smb2Protocol.HEADER_SIZE + 8).toShort())
                                                putInt(dirBlob.size)
                                                put(dirBlob)
                                            }.array()
                                            Quad(Smb2Protocol.STATUS_SUCCESS, body, hdr.treeId, hdr.sessionId)
                                        }
                                    }
                                }

                                Smb2Protocol.CMD_READ -> {
                                    readRequests.incrementAndGet()
                                    val buf = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN)
                                    val readLen = buf.getInt(Smb2Protocol.HEADER_SIZE + 4)
                                    val offset = buf.getLong(Smb2Protocol.HEADER_SIZE + 8)
                                    val fid = buf.getLong(Smb2Protocol.HEADER_SIZE + 16)
                                    val data = openFiles[fid] ?: ByteArray(0)
                                    if (offset >= data.size) {
                                        Quad(Smb2Protocol.STATUS_END_OF_FILE, ByteArray(9), hdr.treeId, hdr.sessionId)
                                    } else {
                                        val count = minOf(readLen, data.size - offset.toInt())
                                        val body = ByteBuffer.allocate(16 + count).order(ByteOrder.LITTLE_ENDIAN).apply {
                                            putShort(17)
                                            put((Smb2Protocol.HEADER_SIZE + 16).toByte())
                                            put(0)
                                            putInt(count)
                                            putInt(0)
                                            putInt(0)
                                            put(data, offset.toInt(), count)
                                        }.array()
                                        Quad(Smb2Protocol.STATUS_SUCCESS, body, hdr.treeId, hdr.sessionId)
                                    }
                                }

                                Smb2Protocol.CMD_CLOSE -> {
                                    val buf = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN)
                                    val fid = buf.getLong(Smb2Protocol.HEADER_SIZE + 8)
                                    openFiles.remove(fid)
                                    val body = ByteBuffer.allocate(60).order(ByteOrder.LITTLE_ENDIAN).apply {
                                        putShort(60)
                                    }.array()
                                    Quad(Smb2Protocol.STATUS_SUCCESS, body, hdr.treeId, hdr.sessionId)
                                }

                                else -> {
                                    Quad(Smb2Protocol.STATUS_SUCCESS, ByteArray(4), hdr.treeId, hdr.sessionId)
                                }
                            }

                            val resp = ByteArray(Smb2Protocol.HEADER_SIZE + respBody.size)
                            val rBuf = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN)
                            rBuf.put(Smb2Protocol.PROTOCOL_ID)
                            rBuf.putShort(Smb2Protocol.HEADER_SIZE.toShort())
                            rBuf.putShort(1)
                            rBuf.putInt(status)
                            rBuf.putShort(hdr.command)
                            rBuf.putShort(64)
                            rBuf.putInt(Smb2Protocol.FLAGS_SERVER_TO_REDIR)
                            rBuf.putInt(0)
                            rBuf.putLong(hdr.messageId)
                            rBuf.putInt(0)
                            rBuf.putInt(respTreeId)
                            rBuf.putLong(respSessionId)
                            respBody.copyInto(resp, Smb2Protocol.HEADER_SIZE)

                            val nbResp = byteArrayOf(
                                0x00,
                                ((resp.size ushr 16) and 0xFF).toByte(),
                                ((resp.size ushr 8) and 0xFF).toByte(),
                                (resp.size and 0xFF).toByte()
                            )
                            out.write(nbResp)
                            out.write(resp)
                            out.flush()
                        }
                    }
                }
            }
        }

        fun close() {
            running = false
            runCatching { serverSocket.close() }
        }

        private data class Quad(val status: Int, val body: ByteArray, val treeId: Int, val sessionId: Long)

        private fun buildType2(challenge: ByteArray): ByteArray {
            val buf = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
            buf.put("NTLMSSP\u0000".toByteArray(Charsets.US_ASCII))
            buf.putInt(2)
            buf.putShort(0); buf.putShort(0); buf.putInt(0)
            buf.putInt(SmbCrypto.NTLMSSP_NEGOTIATE_UNICODE or SmbCrypto.NTLMSSP_NEGOTIATE_NTLM or SmbCrypto.NTLMSSP_NEGOTIATE_EXTENDED_SESSIONSECURITY)
            buf.put(challenge)
            buf.putLong(0L)
            return buf.array()
        }

        private fun extractNtProof(type3: ByteArray): ByteArray {
            val buf = ByteBuffer.wrap(type3).order(ByteOrder.LITTLE_ENDIAN)
            val ntOff = buf.getInt(24)
            return type3.copyOfRange(ntOff, ntOff + 16)
        }

        private fun extractClientTimestamp(type3: ByteArray): Long {
            val buf = ByteBuffer.wrap(type3).order(ByteOrder.LITTLE_ENDIAN)
            val ntOff = buf.getInt(24)
            return buf.getLong(ntOff + 16 + 8)
        }

        private fun extractClientChallenge(type3: ByteArray): ByteArray {
            val buf = ByteBuffer.wrap(type3).order(ByteOrder.LITTLE_ENDIAN)
            val ntOff = buf.getInt(24)
            return type3.copyOfRange(ntOff + 16 + 16, ntOff + 16 + 24)
        }

        private fun encodeDirEntries(entries: List<Smb2Protocol.DirEntry>): ByteArray {
            val blocks = entries.mapIndexed { idx, entry ->
                val nameBytes = entry.name.toByteArray(Charsets.UTF_16LE)
                val rawLen = 104 + nameBytes.size
                val paddedLen = ((rawLen + 7) / 8) * 8
                ByteBuffer.allocate(paddedLen).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putInt(if (idx == entries.lastIndex) 0 else paddedLen)
                    putInt(0) // FileIndex
                    putLong(0); putLong(0); putLong(entry.lastWriteTime); putLong(0)
                    putLong(entry.size)
                    putLong(entry.size)
                    putInt(if (entry.isDirectory) Smb2Protocol.FILE_ATTRIBUTE_DIRECTORY else 0)
                    putInt(nameBytes.size)
                    putInt(0) // EaSize
                    put(0); put(0) // ShortNameLength, Reserved1
                    put(ByteArray(24)) // ShortName (12 WCHARs)
                    putShort(0) // Reserved2
                    putLong(0) // FileId (off+96..103)
                    put(nameBytes) // FileName (off+104)
                }.array()
            }
            val total = blocks.sumOf { it.size }
            val out = ByteArray(total)
            var off = 0
            for (b in blocks) {
                b.copyInto(out, off)
                off += b.size
            }
            return out
        }
    }
}
