package com.twilightecho.android.nativeintegration

import com.twilightecho.android.runtimehost.AudioSnapshot
import kotlinx.serialization.json.*

internal fun parseNativePlaybackSnapshot(
    payloadJson: String,
    current: AudioSnapshot,
    userVolume: Double,
    json: Json,
    openSlEsActive: Boolean = false,
    onTrackSerial: ((Long) -> Unit)? = null
): AudioSnapshot? = runCatching {
    val obj = json.parseToJsonElement(payloadJson) as? JsonObject ?: return null
    val output = obj["outputInfo"] as? JsonObject
    val diagnostics = (output?.get("diagnostics") as? JsonObject) ?: (obj["diagnostics"] as? JsonObject)
    fun positive(name: String) = output?.get(name)?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
    fun text(name: String) = output?.get(name)?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    val rawBackend = obj["outputBackend"]?.jsonPrimitive?.contentOrNull
    val isOpenSlBridge = openSlEsActive && rawBackend == "bridge-pcm"
    val released = output?.get("outputReleased")?.jsonPrimitive?.booleanOrNull == true
    val state = when (val nativeState = obj["state"]?.jsonPrimitive?.contentOrNull) {
        "stopped" -> "idle"
        null -> current.state
        "playing" -> if (obj["buffering"]?.jsonPrimitive?.booleanOrNull == true) "buffering" else "playing"
        else -> nativeState
    }
    val posSec = obj["position"]?.jsonPrimitive?.doubleOrNull
    val durSec = obj["duration"]?.jsonPrimitive?.doubleOrNull
    val posMs = posSec?.let { (it * 1000.0).toLong() }
        ?: obj["positionMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
        ?: current.positionMs
    val durMs = durSec?.let { (it * 1000.0).toLong() }
        ?: obj["durationMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
        ?: current.durationMs

    current.copy(
        state = state,
        errorMessage = if (state in setOf("playing", "buffering")) null else current.errorMessage,
        positionMs = posMs,
        durationMs = durMs,
        volume = userVolume,
        playbackRate = obj["playbackRate"]?.jsonPrimitive?.doubleOrNull ?: current.playbackRate,
        playMode = when (val mode = obj["playMode"]?.jsonPrimitive?.contentOrNull) {
            "sequential" -> "sequence"
            "listLoop" -> "loop"
            "repeat" -> "single"
            null -> current.playMode
            else -> mode
        },
        queueIndex = obj["queueIndex"]?.jsonPrimitive?.intOrNull ?: current.queueIndex,
        codec = obj["codec"]?.jsonPrimitive?.contentOrNull,
        sampleRate = obj["sourceSampleRate"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 },
        bitDepth = obj["sourceBitDepth"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 },
        outputBackend = if (isOpenSlBridge) "opensles" else rawBackend,
        actualSampleRate = obj["actualSampleRate"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 },
        actualBitDepth = obj["actualBitDepth"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 },
        outputPerfect = if (isOpenSlBridge) false else (obj["outputPerfect"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false),
        dspActive = obj["dspActive"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false,
        eqActive = obj["eqActive"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false,
        channels = obj["sourceChannels"]?.jsonPrimitive?.intOrNull,
        actualChannels = obj["actualChannels"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 },
        actualSampleFormat = text("actualOutputFormat"),
        requestedSampleRate = positive("requestedSampleRate"),
        usbPcmPreferenceAccepted = output?.get("usbPcmPreferenceAccepted")?.jsonPrimitive?.booleanOrNull == true,
        usbPcmFormatMatched = output?.get("usbPcmFormatMatched")?.jsonPrimitive?.booleanOrNull == true,
        requestedSampleFormat = text("requestedSampleFormat"),
        hardwareSampleRate = positive("hardwareSampleRate"),
        hardwareBitDepth = positive("hardwareBitDepth"),
        hardwareChannels = positive("hardwareChannels"),
        hardwareSampleFormat = text("hardwareSampleFormat"),
        perfectReason = obj["perfectReason"]?.jsonPrimitive?.contentOrNull,
        perfectReasonCode = obj["perfectReasonCode"]?.jsonPrimitive?.contentOrNull,
        exclusive = if (isOpenSlBridge) false else ((obj["outputInfo"] as? JsonObject)?.get("exclusive")?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false),
        actualDeviceId = if (isOpenSlBridge) null else (obj["outputInfo"] as? JsonObject)?.get("actualDeviceId")?.jsonPrimitive?.contentOrNull,
        actualDeviceName = if (isOpenSlBridge) "Android OpenSL ES" else (obj["outputInfo"] as? JsonObject)?.get("actualDeviceName")?.jsonPrimitive?.contentOrNull,
        latencyMs = obj["latencyMs"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
        bufferSizeFrames = obj["bufferSizeFrames"]?.jsonPrimitive?.intOrNull ?: 0,
        gaplessActive = obj["gaplessActive"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false,
        gaplessBlockedReason = obj["gaplessBlockedReason"]?.jsonPrimitive?.contentOrNull,
        preloadReady = obj["preloadReady"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false,
        crossfadeActive = obj["crossfadeActive"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false,
        crossfadeSeconds = obj["crossfadeSeconds"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
        crossfadeMixActive = obj["crossfadeMixActive"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false,
        crossfadeEffectiveSeconds = obj["crossfadeEffectiveSeconds"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
        crossfadeCurve = obj["crossfadeCurve"]?.jsonPrimitive?.contentOrNull,
        crossfadeBlockedReason = obj["crossfadeBlockedReason"]?.jsonPrimitive?.contentOrNull,
        upcomingQueueIndex = obj["upcomingQueueIndex"]?.jsonPrimitive?.intOrNull ?: -1,
        isDsd = obj["isDsd"]?.jsonPrimitive?.booleanOrNull == true,
        dsdMode = obj["dsdMode"]?.jsonPrimitive?.contentOrNull,
        dsdRate = obj["dsdRate"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 },
        actualDsdRate = obj["actualDsdRate"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 },
        dsdRatePolicy = obj["dsdRatePolicy"]?.jsonPrimitive?.contentOrNull,
        dsdConversion = obj["dsdConversion"]?.jsonPrimitive?.contentOrNull,
        dsdConversionReason = obj["dsdConversionReason"]?.jsonPrimitive?.contentOrNull,
        transportSampleRate = diagnostics?.get("transportSampleRate")?.jsonPrimitive?.intOrNull?.takeIf { it > 0 },
        semanticSampleRate = diagnostics?.get("semanticSampleRate")?.jsonPrimitive?.intOrNull?.takeIf { it > 0 },
        autoMixMode = obj["autoMixMode"]?.jsonPrimitive?.contentOrNull ?: "off",
        autoMixState = obj["autoMixState"]?.jsonPrimitive?.contentOrNull ?: "off",
        autoMixReason = obj["autoMixReason"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        autoMixStrategy = obj["autoMixStrategy"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        autoMixPlanId = obj["autoMixPlanId"]?.jsonPrimitive?.longOrNull ?: 0,
        autoMixDurationSeconds = obj["autoMixDurationSeconds"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
        autoMixDecodeMs = obj["autoMixDecodeMs"]?.jsonPrimitive?.longOrNull ?: 0,
        autoMixPrepareMs = obj["autoMixPrepareMs"]?.jsonPrimitive?.longOrNull ?: 0,
        diagnosticLastError = diagnostics?.get("lastError")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
        deviceLostCount = diagnostics?.get("deviceLostCount")?.jsonPrimitive?.longOrNull ?: current.deviceLostCount,
        sessionUnderrunCount = diagnostics?.get("sessionUnderrunCount")?.jsonPrimitive?.longOrNull ?: 0L,
        lifetimeUnderrunCount = diagnostics?.get("lifetimeUnderrunCount")?.jsonPrimitive?.longOrNull ?: current.lifetimeUnderrunCount
    ).let { if (released || state !in setOf("playing", "paused", "buffering")) it.withoutOutputFacts() else it }
        .also {
            (obj["naturalBoundaries"] as? JsonObject)?.get("trackSerial")?.jsonPrimitive?.longOrNull
                ?.let { serial -> onTrackSerial?.invoke(serial) }
        }
}.getOrNull()
