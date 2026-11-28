package com.twilightecho.android.playbackhost.smb

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Pure-Kotlin SMB 2.0.2 / 2.1 / 3.0 / 3.0.2 / 3.1.1 client over TCP/445 with NTLMv2 authentication,
 * HMAC-SHA256 / AES-CMAC packet signing, directory enumeration, and random-access file reads.
 */
class Smb2Client(
    private val host: String,
    private val port: Int = DEFAULT_PORT,
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 15_000
) : Closeable {

    data class OpenSmbFile(
        val treeId: Int,
        val fileId: Smb2Protocol.FileId,
        val size: Long,
        val lastWriteTime: Long
    )

    private val lock = Any()
    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: OutputStream? = null

    private var nextMessageId = 0L
    private var sessionId = 0L
    private var dialect: Short = Smb2Protocol.DIALECT_0202
    private var serverCapabilities = 0
    private var maxReadSize = 65536
    private var signingEnabled = false
    private var signingKey: ByteArray? = null
    private val connectedTrees = LinkedHashMap<String, Int>()
    private var closed = false

    val negotiatedDialect: Short get() = dialect

    fun connectAndAuthenticate(
        domain: String,
        username: String,
        password: String
    ) {
        synchronized(lock) {
            check(!closed) { "SMB 连接已关闭" }
            val sock = Socket()
            sock.tcpNoDelay = true
            sock.soTimeout = readTimeoutMs
            sock.connect(InetSocketAddress(host, port), connectTimeoutMs)
            socket = sock
            input = DataInputStream(BufferedInputStream(sock.getInputStream(), 65536))
            output = sock.getOutputStream()

            // 1. NEGOTIATE
            val negPacket = Smb2Protocol.buildPacket(
                command = Smb2Protocol.CMD_NEGOTIATE,
                messageId = allocateMessageId(),
                sessionId = 0L,
                treeId = 0,
                body = Smb2Protocol.buildNegotiateBody()
            )
            var preauthHash = ByteArray(64)
            preauthHash = updatePreauthHash(preauthHash, negPacket)
            val negRespPacket = sendAndReceiveRaw(negPacket)
            val negHeader = Smb2Protocol.parseHeader(negRespPacket)
            checkStatus(negHeader.status, "SMB 协议协商失败")
            preauthHash = updatePreauthHash(preauthHash, negRespPacket)

            val neg = Smb2Protocol.parseNegotiateResponse(negRespPacket)
            dialect = neg.dialectRevision
            serverCapabilities = neg.capabilities
            maxReadSize = neg.maxReadSize.coerceIn(4096, 1024 * 1024)
            val useSpnego = neg.securityBuffer.isEmpty() || (neg.securityBuffer[0].toInt() and 0xFF) == 0x60

            // 2. SESSION_SETUP Type 1
            val type1 = SmbCrypto.buildNtlmType1()
            val secToken1 = if (useSpnego) SmbCrypto.wrapSpnegoNegTokenInit(type1) else type1
            val ss1Packet = Smb2Protocol.buildPacket(
                command = Smb2Protocol.CMD_SESSION_SETUP,
                messageId = allocateMessageId(),
                sessionId = 0L,
                treeId = 0,
                body = Smb2Protocol.buildSessionSetupBody(secToken1)
            )
            preauthHash = updatePreauthHash(preauthHash, ss1Packet)
            val ss1RespPacket = sendAndReceiveRaw(ss1Packet)
            val ss1Header = Smb2Protocol.parseHeader(ss1RespPacket)
            if (ss1Header.status != Smb2Protocol.STATUS_MORE_PROCESSING_REQUIRED &&
                ss1Header.status != Smb2Protocol.STATUS_SUCCESS
            ) {
                checkStatus(ss1Header.status, "SMB 认证初始化失败")
            }
            preauthHash = updatePreauthHash(preauthHash, ss1RespPacket)
            val ss1 = Smb2Protocol.parseSessionSetupResponse(ss1RespPacket, ss1Header)
            sessionId = ss1.sessionId

            if (ss1Header.status == Smb2Protocol.STATUS_MORE_PROCESSING_REQUIRED) {
                // 3. SESSION_SETUP Type 3
                val type2 = SmbCrypto.parseNtlmType2(ss1.securityBuffer)
                val type3Result = SmbCrypto.buildNtlmType3(
                    username = username,
                    domain = domain,
                    password = password,
                    type2 = type2
                )
                val secToken3 = if (useSpnego) {
                    SmbCrypto.wrapSpnegoNegTokenResp(type3Result.message)
                } else {
                    type3Result.message
                }
                val ss2Packet = Smb2Protocol.buildPacket(
                    command = Smb2Protocol.CMD_SESSION_SETUP,
                    messageId = allocateMessageId(),
                    sessionId = sessionId,
                    treeId = 0,
                    body = Smb2Protocol.buildSessionSetupBody(secToken3)
                )
                preauthHash = updatePreauthHash(preauthHash, ss2Packet)
                val ss2RespPacket = sendAndReceiveRaw(ss2Packet)
                val ss2Header = Smb2Protocol.parseHeader(ss2RespPacket)
                checkStatus(ss2Header.status, "SMB 用户名或密码验证失败")
                val ss2 = Smb2Protocol.parseSessionSetupResponse(ss2RespPacket, ss2Header)
                sessionId = ss2.sessionId

                val isGuestOrNull = (ss2.sessionFlags and (Smb2Protocol.SESSION_FLAG_IS_GUEST or Smb2Protocol.SESSION_FLAG_IS_NULL)) != 0
                val requireEncrypt = (ss2.sessionFlags and Smb2Protocol.SESSION_FLAG_ENCRYPT_DATA) != 0
                if (requireEncrypt) {
                    throw IOException("服务器强制要求 SMB3 加密传输，请在 NAS/共享设置中关闭强制加密或启用 SMB 2.1")
                }
                val serverRequiresSigning = (neg.securityMode and Smb2Protocol.SECURITY_SIGNING_REQUIRED) != 0
                if (!isGuestOrNull && username.isNotBlank() && type3Result.sessionBaseKey.any { it != 0.toByte() }) {
                    signingKey = deriveSigningKey(dialect, type3Result.sessionBaseKey, preauthHash)
                    signingEnabled = serverRequiresSigning || (neg.securityMode and Smb2Protocol.SECURITY_SIGNING_ENABLED) != 0
                }
            }
        }
    }

    fun connectTree(share: String): Int {
        synchronized(lock) {
            val cleanShare = share.trim('\\', '/')
            connectedTrees[cleanShare]?.let { return it }
            val unc = "\\\\$host\\$cleanShare"
            val packet = buildSignedPacket(
                command = Smb2Protocol.CMD_TREE_CONNECT,
                treeId = 0,
                body = Smb2Protocol.buildTreeConnectBody(unc)
            )
            val resp = sendAndReceiveRaw(packet)
            val header = Smb2Protocol.parseHeader(resp)
            if (header.status == Smb2Protocol.STATUS_ACCESS_DENIED) {
                throw IOException("无权访问共享目录 \"$cleanShare\"（若服务器要求 SMB3 加密，请允许未加密连接）")
            }
            checkStatus(header.status, "无法连接 SMB 共享 \"$cleanShare\"")
            connectedTrees[cleanShare] = header.treeId
            return header.treeId
        }
    }

    fun listShares(): List<String> {
        synchronized(lock) {
            val ipcTreeId = connectTree("IPC$")
            val createPacket = buildSignedPacket(
                command = Smb2Protocol.CMD_CREATE,
                treeId = ipcTreeId,
                body = Smb2Protocol.buildCreateBody(
                    path = "srvsvc",
                    desiredAccess = Smb2Protocol.ACCESS_PIPE_RW,
                    shareAccess = Smb2Protocol.FILE_SHARE_READ or Smb2Protocol.FILE_SHARE_WRITE,
                    createOptions = Smb2Protocol.FILE_NON_DIRECTORY_FILE
                )
            )
            val createResp = sendAndReceiveRaw(createPacket)
            val createHeader = Smb2Protocol.parseHeader(createResp)
            checkStatus(createHeader.status, "无法枚举 SMB 共享列表")
            val pipeId = Smb2Protocol.parseCreateResponse(createResp).fileId
            try {
                // 1. DCE/RPC Bind
                val bindPacket = buildSignedPacket(
                    command = Smb2Protocol.CMD_IOCTL,
                    treeId = ipcTreeId,
                    body = Smb2Protocol.buildIoctlBody(
                        ctlCode = Smb2Protocol.FSCTL_PIPE_TRANSCEIVE,
                        fileId = pipeId,
                        input = Smb2Protocol.buildSrvsvcBindPdu(callId = 1)
                    )
                )
                val bindResp = sendAndReceiveRaw(bindPacket)
                checkStatus(Smb2Protocol.parseHeader(bindResp).status, "SRVSVC Bind 失败")

                // 2. NetShareEnumAll
                val enumPacket = buildSignedPacket(
                    command = Smb2Protocol.CMD_IOCTL,
                    treeId = ipcTreeId,
                    body = Smb2Protocol.buildIoctlBody(
                        ctlCode = Smb2Protocol.FSCTL_PIPE_TRANSCEIVE,
                        fileId = pipeId,
                        input = Smb2Protocol.buildNetShareEnumAllPdu(host, callId = 2)
                    )
                )
                val enumResp = sendAndReceiveRaw(enumPacket)
                val enumHeader = Smb2Protocol.parseHeader(enumResp)
                checkStatus(enumHeader.status, "枚举 SMB 共享失败")
                val payload = Smb2Protocol.parseIoctlResponse(enumResp)
                return Smb2Protocol.parseNetShareEnumAllResponse(payload)
            } finally {
                runCatching { closeHandle(ipcTreeId, pipeId) }
            }
        }
    }

    fun listDirectory(share: String, relativePath: String = ""): List<Smb2Protocol.DirEntry> {
        synchronized(lock) {
            val treeId = connectTree(share)
            val smbPath = toSmbPath(relativePath)
            val createPacket = buildSignedPacket(
                command = Smb2Protocol.CMD_CREATE,
                treeId = treeId,
                body = Smb2Protocol.buildCreateBody(
                    path = smbPath,
                    desiredAccess = Smb2Protocol.ACCESS_DIR_LIST,
                    shareAccess = Smb2Protocol.FILE_SHARE_READ or Smb2Protocol.FILE_SHARE_WRITE or Smb2Protocol.FILE_SHARE_DELETE,
                    createOptions = Smb2Protocol.FILE_DIRECTORY_FILE
                )
            )
            val createResp = sendAndReceiveRaw(createPacket)
            val createHeader = Smb2Protocol.parseHeader(createResp)
            checkStatus(createHeader.status, "无法打开目录 \"${relativePath.ifBlank { "/" }}\"")
            val dirId = Smb2Protocol.parseCreateResponse(createResp).fileId

            val result = mutableListOf<Smb2Protocol.DirEntry>()
            try {
                var flags = Smb2Protocol.SMB2_RESTART_SCANS
                while (true) {
                    val qdPacket = buildSignedPacket(
                        command = Smb2Protocol.CMD_QUERY_DIRECTORY,
                        treeId = treeId,
                        body = Smb2Protocol.buildQueryDirectoryBody(dirId, "*", flags)
                    )
                    flags = 0
                    val qdResp = sendAndReceiveRaw(qdPacket)
                    val qdHeader = Smb2Protocol.parseHeader(qdResp)
                    if (qdHeader.status == Smb2Protocol.STATUS_NO_MORE_FILES ||
                        qdHeader.status == Smb2Protocol.STATUS_NO_SUCH_FILE
                    ) break
                    checkStatus(qdHeader.status, "读取目录列表失败")
                    if (!Smb2Protocol.hasQueryDirectoryPayload(qdResp)) break
                    val page = Smb2Protocol.parseQueryDirectoryResponse(qdResp)
                    result += page
                }
            } finally {
                runCatching { closeHandle(treeId, dirId) }
            }
            return result
        }
    }

    fun openFile(share: String, relativePath: String): OpenSmbFile {
        synchronized(lock) {
            val treeId = connectTree(share)
            val smbPath = toSmbPath(relativePath)
            val createPacket = buildSignedPacket(
                command = Smb2Protocol.CMD_CREATE,
                treeId = treeId,
                body = Smb2Protocol.buildCreateBody(
                    path = smbPath,
                    desiredAccess = Smb2Protocol.ACCESS_FILE_READ,
                    shareAccess = Smb2Protocol.FILE_SHARE_READ or Smb2Protocol.FILE_SHARE_WRITE or Smb2Protocol.FILE_SHARE_DELETE,
                    createOptions = Smb2Protocol.FILE_NON_DIRECTORY_FILE
                )
            )
            val resp = sendAndReceiveRaw(createPacket)
            val header = Smb2Protocol.parseHeader(resp)
            checkStatus(header.status, "无法打开 SMB 文件 \"$relativePath\"")
            val info = Smb2Protocol.parseCreateResponse(resp)
            return OpenSmbFile(treeId, info.fileId, info.endOfFile, info.lastWriteTime)
        }
    }

    fun readAt(file: OpenSmbFile, offset: Long, length: Int): ByteArray {
        if (length <= 0 || offset >= file.size) return ByteArray(0)
        synchronized(lock) {
            val largeMtu = (serverCapabilities and Smb2Protocol.GLOBAL_CAP_LARGE_MTU) != 0
            val maxChunk = if (largeMtu) minOf(maxReadSize, 256 * 1024) else minOf(maxReadSize, 65536)
            val targetLen = minOf(length.toLong(), file.size - offset).toInt()
            val out = ByteArray(targetLen)
            var totalRead = 0
            while (totalRead < targetLen) {
                val reqLen = minOf(maxChunk, targetLen - totalRead)
                val creditCharge = if (largeMtu) ((reqLen + 65535) / 65536).coerceAtLeast(1) else 1
                val readPacket = buildSignedPacket(
                    command = Smb2Protocol.CMD_READ,
                    treeId = file.treeId,
                    body = Smb2Protocol.buildReadBody(file.fileId, offset + totalRead, reqLen),
                    creditCharge = creditCharge
                )
                val resp = sendAndReceiveRaw(readPacket)
                val header = Smb2Protocol.parseHeader(resp)
                if (header.status == Smb2Protocol.STATUS_END_OF_FILE) break
                checkStatus(header.status, "读取 SMB 文件失败")
                val chunk = Smb2Protocol.parseReadResponse(resp)
                if (chunk.isEmpty()) break
                chunk.copyInto(out, totalRead, 0, minOf(chunk.size, targetLen - totalRead))
                totalRead += minOf(chunk.size, targetLen - totalRead)
            }
            return if (totalRead == targetLen) out else out.copyOf(totalRead)
        }
    }

    fun closeFile(file: OpenSmbFile) {
        synchronized(lock) {
            if (closed) return
            runCatching { closeHandle(file.treeId, file.fileId) }
        }
    }

    private fun closeHandle(treeId: Int, fileId: Smb2Protocol.FileId) {
        val packet = buildSignedPacket(
            command = Smb2Protocol.CMD_CLOSE,
            treeId = treeId,
            body = Smb2Protocol.buildCloseBody(fileId)
        )
        val resp = sendAndReceiveRaw(packet)
        Smb2Protocol.parseHeader(resp)
    }

    private fun allocateMessageId(creditCharge: Int = 1): Long {
        val id = nextMessageId
        nextMessageId += creditCharge.coerceAtLeast(1)
        return id
    }

    private fun buildSignedPacket(
        command: Short,
        treeId: Int,
        body: ByteArray,
        creditCharge: Int = 1
    ): ByteArray {
        val sign = signingEnabled && signingKey != null
        val packet = Smb2Protocol.buildPacket(
            command = command,
            messageId = allocateMessageId(creditCharge),
            sessionId = sessionId,
            treeId = treeId,
            body = body,
            creditCharge = creditCharge,
            flags = if (sign) Smb2Protocol.FLAGS_SIGNED else 0
        )
        if (sign) {
            val key = signingKey!!
            val sig = if (dialect.toInt() >= 0x0300) {
                SmbCrypto.aesCmac(key, packet)
            } else {
                SmbCrypto.hmacSha256(key, packet).copyOf(16)
            }
            sig.copyInto(packet, 48, 0, 16)
        }
        return packet
    }

    private fun sendAndReceiveRaw(packet: ByteArray): ByteArray {
        val out = output ?: throw IOException("SMB 连接未建立")
        val inp = input ?: throw IOException("SMB 输入流未就绪")
        val len = packet.size
        val nbHeader = byteArrayOf(
            0x00,
            ((len ushr 16) and 0xFF).toByte(),
            ((len ushr 8) and 0xFF).toByte(),
            (len and 0xFF).toByte()
        )
        out.write(nbHeader)
        out.write(packet)
        out.flush()

        while (true) {
            val respLenHeader = ByteArray(4)
            inp.readFully(respLenHeader)
            val payloadLen = ((respLenHeader[1].toInt() and 0xFF) shl 16) or
                ((respLenHeader[2].toInt() and 0xFF) shl 8) or
                (respLenHeader[3].toInt() and 0xFF)
            if (payloadLen <= 0 || payloadLen > 16 * 1024 * 1024) {
                throw IOException("SMB 响应帧长度异常 ($payloadLen)")
            }
            val resp = ByteArray(payloadLen)
            inp.readFully(resp)
            val header = Smb2Protocol.parseHeader(resp)
            if (header.status == Smb2Protocol.STATUS_PENDING &&
                (header.flags and Smb2Protocol.FLAGS_ASYNC_COMMAND) != 0
            ) {
                continue
            }
            return resp
        }
    }

    private fun deriveSigningKey(dialect: Short, sessionBaseKey: ByteArray, preauthHash: ByteArray): ByteArray {
        val ki = sessionBaseKey.copyOf(16)
        return when (dialect) {
            Smb2Protocol.DIALECT_0300, Smb2Protocol.DIALECT_0302 -> {
                SmbCrypto.kdfCounterMode(
                    ki = ki,
                    label = "SMB2AESCMAC\u0000".toByteArray(Charsets.US_ASCII),
                    context = "SmbSign\u0000".toByteArray(Charsets.US_ASCII)
                )
            }
            Smb2Protocol.DIALECT_0311 -> {
                SmbCrypto.kdfCounterMode(
                    ki = ki,
                    label = "SMBSigningKey\u0000".toByteArray(Charsets.US_ASCII),
                    context = preauthHash
                )
            }
            else -> ki
        }
    }

    private fun updatePreauthHash(current: ByteArray, message: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-512")
        md.update(current)
        md.update(message)
        return md.digest()
    }

    private fun checkStatus(status: Int, prefix: String) {
        if (status == Smb2Protocol.STATUS_SUCCESS) return
        val detail = when (status) {
            Smb2Protocol.STATUS_LOGON_FAILURE -> "用户名或密码错误"
            Smb2Protocol.STATUS_ACCESS_DENIED -> "权限不足"
            Smb2Protocol.STATUS_OBJECT_NAME_NOT_FOUND,
            Smb2Protocol.STATUS_OBJECT_PATH_NOT_FOUND -> "路径或文件不存在"
            Smb2Protocol.STATUS_BAD_NETWORK_NAME -> "共享名称不存在"
            else -> "错误码 0x${status.toUInt().toString(16)}"
        }
        throw IOException("$prefix ($detail)")
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching {
                if (sessionId != 0L && output != null) {
                    for ((_, tid) in connectedTrees) {
                        val td = buildSignedPacket(Smb2Protocol.CMD_TREE_DISCONNECT, tid, Smb2Protocol.buildEmpty4Body())
                        sendAndReceiveRaw(td)
                    }
                    val logoff = buildSignedPacket(Smb2Protocol.CMD_LOGOFF, 0, Smb2Protocol.buildEmpty4Body())
                    sendAndReceiveRaw(logoff)
                }
            }
            connectedTrees.clear()
            runCatching { input?.close() }
            runCatching { output?.close() }
            runCatching { socket?.close() }
            input = null
            output = null
            socket = null
        }
    }

    companion object {
        const val DEFAULT_PORT = 445

        internal fun toSmbPath(relativePath: String): String =
            relativePath.trim('/', '\\').replace('/', '\\')
    }
}
