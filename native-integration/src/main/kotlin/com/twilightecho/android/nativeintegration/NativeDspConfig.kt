package com.twilightecho.android.nativeintegration

import com.twilightecho.android.coreclient.*
import com.twilightecho.android.nativeintegration.usb.AndroidUsbDirectHost
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** Translate the phone's ten-band controls, not the DSP algorithm. Native graph JSON passes through. */
internal fun nativeDspConfig(config: String, json: Json): String {
    val obj = json.parseToJsonElement(config).jsonObject
    if ("bandsDb" !in obj && "preampDb" !in obj && "bitPerfect" !in obj) return config
    val enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: false
    val frequencies = listOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
    val gains = obj["bandsDb"]?.jsonArray.orEmpty()
    return buildJsonObject {
        put("dspEnabled", enabled)
        put("eqEnabled", enabled)
        put("eqMode", "graphic")
        put("eqPreamp", obj["preampDb"]?.jsonPrimitive?.doubleOrNull ?: 0.0)
        put("gapless", obj["gapless"]?.jsonPrimitive?.booleanOrNull ?: true)
        put("eqBands", buildJsonArray {
            frequencies.forEachIndexed { index, frequency -> add(buildJsonObject {
                put("frequency", frequency)
                put("gain", gains.getOrNull(index)?.jsonPrimitive?.doubleOrNull ?: 0.0)
                put("q", 1.4)
                put("enabled", true)
            }) }
        })
    }.toString()
}

/** Compile phone controls into the same serial graph consumed by the desktop engine. */
internal fun nativeDspState(config: CoreEqConfigView, json: Json, revision: Long, outputConfig: String? = null): String {
    val dsp = config.dsp
    require(dsp.dsdOutputMode in setOf("pcm", "auto", "native", "dop") &&
        dsp.dsdRatePolicy in setOf("pcm-fallback", "exact", "downrate")) { "DSD 输出模式或倍率策略无效" }
    require(dsp.dsdOutputMode != "dop" || !AndroidUsbDirectHost.isDirect(dsp.outputDeviceId) ||
        dsp.dopConfirmedDeviceKey.isNotBlank()) { "请先在 DSD 输出中确认当前 DAC 支持 DoP" }
    require(dsp.eqMode in setOf("graphic", "parametric")) { "均衡器模式无效" }
    require(dsp.parametricBands.size <= 32 && dsp.parametricBands.all {
        it.frequency.isFinite() && it.frequency in 10.0..96000.0 && it.gain.isFinite() && it.gain in -24.0..24.0 &&
            it.q.isFinite() && it.q in 0.1..30.0 && it.filterType in setOf("peak", "lowShelf", "highShelf", "lowPass", "highPass", "bandPass", "allPass", "notch")
    }) { "参数均衡器频段无效" }
    val supported = setOf("replayGain", "dynamicEqualizer", "convolver", "crossfeed", "channelMatrix", "channelStrip",
        "bassManagement", "gate", "compressor", "multibandCompressor", "stereoField", "loudnessContour", "truePeakLimiter", "meter")
    require(dsp.nodes.size <= 14 && dsp.nodes.all { it.type in supported && it.id.isNotBlank() && it.id != "phone-eq" } &&
        dsp.nodes.distinctBy { it.id }.size == dsp.nodes.size && dsp.nodes.distinctBy { it.type }.size == dsp.nodes.size) { "DSP 节点类型无效或重复" }
    require(dsp.crossfadeSeconds.isFinite() && dsp.crossfadeSeconds in 0.0..12.0 &&
        dsp.playbackRate.isFinite() && dsp.playbackRate in 0.5..2.0) { "播放速度或交叉淡化时长无效" }
    val legacy = json.parseToJsonElement(nativeDspConfig(json.encodeToString(config), json)).jsonObject
    val bands = if (dsp.eqMode == "parametric") json.encodeToJsonElement(dsp.parametricBands) else legacy.getValue("eqBands")
    return buildJsonObject {
        put("revision", revision)
        outputConfig?.let { put("outputConfig", json.parseToJsonElement(it)) }
        put("processing", buildJsonObject {
            legacy.forEach { (k, v) -> put(k, v) }
            put("dspEnabled", dsp.enabled)
            put("eqMode", dsp.eqMode)
            put("eqBands", bands)
            put("crossfadeSeconds", dsp.crossfadeSeconds)
            put("crossfadeCurve", dsp.crossfadeCurve)
            put("crossfadeContent", dsp.crossfadeContent)
            put("dsdOutputMode", dsp.dsdOutputMode)
            put("dsdRatePolicy", dsp.dsdRatePolicy)
        })
        put("graph", buildJsonObject {
            put("version", 2)
            put("nodes", buildJsonArray {
                add(buildJsonObject {
                    put("id", "phone-eq"); put("type", "equalizer"); put("enabled", config.enabled)
                    put("params", buildJsonObject {
                        put("mode", dsp.eqMode); put("preampDb", config.preampDb); put("bands", bands)
                    })
                })
                dsp.nodes.forEach { add(json.encodeToJsonElement(it)) }
            })
            put("outputStage", buildJsonObject {
                json.encodeToJsonElement(dsp.outputStage).jsonObject.forEach { (k, v) -> put(k, v) }
                put("targetSampleRateMode", if (dsp.outputStage.targetSampleRate > 0) "fixed" else "device")
            })
        })
    }.toString()
}

internal fun nativeOutputConfig(config: CoreEqConfigView, deviceSampleRates: List<Int> = emptyList()): String {
    val dsp = config.dsp
    require(!AndroidUsbDirectHost.isDirect(dsp.outputDeviceId) || !dsp.usbPcmPassthrough) {
        "USB 直连独占与系统原样 PCM 是两种输出方式，请先关闭系统原样 PCM"
    }
    require(dsp.allowedSampleRates.size <= 32 && dsp.allowedSampleRates.all { it in PcmSampleRates.range } &&
        dsp.allowedSampleRates.distinct().size == dsp.allowedSampleRates.size) { "允许采样率集合无效" }
    require(!dsp.sampleRateFamilySync || (config.bitPerfect && dsp.outputStage.targetSampleRate == 0)) {
        "家族同步不能与固定采样率或连续播放策略同时启用"
    }
    if (dsp.usbPcmPassthrough) {
        require(config.bitPerfect && !dsp.exclusive && !dsp.sampleRateFamilySync &&
            dsp.outputStage.targetSampleRate == 0 && dsp.playbackRate == 1.0 && dsp.crossfadeSeconds == 0.0) {
            "USB 原样 PCM 需要跟随音源、原速、关闭独占请求和交叉淡化"
        }
        require(!dsp.enabled || ((!config.enabled || (config.preampDb == 0.0 &&
            (if (dsp.eqMode == "graphic") config.bandsDb.all { it == 0.0 }
             else dsp.parametricBands.none { it.enabled && (it.gain != 0.0 || it.filterType !in setOf("peak", "lowShelf", "highShelf")) }))) &&
            dsp.nodes.none { it.enabled && it.type != "meter" })) { "USB 原样 PCM 需要关闭会改变样本的 DSP" }
        require(dsp.outputStage.dither == "off" && !dsp.outputStage.headroomEnabled &&
            dsp.outputStage.resamplerQuality == "native" && dsp.outputStage.resamplerPhase == "linear") {
            "USB 原样 PCM 需要默认重采样设置、关闭抖动和前置余量"
        }
    }
    val rates = deviceSampleRates.filter { it in PcmSampleRates.range }.distinct().sorted()
    require(dsp.allowedSampleRates.isEmpty() || rates.isEmpty() || dsp.allowedSampleRates.any { it in rates }) {
        "允许采样率与当前设备没有交集，请调整允许集合或切换输出设备"
    }
    require(config.bitPerfect.not() || dsp.sampleRateFamilySync || dsp.outputStage.targetSampleRate == 0 ||
        dsp.allowedSampleRates.isEmpty() || (dsp.outputStage.targetSampleRate in dsp.allowedSampleRates &&
        (rates.isEmpty() || dsp.outputStage.targetSampleRate in rates))) { "固定采样率不在设备支持的允许集合中" }
    return buildJsonObject {
        put("playbackPolicy", if (config.bitPerfect) "bit-perfect-first" else "continuity-first")
        put("continuitySampleRate", dsp.continuitySampleRate)
        put("preferredBufferSize", dsp.bufferFrames)
        put("usbPcmPassthrough", dsp.usbPcmPassthrough)
        put("sampleRateFamilySync", dsp.sampleRateFamilySync)
        put("allowedSampleRates", JsonArray(dsp.allowedSampleRates.sorted().map(::JsonPrimitive)))
        put("deviceSampleRates", JsonArray(rates.map(::JsonPrimitive)))
    }.toString()
}

internal data class NativeOutputRoute(val backend: String, val device: String)

internal fun nativeOutputRoute(config: CoreEqConfigView, useOpenSlEsFallback: Boolean = false): NativeOutputRoute {
    if (AndroidUsbDirectHost.isDirect(config.dsp.outputDeviceId)) {
        return NativeOutputRoute("usb-direct", config.dsp.outputDeviceId)
    }
    if (useOpenSlEsFallback) {
        require(!config.dsp.usbPcmPassthrough) {
            "OpenSL ES 兼容输出不支持系统原样 USB PCM，请先关闭系统原样 PCM"
        }
        val preferred = config.dsp.outputStage.targetSampleRate.takeIf { it in 44100..192000 }
            ?: config.dsp.continuitySampleRate.takeIf { it in 44100..192000 }
            ?: 48000
        val allowed = config.dsp.allowedSampleRates.filter { it in 44100..192000 }
        val bridgeRate = if (allowed.isEmpty() || preferred in allowed) preferred
        else allowed.minByOrNull { kotlin.math.abs(it - preferred) } ?: preferred
        return NativeOutputRoute("bridge-pcm", "$bridgeRate/2")
    }
    return NativeOutputRoute("oboe", config.dsp.outputDeviceId + if (config.dsp.exclusive) ":exclusive" else "")
}

/** Route setters prepare native desired state; a rejected graph must not leave that route armed. */
internal fun applyNativeOutputRoute(previous: NativeOutputRoute, next: NativeOutputRoute,
    pause: () -> Unit, select: (NativeOutputRoute) -> Unit, apply: () -> Unit, restore: () -> Unit) {
    if (previous == next) {
        apply()
        return
    }
    if (previous.backend == "usb-direct" || next.backend == "usb-direct") pause()
    try {
        select(next)
        apply()
    } catch (error: Exception) {
        try {
            // Recovery restores settings, never the sound of a rejected route change.
            pause()
            select(previous)
            restore()
        } catch (recovery: Exception) {
            throw java.io.IOException("${error.message}；恢复原音频设置失败：${recovery.message}", error).apply {
                addSuppressed(recovery)
            }
        }
        throw error
    }
}
