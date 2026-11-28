package com.twilightecho.android.playbackhost.smb

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * SMB2/3 wire protocol structures, builders, and parsers (MS-SMB2).
 */
object Smb2Protocol {

    const val HEADER_SIZE = 64
    val PROTOCOL_ID = byteArrayOf(0xFE.toByte(), 'S'.code.toByte(), 'M'.code.toByte(), 'B'.code.toByte())

    // Commands
    const val CMD_NEGOTIATE: Short = 0x0000
    const val CMD_SESSION_SETUP: Short = 0x0001
    const val CMD_LOGOFF: Short = 0x0002
    const val CMD_TREE_CONNECT: Short = 0x0003
    const val CMD_TREE_DISCONNECT: Short = 0x0004
    const val CMD_CREATE: Short = 0x0005
    const val CMD_CLOSE: Short = 0x0006
    const val CMD_READ: Short = 0x0008
    const val CMD_IOCTL: Short = 0x000B
    const val CMD_QUERY_DIRECTORY: Short = 0x000E

    // Dialects
    const val DIALECT_0202: Short = 0x0202
    const val DIALECT_0210: Short = 0x0210
    const val DIALECT_0300: Short = 0x0300
    const val DIALECT_0302: Short = 0x0302
    const val DIALECT_0311: Short = 0x0311

    // Header flags
    const val FLAGS_SERVER_TO_REDIR = 0x00000001
    const val FLAGS_ASYNC_COMMAND = 0x00000002
    const val FLAGS_SIGNED = 0x00000008

    // Capabilities & Security Mode
    const val SECURITY_SIGNING_ENABLED = 0x0001
    const val SECURITY_SIGNING_REQUIRED = 0x0002
    const val GLOBAL_CAP_LARGE_MTU = 0x00000004
    const val GLOBAL_CAP_ENCRYPTION = 0x00000040

    // Session flags
    const val SESSION_FLAG_IS_GUEST = 0x0001
    const val SESSION_FLAG_IS_NULL = 0x0002
    const val SESSION_FLAG_ENCRYPT_DATA = 0x0004

    // Status codes
    const val STATUS_SUCCESS = 0x00000000
    const val STATUS_PENDING = 0x00000103
    const val STATUS_NO_MORE_FILES = 0x80000006.toInt()
    const val STATUS_NO_SUCH_FILE = 0xC000000F.toInt()
    const val STATUS_END_OF_FILE = 0xC0000011.toInt()
    const val STATUS_MORE_PROCESSING_REQUIRED = 0xC0000016.toInt()
    const val STATUS_ACCESS_DENIED = 0xC0000022.toInt()
    const val STATUS_OBJECT_NAME_NOT_FOUND = 0xC0000034.toInt()
    const val STATUS_OBJECT_PATH_NOT_FOUND = 0xC000003A.toInt()
    const val STATUS_LOGON_FAILURE = 0xC000006D.toInt()
    const val STATUS_BAD_NETWORK_NAME = 0xC00000CC.toInt()

    // File attributes & dispositions
    const val FILE_ATTRIBUTE_DIRECTORY = 0x00000010
    const val FILE_SHARE_READ = 0x00000001
    const val FILE_SHARE_WRITE = 0x00000002
    const val FILE_SHARE_DELETE = 0x00000004
    const val FILE_OPEN = 0x00000001
    const val FILE_DIRECTORY_FILE = 0x00000001
    const val FILE_NON_DIRECTORY_FILE = 0x00000040
    const val ACCESS_FILE_READ = 0x00120089 // FILE_READ_DATA | FILE_READ_EA | FILE_READ_ATTRIBUTES | READ_CONTROL | SYNCHRONIZE
    const val ACCESS_DIR_LIST = 0x00100081  // FILE_LIST_DIRECTORY | FILE_READ_ATTRIBUTES | SYNCHRONIZE
    const val ACCESS_PIPE_RW = 0x0012019F   // FILE_READ_DATA | FILE_WRITE_DATA | FILE_APPEND_DATA | FILE_READ_EA | FILE_WRITE_EA | FILE_READ_ATTRIBUTES | READ_CONTROL | SYNCHRONIZE

    // Query Directory info class
    const val FILE_ID_BOTH_DIR_INFORMATION: Byte = 0x25
    const val SMB2_RESTART_SCANS: Byte = 0x01

    // IOCTL
    const val FSCTL_PIPE_TRANSCEIVE = 0x0011C017

    data class Header(
        val status: Int,
        val command: Short,
        val creditResponse: Int,
        val flags: Int,
        val nextCommand: Int,
        val messageId: Long,
        val treeId: Int,
        val sessionId: Long,
        val signature: ByteArray
    )

    data class NegotiateResponse(
        val securityMode: Int,
        val dialectRevision: Short,
        val capabilities: Int,
        val maxTransactSize: Int,
        val maxReadSize: Int,
        val maxWriteSize: Int,
        val securityBuffer: ByteArray
    )

    data class SessionSetupResponse(
        val status: Int,
        val sessionId: Long,
        val sessionFlags: Int,
        val securityBuffer: ByteArray
    )

    data class FileId(
        val persistent: Long,
        val volatile: Long
    ) {
        fun writeTo(buf: ByteBuffer) {
            buf.putLong(persistent)
            buf.putLong(volatile)
        }
    }

    data class CreateResponse(
        val fileId: FileId,
        val endOfFile: Long,
        val lastWriteTime: Long,
        val fileAttributes: Int
    )

    data class DirEntry(
        val name: String,
        val isDirectory: Boolean,
        val size: Long,
        val lastWriteTime: Long
    )

    fun buildPacket(
        command: Short,
        messageId: Long,
        sessionId: Long,
        treeId: Int,
        body: ByteArray,
        creditCharge: Int = 1,
        creditRequest: Int = 64,
        flags: Int = 0
    ): ByteArray {
        val packet = ByteArray(HEADER_SIZE + body.size)
        val buf = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(PROTOCOL_ID)
        buf.putShort(HEADER_SIZE.toShort())
        buf.putShort(creditCharge.toShort())
        buf.putInt(0) // ChannelSequence / Reserved
        buf.putShort(command)
        buf.putShort(creditRequest.toShort())
        buf.putInt(flags)
        buf.putInt(0) // NextCommand
        buf.putLong(messageId)
        buf.putInt(0) // Reserved
        buf.putInt(treeId)
        buf.putLong(sessionId)
        // 16 zero signature bytes already zeroed
        body.copyInto(packet, HEADER_SIZE)
        return packet
    }

    fun parseHeader(packet: ByteArray): Header {
        require(packet.size >= HEADER_SIZE) { "SMB2 响应头长度不足 (${packet.size})" }
        require(
            packet[0] == PROTOCOL_ID[0] &&
                packet[1] == PROTOCOL_ID[1] &&
                packet[2] == PROTOCOL_ID[2] &&
                packet[3] == PROTOCOL_ID[3]
        ) { "无效的 SMB2 协议魔数" }
        val buf = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        return Header(
            status = buf.getInt(8),
            command = buf.getShort(12),
            creditResponse = buf.getShort(14).toInt() and 0xFFFF,
            flags = buf.getInt(16),
            nextCommand = buf.getInt(20),
            messageId = buf.getLong(24),
            treeId = buf.getInt(36),
            sessionId = buf.getLong(40),
            signature = packet.copyOfRange(48, 64)
        )
    }

    fun buildNegotiateBody(
        dialects: ShortArray = shortArrayOf(DIALECT_0202, DIALECT_0210, DIALECT_0300, DIALECT_0302, DIALECT_0311),
        clientGuid: ByteArray = ByteArray(16) { (it + 1).toByte() }
    ): ByteArray {
        val has311 = dialects.contains(DIALECT_0311)
        val dialectBytes = dialects.size * 2
        val baseLen = 36 + dialectBytes
        val alignedBaseLen = if (has311) ((baseLen + 7) / 8) * 8 else baseLen

        // Preauth Integrity Context (Type=0x0001, DataLen=38: HashAlgCount=1, SaltLen=32, SHA-512=0x0001, 32-byte salt)
        val preauthContextLen = 8 + 38
        val totalLen = if (has311) alignedBaseLen + preauthContextLen else baseLen

        val buf = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(36) // StructureSize
        buf.putShort(dialects.size.toShort())
        buf.putShort(SECURITY_SIGNING_ENABLED.toShort())
        buf.putShort(0) // Reserved
        buf.putInt(GLOBAL_CAP_LARGE_MTU) // Capabilities (omit ENCRYPTION unless negotiated)
        buf.put(clientGuid, 0, 16)
        if (has311) {
            buf.putInt(HEADER_SIZE + alignedBaseLen) // NegotiateContextOffset
            buf.putShort(1) // NegotiateContextCount
            buf.putShort(0) // Reserved2
        } else {
            buf.putLong(0L) // ClientStartTime
        }
        for (d in dialects) buf.putShort(d)
        if (has311) {
            while (buf.position() < alignedBaseLen) buf.put(0)
            // SMB2_PREAUTH_INTEGRITY_CAPABILITIES
            buf.putShort(0x0001) // ContextType
            buf.putShort(38)     // DataLength
            buf.putInt(0)        // Reserved
            buf.putShort(1)      // HashAlgorithmCount
            buf.putShort(32)     // SaltLength
            buf.putShort(0x0001) // SHA-512
            val salt = ByteArray(32) { (it * 7 + 3).toByte() }
            buf.put(salt)
        }
        return buf.array()
    }

    fun parseNegotiateResponse(packet: ByteArray): NegotiateResponse {
        require(packet.size >= HEADER_SIZE + 64) { "SMB2 NEGOTIATE 响应过短" }
        val buf = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        val off = HEADER_SIZE
        val securityMode = buf.getShort(off + 2).toInt() and 0xFFFF
        val dialect = buf.getShort(off + 4)
        val capabilities = buf.getInt(off + 24)
        val maxTransact = buf.getInt(off + 28)
        val maxRead = buf.getInt(off + 32)
        val maxWrite = buf.getInt(off + 36)
        val secOffset = buf.getShort(off + 56).toInt() and 0xFFFF
        val secLen = buf.getShort(off + 58).toInt() and 0xFFFF
        val secBuf = if (secLen > 0 && secOffset >= HEADER_SIZE && secOffset + secLen <= packet.size) {
            packet.copyOfRange(secOffset, secOffset + secLen)
        } else ByteArray(0)
        return NegotiateResponse(securityMode, dialect, capabilities, maxTransact, maxRead, maxWrite, secBuf)
    }

    fun buildSessionSetupBody(securityBuffer: ByteArray): ByteArray {
        val secOffset = HEADER_SIZE + 24
        val buf = ByteBuffer.allocate(24 + securityBuffer.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(25) // StructureSize
        buf.put(0)       // Flags
        buf.put(SECURITY_SIGNING_ENABLED.toByte())
        buf.putInt(0)    // Capabilities
        buf.putInt(0)    // Channel
        buf.putShort(secOffset.toShort())
        buf.putShort(securityBuffer.size.toShort())
        buf.putLong(0L)  // PreviousSessionId
        buf.put(securityBuffer)
        return buf.array()
    }

    fun parseSessionSetupResponse(packet: ByteArray, header: Header): SessionSetupResponse {
        require(packet.size >= HEADER_SIZE + 8) { "SMB2 SESSION_SETUP 响应过短" }
        val buf = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        val off = HEADER_SIZE
        val sessionFlags = buf.getShort(off + 2).toInt() and 0xFFFF
        val secOffset = buf.getShort(off + 4).toInt() and 0xFFFF
        val secLen = buf.getShort(off + 6).toInt() and 0xFFFF
        val secBuf = if (secLen > 0 && secOffset >= HEADER_SIZE && secOffset + secLen <= packet.size) {
            packet.copyOfRange(secOffset, secOffset + secLen)
        } else ByteArray(0)
        return SessionSetupResponse(header.status, header.sessionId, sessionFlags, secBuf)
    }

    fun buildTreeConnectBody(uncPath: String): ByteArray {
        val pathBytes = uncPath.toByteArray(Charsets.UTF_16LE)
        val pathOffset = HEADER_SIZE + 8
        val buf = ByteBuffer.allocate(8 + pathBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(9) // StructureSize
        buf.putShort(0) // Flags/Reserved
        buf.putShort(pathOffset.toShort())
        buf.putShort(pathBytes.size.toShort())
        buf.put(pathBytes)
        return buf.array()
    }

    fun buildCreateBody(
        path: String,
        desiredAccess: Int,
        shareAccess: Int,
        createOptions: Int,
        createDisposition: Int = FILE_OPEN
    ): ByteArray {
        val nameBytes = path.toByteArray(Charsets.UTF_16LE)
        val nameOffset = HEADER_SIZE + 56
        val buf = ByteBuffer.allocate(56 + maxOf(nameBytes.size, 1)).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(57) // StructureSize
        buf.put(0)       // SecurityFlags
        buf.put(0)       // RequestedOplockLevel
        buf.putInt(2)    // ImpersonationLevel (Impersonation)
        buf.putLong(0L)  // SmbCreateFlags
        buf.putLong(0L)  // Reserved
        buf.putInt(desiredAccess)
        buf.putInt(0)    // FileAttributes
        buf.putInt(shareAccess)
        buf.putInt(createDisposition)
        buf.putInt(createOptions)
        buf.putShort(if (nameBytes.isEmpty()) 0 else nameOffset.toShort())
        buf.putShort(nameBytes.size.toShort())
        buf.putInt(0)    // CreateContextsOffset
        buf.putInt(0)    // CreateContextsLength
        if (nameBytes.isNotEmpty()) buf.put(nameBytes) else buf.put(0)
        return buf.array()
    }

    fun parseCreateResponse(packet: ByteArray): CreateResponse {
        require(packet.size >= HEADER_SIZE + 88) { "SMB2 CREATE 响应过短" }
        val buf = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        val off = HEADER_SIZE
        val lastWriteTime = buf.getLong(off + 24)
        val endOfFile = buf.getLong(off + 48)
        val fileAttributes = buf.getInt(off + 56)
        val persistent = buf.getLong(off + 64)
        val volatileId = buf.getLong(off + 72)
        return CreateResponse(FileId(persistent, volatileId), endOfFile, lastWriteTime, fileAttributes)
    }

    fun buildQueryDirectoryBody(
        fileId: FileId,
        pattern: String = "*",
        flags: Byte = 0,
        outputBufferLength: Int = 65536
    ): ByteArray {
        val patBytes = pattern.toByteArray(Charsets.UTF_16LE)
        val patOffset = HEADER_SIZE + 32
        val buf = ByteBuffer.allocate(32 + patBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(33) // StructureSize
        buf.put(FILE_ID_BOTH_DIR_INFORMATION)
        buf.put(flags)
        buf.putInt(0) // FileIndex
        fileId.writeTo(buf)
        buf.putShort(patOffset.toShort())
        buf.putShort(patBytes.size.toShort())
        buf.putInt(outputBufferLength)
        buf.put(patBytes)
        return buf.array()
    }

    fun hasQueryDirectoryPayload(packet: ByteArray): Boolean {
        if (packet.size < HEADER_SIZE + 8) return false
        val buf = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        val off = HEADER_SIZE
        val outOffset = buf.getShort(off + 2).toInt() and 0xFFFF
        val outLen = buf.getInt(off + 4)
        return outLen > 0 && outOffset >= HEADER_SIZE && outOffset + outLen <= packet.size
    }

    fun parseQueryDirectoryResponse(packet: ByteArray): List<DirEntry> {
        require(packet.size >= HEADER_SIZE + 8) { "SMB2 QUERY_DIRECTORY 响应过短" }
        val buf = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        val off = HEADER_SIZE
        val outOffset = buf.getShort(off + 2).toInt() and 0xFFFF
        val outLen = buf.getInt(off + 4)
        if (outLen <= 0 || outOffset < HEADER_SIZE || outOffset + outLen > packet.size) return emptyList()

        val entries = mutableListOf<DirEntry>()
        var cursor = outOffset
        val limit = outOffset + outLen
        while (cursor + 104 <= limit) {
            val nextOffset = buf.getInt(cursor)
            val lastWriteTime = buf.getLong(cursor + 24)
            val endOfFile = buf.getLong(cursor + 40)
            val fileAttributes = buf.getInt(cursor + 56)
            val fileNameLen = buf.getInt(cursor + 60)
            val nameStart = cursor + 104
            if (fileNameLen > 0 && nameStart + fileNameLen <= limit) {
                val name = String(packet, nameStart, fileNameLen, Charsets.UTF_16LE)
                if (name != "." && name != "..") {
                    entries += DirEntry(
                        name = name,
                        isDirectory = (fileAttributes and FILE_ATTRIBUTE_DIRECTORY) != 0,
                        size = endOfFile.coerceAtLeast(0L),
                        lastWriteTime = lastWriteTime
                    )
                }
            }
            if (nextOffset <= 0) break
            cursor += nextOffset
        }
        return entries
    }

    fun buildReadBody(fileId: FileId, offset: Long, length: Int): ByteArray {
        val buf = ByteBuffer.allocate(49).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(49) // StructureSize
        buf.put(0)       // Padding
        buf.put(0)       // Flags
        buf.putInt(length)
        buf.putLong(offset)
        fileId.writeTo(buf)
        buf.putInt(1)    // MinimumCount (1 byte so partial EOF reads succeed)
        buf.putInt(0)    // Channel
        buf.putInt(0)    // RemainingBytes
        buf.putShort(0)  // ReadChannelInfoOffset
        buf.putShort(0)  // ReadChannelInfoLength
        buf.put(0)       // Buffer 1 byte
        return buf.array()
    }

    fun parseReadResponse(packet: ByteArray): ByteArray {
        require(packet.size >= HEADER_SIZE + 16) { "SMB2 READ 响应过短" }
        val buf = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        val off = HEADER_SIZE
        val dataOffset = buf.get(off + 2).toInt() and 0xFF
        val dataLen = buf.getInt(off + 4)
        if (dataLen <= 0 || dataOffset < HEADER_SIZE || dataOffset + dataLen > packet.size) {
            return ByteArray(0)
        }
        return packet.copyOfRange(dataOffset, dataOffset + dataLen)
    }

    fun buildCloseBody(fileId: FileId): ByteArray {
        val buf = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(24) // StructureSize
        buf.putShort(0)  // Flags
        buf.putInt(0)    // Reserved
        fileId.writeTo(buf)
        return buf.array()
    }

    fun buildIoctlBody(ctlCode: Int, fileId: FileId, input: ByteArray, maxOutputResponse: Int = 65536): ByteArray {
        val inputOffset = HEADER_SIZE + 56
        val buf = ByteBuffer.allocate(56 + input.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(57) // StructureSize
        buf.putShort(0)  // Reserved
        buf.putInt(ctlCode)
        fileId.writeTo(buf)
        buf.putInt(if (input.isEmpty()) 0 else inputOffset)
        buf.putInt(input.size)
        buf.putInt(0)    // MaxInputResponse
        buf.putInt(0)    // OutputOffset
        buf.putInt(0)    // OutputCount
        buf.putInt(maxOutputResponse)
        buf.putInt(1)    // Flags = SMB2_0_IOCTL_IS_FSCTL
        buf.putInt(0)    // Reserved2
        buf.put(input)
        return buf.array()
    }

    fun parseIoctlResponse(packet: ByteArray): ByteArray {
        require(packet.size >= HEADER_SIZE + 48) { "SMB2 IOCTL 响应过短" }
        val buf = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        val off = HEADER_SIZE
        val outOffset = buf.getInt(off + 32)
        val outLen = buf.getInt(off + 36)
        if (outLen <= 0 || outOffset < HEADER_SIZE || outOffset + outLen > packet.size) return ByteArray(0)
        return packet.copyOfRange(outOffset, outOffset + outLen)
    }

    fun buildEmpty4Body(): ByteArray {
        val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(4)
        buf.putShort(0)
        return buf.array()
    }

    /** DCE/RPC Bind PDU for SRVSVC (`4b324fc8-1670-01d3-1278-5a47bf6ee188` v3.0). */
    fun buildSrvsvcBindPdu(callId: Int = 1): ByteArray {
        val buf = ByteBuffer.allocate(72).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(5)    // Version major
        buf.put(0)    // Version minor
        buf.put(11)   // PacketType: Bind
        buf.put(0x03) // Flags: FirstFrag | LastFrag
        buf.putInt(0x10) // DataRep (little-endian)
        buf.putShort(72) // FragLength
        buf.putShort(0)  // AuthLength
        buf.putInt(callId)
        buf.putShort(4280) // MaxXmitFrag
        buf.putShort(4280) // MaxRecvFrag
        buf.putInt(0)      // AssocGroupId
        buf.put(1)         // NumCtxItems
        buf.put(0); buf.putShort(0)
        buf.putShort(0)    // ContextId
        buf.put(1)         // NumTransItems
        buf.put(0)
        // AbstractSyntax: SRVSVC UUID 4b324fc8-1670-01d3-1278-5a47bf6ee188 v3.0
        buf.putInt(0x4b324fc8)
        buf.putShort(0x1670)
        buf.putShort(0x01d3)
        buf.put(byteArrayOf(0x12, 0x78, 0x5a, 0x47, 0xbf.toByte(), 0x6e, 0xe1.toByte(), 0x88.toByte()))
        buf.putInt(3)
        // TransferSyntax: NDR 8a885d04-1ceb-11c9-9fe8-08002b104860 v2.0
        buf.putInt(0x8a885d04.toInt())
        buf.putShort(0x1ceb)
        buf.putShort(0x11c9)
        buf.put(byteArrayOf(0x9f.toByte(), 0xe8.toByte(), 0x08, 0x00, 0x2b, 0x10, 0x48, 0x60))
        buf.putInt(2)
        return buf.array()
    }

    /** DCE/RPC NetShareEnumAll (opnum 15, level 1) Request PDU. */
    fun buildNetShareEnumAllPdu(serverUnc: String, callId: Int = 2): ByteArray {
        val srvStr = "\\\\$serverUnc\u0000".toByteArray(Charsets.UTF_16LE)
        val charCount = srvStr.size / 2
        val stubBuf = ByteBuffer.allocate(64 + srvStr.size + 4).order(ByteOrder.LITTLE_ENDIAN)
        stubBuf.putInt(0x00020000) // ServerUnc referent id
        stubBuf.putInt(charCount)  // MaxCount
        stubBuf.putInt(0)          // Offset
        stubBuf.putInt(charCount)  // ActualCount
        stubBuf.put(srvStr)
        while (stubBuf.position() % 4 != 0) stubBuf.put(0)
        stubBuf.putInt(1)          // InfoStruct Level = 1
        stubBuf.putInt(1)          // SwitchValue = 1
        stubBuf.putInt(0x00020004) // ShareInfo1 referent id
        stubBuf.putInt(0)          // EntriesRead = 0
        stubBuf.putInt(0)          // Buffer = NULL
        stubBuf.putInt(0xFFFFFFFF.toInt()) // PreferedMaximumLength
        stubBuf.putInt(0x00020008) // ResumeHandle referent id
        stubBuf.putInt(0)          // ResumeHandle = 0
        val stub = stubBuf.array().copyOf(stubBuf.position())

        val fragLen = 24 + stub.size
        val pdu = ByteBuffer.allocate(fragLen).order(ByteOrder.LITTLE_ENDIAN)
        pdu.put(5); pdu.put(0); pdu.put(0) // PacketType = Request
        pdu.put(0x03) // First | Last
        pdu.putInt(0x10)
        pdu.putShort(fragLen.toShort())
        pdu.putShort(0)
        pdu.putInt(callId)
        pdu.putInt(fragLen) // AllocHint
        pdu.putShort(0)     // ContextId
        pdu.putShort(15)    // Opnum 15 = NetrShareEnum
        pdu.put(stub)
        return pdu.array()
    }

    /** Extracts disk share names (type == STYPE_DISKTREE == 0, non-hidden) from NetShareEnumAll Response PDU. */
    fun parseNetShareEnumAllResponse(pdu: ByteArray): List<String> {
        if (pdu.size < 48) return emptyList()
        val buf = ByteBuffer.wrap(pdu).order(ByteOrder.LITTLE_ENDIAN)
        if ((pdu[2].toInt() and 0xFF) != 2) return emptyList() // Response PDU
        // Stub starts at offset 24: Level(4), Switch(4), Ptr(4), EntriesRead(4), ArrayPtr(4), ArrayMaxCount(4)
        var pos = 24
        if (pos + 24 > pdu.size) return emptyList()
        pos += 8 // Level + Switch
        val containerPtr = buf.getInt(pos); pos += 4
        if (containerPtr == 0) return emptyList()
        val entriesRead = buf.getInt(pos); pos += 4
        val arrayPtr = buf.getInt(pos); pos += 4
        if (arrayPtr == 0 || entriesRead <= 0 || entriesRead > 4096) return emptyList()
        val maxCount = buf.getInt(pos); pos += 4
        if (pos + maxCount * 12 > pdu.size) return emptyList()

        data class RawEntry(val namePtr: Int, val type: Int, val remarkPtr: Int)
        val rawEntries = (0 until minOf(entriesRead, maxCount)).map {
            val namePtr = buf.getInt(pos)
            val type = buf.getInt(pos + 4)
            val remarkPtr = buf.getInt(pos + 8)
            pos += 12
            RawEntry(namePtr, type, remarkPtr)
        }

        val shares = mutableListOf<String>()
        for (entry in rawEntries) {
            var name: String? = null
            if (entry.namePtr != 0) {
                val (s, next) = readNdrString(pdu, buf, pos)
                name = s
                pos = next
            }
            if (entry.remarkPtr != 0) {
                val (_, next) = readNdrString(pdu, buf, pos)
                pos = next
            }
            val cleanType = entry.type and 0x0FFFFFFF
            if (cleanType == 0 && !name.isNullOrBlank() && !name.endsWith("$")) {
                shares += name
            }
        }
        return shares
    }

    private fun readNdrString(pdu: ByteArray, buf: ByteBuffer, startPos: Int): Pair<String, Int> {
        var pos = (startPos + 3) and 3.inv()
        if (pos + 12 > pdu.size) return "" to pdu.size
        pos += 4 // MaxCount
        val offset = buf.getInt(pos); pos += 4
        val actual = buf.getInt(pos); pos += 4
        val byteLen = (actual * 2).coerceAtLeast(0)
        if (pos + byteLen > pdu.size) return "" to pdu.size
        val raw = String(pdu, pos + offset * 2, (byteLen - offset * 2).coerceAtLeast(0), Charsets.UTF_16LE)
            .trimEnd('\u0000')
        pos += byteLen
        pos = (pos + 3) and 3.inv()
        return raw to pos
    }
}
