package com.twilightecho.android.playbackhost.smb

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic primitives and NTLMv2 / SPNEGO token builders for pure-Kotlin SMB2/3 transport:
 * - RFC 1320 MD4 (for NTLM hash)
 * - RFC 4493 AES-CMAC over `AES/ECB/NoPadding` (for SMB 3.x signing)
 * - HMAC-MD5 & HMAC-SHA256 & SHA-512
 * - SP 800-108 Counter Mode KDF (for SMB 3.0/3.1.1 signing key derivation)
 * - NTLMv2 Type 1 / Type 2 / Type 3 + optional SPNEGO ASN.1 framing
 */
object SmbCrypto {

    private val random = SecureRandom()

    private const val NTLM_SIGNATURE = "NTLMSSP\u0000"

    const val NTLMSSP_NEGOTIATE_UNICODE = 0x00000001
    const val NTLMSSP_REQUEST_TARGET = 0x00000004
    const val NTLMSSP_NEGOTIATE_NTLM = 0x00000200
    const val NTLMSSP_NEGOTIATE_ALWAYS_SIGN = 0x00008000
    const val NTLMSSP_NEGOTIATE_EXTENDED_SESSIONSECURITY = 0x00080000
    const val NTLMSSP_TARGET_TYPE_DOMAIN = 0x00010000
    const val NTLMSSP_TARGET_TYPE_SERVER = 0x00020000
    const val NTLMSSP_NEGOTIATE_TARGET_INFO = 0x00800000
    const val NTLMSSP_NEGOTIATE_128 = 0x20000000.toInt()
    const val NTLMSSP_NEGOTIATE_56 = 0x80000000.toInt()

    private val NTLM_DEFAULT_FLAGS =
        NTLMSSP_NEGOTIATE_UNICODE or
            NTLMSSP_REQUEST_TARGET or
            NTLMSSP_NEGOTIATE_NTLM or
            NTLMSSP_NEGOTIATE_ALWAYS_SIGN or
            NTLMSSP_NEGOTIATE_EXTENDED_SESSIONSECURITY or
            NTLMSSP_NEGOTIATE_128 or
            NTLMSSP_NEGOTIATE_56

    // OID 1.3.6.1.5.5.2 (SPNEGO)
    private val OID_SPNEGO = byteArrayOf(0x06, 0x06, 0x2B, 0x06, 0x01, 0x05, 0x05, 0x02)
    // OID 1.3.6.1.4.1.311.2.2.10 (NTLMSSP)
    private val OID_NTLMSSP = byteArrayOf(
        0x06, 0x0A, 0x2B, 0x06, 0x01, 0x04, 0x01, 0x82.toByte(), 0x37, 0x02, 0x02, 0x0A
    )

    fun md4(input: ByteArray): ByteArray {
        val bitLen = input.size.toLong() * 8L
        val padLen = ((56 - (input.size + 1) % 64) + 64) % 64
        val padded = ByteArray(input.size + 1 + padLen + 8)
        input.copyInto(padded)
        padded[input.size] = 0x80.toByte()
        ByteBuffer.wrap(padded, padded.size - 8, 8)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putLong(bitLen)

        var a = 0x67452301
        var b = 0xEFCDAB89.toInt()
        var c = 0x98BADCFE.toInt()
        var d = 0x10325476

        val x = IntArray(16)
        val buf = ByteBuffer.wrap(padded).order(ByteOrder.LITTLE_ENDIAN)
        for (blockOffset in 0 until padded.size step 64) {
            for (i in 0 until 16) {
                x[i] = buf.getInt(blockOffset + i * 4)
            }
            val aa = a
            val bb = b
            val cc = c
            val dd = d

            // Round 1
            for (i in 0 until 16 step 4) {
                a = rotl(a + f(b, c, d) + x[i], 3)
                d = rotl(d + f(a, b, c) + x[i + 1], 7)
                c = rotl(c + f(d, a, b) + x[i + 2], 11)
                b = rotl(b + f(c, d, a) + x[i + 3], 19)
            }

            // Round 2
            val r2 = intArrayOf(0, 4, 8, 12, 1, 5, 9, 13, 2, 6, 10, 14, 3, 7, 11, 15)
            for (i in 0 until 16 step 4) {
                a = rotl(a + g(b, c, d) + x[r2[i]] + 0x5A827999, 3)
                d = rotl(d + g(a, b, c) + x[r2[i + 1]] + 0x5A827999, 5)
                c = rotl(c + g(d, a, b) + x[r2[i + 2]] + 0x5A827999, 9)
                b = rotl(b + g(c, d, a) + x[r2[i + 3]] + 0x5A827999, 13)
            }

            // Round 3
            val r3 = intArrayOf(0, 8, 4, 12, 2, 10, 6, 14, 1, 9, 5, 13, 3, 11, 7, 15)
            for (i in 0 until 16 step 4) {
                a = rotl(a + h(b, c, d) + x[r3[i]] + 0x6ED9EBA1, 3)
                d = rotl(d + h(a, b, c) + x[r3[i + 1]] + 0x6ED9EBA1, 9)
                c = rotl(c + h(d, a, b) + x[r3[i + 2]] + 0x6ED9EBA1, 11)
                b = rotl(b + h(c, d, a) + x[r3[i + 3]] + 0x6ED9EBA1, 15)
            }

            a += aa
            b += bb
            c += cc
            d += dd
        }

        return ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(a).putInt(b).putInt(c).putInt(d).array()
    }

    private fun f(x: Int, y: Int, z: Int) = (x and y) or (x.inv() and z)
    private fun g(x: Int, y: Int, z: Int) = (x and y) or (x and z) or (y and z)
    private fun h(x: Int, y: Int, z: Int) = x xor y xor z
    private fun rotl(x: Int, s: Int) = (x shl s) or (x ushr (32 - s))

    fun ntlmHash(password: String): ByteArray = md4(password.toByteArray(Charsets.UTF_16LE))

    fun hmacMd5(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacMD5")
        mac.init(SecretKeySpec(key, "HmacMD5"))
        return mac.doFinal(data)
    }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun sha512(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(data)

    fun aesCmac(key: ByteArray, message: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        val l = cipher.doFinal(ByteArray(16))
        val k1 = doubleSubkey(l)
        val k2 = doubleSubkey(k1)

        val blockCount = if (message.isEmpty()) 1 else (message.size + 15) / 16
        val completeLast = message.isNotEmpty() && message.size % 16 == 0

        val lastBlock = ByteArray(16)
        val lastOffset = (blockCount - 1) * 16
        if (completeLast) {
            for (i in 0 until 16) {
                lastBlock[i] = (message[lastOffset + i].toInt() xor k1[i].toInt()).toByte()
            }
        } else {
            val rem = message.size - lastOffset
            for (i in 0 until rem) {
                lastBlock[i] = message[lastOffset + i]
            }
            lastBlock[rem] = 0x80.toByte()
            for (i in 0 until 16) {
                lastBlock[i] = (lastBlock[i].toInt() xor k2[i].toInt()).toByte()
            }
        }

        var x = ByteArray(16)
        val block = ByteArray(16)
        for (b in 0 until blockCount - 1) {
            val offset = b * 16
            for (i in 0 until 16) {
                block[i] = (x[i].toInt() xor message[offset + i].toInt()).toByte()
            }
            x = cipher.doFinal(block)
        }
        for (i in 0 until 16) {
            block[i] = (x[i].toInt() xor lastBlock[i].toInt()).toByte()
        }
        return cipher.doFinal(block)
    }

    private fun doubleSubkey(input: ByteArray): ByteArray {
        val out = ByteArray(16)
        var carry = 0
        for (i in 15 downTo 0) {
            val v = input[i].toInt() and 0xFF
            out[i] = ((v shl 1) or carry).toByte()
            carry = (v ushr 7) and 1
        }
        if ((input[0].toInt() and 0x80) != 0) {
            out[15] = (out[15].toInt() xor 0x87).toByte()
        }
        return out
    }

    /** SP 800-108 Counter Mode KDF using HMAC-SHA256. */
    fun kdfCounterMode(ki: ByteArray, label: ByteArray, context: ByteArray, lBits: Int = 128): ByteArray {
        val buf = ByteBuffer.allocate(4 + label.size + 1 + context.size + 4)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(1)
            .put(label)
            .put(0.toByte())
            .put(context)
            .putInt(lBits)
        return hmacSha256(ki, buf.array()).copyOf(lBits / 8)
    }

    data class NtlmType2(
        val serverChallenge: ByteArray,
        val flags: Int,
        val targetInfo: ByteArray
    )

    data class NtlmType3Result(
        val message: ByteArray,
        val sessionBaseKey: ByteArray
    )

    fun buildNtlmType1(workstation: String = "TWILIGHT", domain: String = ""): ByteArray {
        val domBytes = domain.toByteArray(Charsets.US_ASCII)
        val wsBytes = workstation.toByteArray(Charsets.US_ASCII)
        var flags = NTLM_DEFAULT_FLAGS
        if (domBytes.isNotEmpty()) flags = flags or 0x00001000
        if (wsBytes.isNotEmpty()) flags = flags or 0x00002000

        val headerLen = 32
        val domOffset = headerLen
        val wsOffset = domOffset + domBytes.size
        val buf = ByteBuffer.allocate(wsOffset + wsBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(NTLM_SIGNATURE.toByteArray(Charsets.US_ASCII))
        buf.putInt(1) // Type 1
        buf.putInt(flags)
        buf.putShort(domBytes.size.toShort())
        buf.putShort(domBytes.size.toShort())
        buf.putInt(if (domBytes.isEmpty()) 0 else domOffset)
        buf.putShort(wsBytes.size.toShort())
        buf.putShort(wsBytes.size.toShort())
        buf.putInt(if (wsBytes.isEmpty()) 0 else wsOffset)
        buf.put(domBytes)
        buf.put(wsBytes)
        return buf.array()
    }

    fun parseNtlmType2(token: ByteArray): NtlmType2 {
        val raw = unwrapNtlmToken(token)
            ?: throw IllegalArgumentException("服务器未返回有效的 NTLM Challenge")
        require(raw.size >= 32) { "NTLM Type 2 消息长度无效" }
        val sig = String(raw, 0, 8, Charsets.US_ASCII)
        require(sig == NTLM_SIGNATURE) { "NTLM 签名无效" }
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val msgType = buf.getInt(8)
        require(msgType == 2) { "期望 NTLM Type 2，实际为 $msgType" }
        val flags = buf.getInt(20)
        val challenge = raw.copyOfRange(24, 32)
        val targetInfo = if (raw.size >= 48 && (flags and NTLMSSP_NEGOTIATE_TARGET_INFO) != 0) {
            val infoLen = buf.getShort(40).toInt() and 0xFFFF
            val infoOffset = buf.getInt(44)
            if (infoLen > 0 && infoOffset >= 48 && infoOffset + infoLen <= raw.size) {
                raw.copyOfRange(infoOffset, infoOffset + infoLen)
            } else ByteArray(0)
        } else ByteArray(0)
        return NtlmType2(challenge, flags, targetInfo)
    }

    fun buildNtlmType3(
        username: String,
        domain: String,
        password: String,
        type2: NtlmType2,
        workstation: String = "TWILIGHT",
        clientChallenge: ByteArray = ByteArray(8).also { random.nextBytes(it) },
        timestampFileTime: Long = extractTimestamp(type2.targetInfo) ?: currentFileTime()
    ): NtlmType3Result {
        if (username.isBlank()) {
            // Anonymous / Guest NTLM Type 3
            val buf = ByteBuffer.allocate(72).order(ByteOrder.LITTLE_ENDIAN)
            buf.put(NTLM_SIGNATURE.toByteArray(Charsets.US_ASCII))
            buf.putInt(3)
            // LmChallengeResponse (1 byte 0x00 at offset 72? Empty works for anonymous)
            repeat(6) { buf.putShort(0); buf.putShort(0); buf.putInt(72) }
            buf.putInt(NTLM_DEFAULT_FLAGS)
            return NtlmType3Result(buf.array(), ByteArray(16))
        }

        val ntHash = ntlmHash(password)
        val identity = (username.uppercase(Locale.ROOT) + domain).toByteArray(Charsets.UTF_16LE)
        val responseKeyNT = hmacMd5(ntHash, identity)

        val tempLen = 32 + type2.targetInfo.size
        val tempBuf = ByteBuffer.allocate(tempLen).order(ByteOrder.LITTLE_ENDIAN)
        tempBuf.put(0x01) // RespType
        tempBuf.put(0x01) // HiRespType
        tempBuf.putShort(0) // Reserved1
        tempBuf.putInt(0) // Reserved2
        tempBuf.putLong(timestampFileTime)
        tempBuf.put(clientChallenge, 0, 8)
        tempBuf.putInt(0) // Reserved3
        tempBuf.put(type2.targetInfo)
        tempBuf.putInt(0) // Reserved4

        val temp = tempBuf.array()
        val ntProofStr = hmacMd5(responseKeyNT, type2.serverChallenge + temp)
        val ntChallengeResponse = ntProofStr + temp
        val lmChallengeResponse = ByteArray(24)
        val sessionBaseKey = hmacMd5(responseKeyNT, ntProofStr)

        val domBytes = domain.toByteArray(Charsets.UTF_16LE)
        val userBytes = username.toByteArray(Charsets.UTF_16LE)
        val wsBytes = workstation.toByteArray(Charsets.UTF_16LE)

        val headerSize = 72
        var offset = headerSize
        val lmOffset = offset; offset += lmChallengeResponse.size
        val ntOffset = offset; offset += ntChallengeResponse.size
        val domOffset = offset; offset += domBytes.size
        val userOffset = offset; offset += userBytes.size
        val wsOffset = offset; offset += wsBytes.size
        val sessOffset = offset

        val flags = (NTLM_DEFAULT_FLAGS and type2.flags) or
            NTLMSSP_NEGOTIATE_UNICODE or
            NTLMSSP_NEGOTIATE_NTLM or
            NTLMSSP_NEGOTIATE_EXTENDED_SESSIONSECURITY

        val out = ByteBuffer.allocate(offset).order(ByteOrder.LITTLE_ENDIAN)
        out.put(NTLM_SIGNATURE.toByteArray(Charsets.US_ASCII))
        out.putInt(3) // Type 3
        putSecBuf(out, lmChallengeResponse.size, lmOffset)
        putSecBuf(out, ntChallengeResponse.size, ntOffset)
        putSecBuf(out, domBytes.size, domOffset)
        putSecBuf(out, userBytes.size, userOffset)
        putSecBuf(out, wsBytes.size, wsOffset)
        putSecBuf(out, 0, sessOffset)
        out.putInt(flags)
        // Version (8 bytes)
        out.putLong(0L)
        out.put(lmChallengeResponse)
        out.put(ntChallengeResponse)
        out.put(domBytes)
        out.put(userBytes)
        out.put(wsBytes)

        return NtlmType3Result(out.array(), sessionBaseKey)
    }

    fun wrapSpnegoNegTokenInit(ntlmType1: ByteArray): ByteArray {
        val mechTokenOctet = derTlv(0x04, ntlmType1)
        val mechTokenCtx = derTlv(0xA2, mechTokenOctet)
        val mechTypesSeq = derTlv(0x30, OID_NTLMSSP)
        val mechTypesCtx = derTlv(0xA0, mechTypesSeq)
        val negTokenInitSeq = derTlv(0x30, mechTypesCtx + mechTokenCtx)
        val negTokenInit = derTlv(0xA0, negTokenInitSeq)
        return derTlv(0x60, OID_SPNEGO + negTokenInit)
    }

    fun wrapSpnegoNegTokenResp(ntlmType3: ByteArray): ByteArray {
        val respOctet = derTlv(0x04, ntlmType3)
        val respCtx = derTlv(0xA2, respOctet)
        val seq = derTlv(0x30, respCtx)
        return derTlv(0xA1, seq)
    }

    fun unwrapNtlmToken(buffer: ByteArray): ByteArray? {
        if (buffer.isEmpty()) return null
        val sig = NTLM_SIGNATURE.toByteArray(Charsets.US_ASCII)
        // Search for "NTLMSSP\0" header directly or inside SPNEGO ASN.1 OCTET STRING
        for (i in 0..(buffer.size - sig.size)) {
            var match = true
            for (j in sig.indices) {
                if (buffer[i + j] != sig[j]) {
                    match = false
                    break
                }
            }
            if (match) {
                // If preceded by ASN.1 OCTET STRING (0x04 <len>), trim cleanly to that TLV length
                if (i >= 2 && buffer[i - 2] == 0x04.toByte()) {
                    val lenByte = buffer[i - 1].toInt() and 0xFF
                    if (lenByte < 0x80 && i + lenByte <= buffer.size) {
                        return buffer.copyOfRange(i, i + lenByte)
                    }
                }
                if (i >= 3 && buffer[i - 3] == 0x04.toByte() && buffer[i - 2] == 0x81.toByte()) {
                    val len = buffer[i - 1].toInt() and 0xFF
                    if (i + len <= buffer.size) return buffer.copyOfRange(i, i + len)
                }
                if (i >= 4 && buffer[i - 4] == 0x04.toByte() && buffer[i - 3] == 0x82.toByte()) {
                    val len = ((buffer[i - 2].toInt() and 0xFF) shl 8) or (buffer[i - 1].toInt() and 0xFF)
                    if (i + len <= buffer.size) return buffer.copyOfRange(i, i + len)
                }
                return buffer.copyOfRange(i, buffer.size)
            }
        }
        return null
    }

    private fun extractTimestamp(targetInfo: ByteArray): Long? {
        var pos = 0
        while (pos + 4 <= targetInfo.size) {
            val avId = ((targetInfo[pos].toInt() and 0xFF) or ((targetInfo[pos + 1].toInt() and 0xFF) shl 8))
            val avLen = ((targetInfo[pos + 2].toInt() and 0xFF) or ((targetInfo[pos + 3].toInt() and 0xFF) shl 8))
            pos += 4
            if (avId == 0) break
            if (pos + avLen > targetInfo.size) break
            if (avId == 7 && avLen == 8) {
                return ByteBuffer.wrap(targetInfo, pos, 8).order(ByteOrder.LITTLE_ENDIAN).long
            }
            pos += avLen
        }
        return null
    }

    private fun currentFileTime(): Long = (System.currentTimeMillis() + 11644473600000L) * 10_000L

    private fun putSecBuf(buf: ByteBuffer, len: Int, offset: Int) {
        buf.putShort(len.toShort())
        buf.putShort(len.toShort())
        buf.putInt(if (len == 0) 0 else offset)
    }

    private fun derTlv(tag: Int, payload: ByteArray): ByteArray {
        val lenBytes = when {
            payload.size < 128 -> byteArrayOf(payload.size.toByte())
            payload.size <= 255 -> byteArrayOf(0x81.toByte(), payload.size.toByte())
            else -> byteArrayOf(0x82.toByte(), (payload.size ushr 8).toByte(), payload.size.toByte())
        }
        return byteArrayOf(tag.toByte()) + lenBytes + payload
    }
}
