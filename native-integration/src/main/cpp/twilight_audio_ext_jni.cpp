#include "FfmpegExtraTagReader.h"
#include "OpenslEsBridgeSink.h"
#include "twilight_audio_engine.h"

#include <jni.h>
#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

namespace {

TAE_EngineHandle toEngineHandle(jlong handle) {
  return reinterpret_cast<TAE_EngineHandle>(static_cast<uintptr_t>(handle));
}

twilight::android_ext::OpenslEsBridgeSink* toBridgeSink(jlong handle) {
  return reinterpret_cast<twilight::android_ext::OpenslEsBridgeSink*>(static_cast<uintptr_t>(handle));
}

std::string jstringToUtf8(JNIEnv* env, jstring value) {
  if (!env || !value) return {};
  const char* chars = env->GetStringUTFChars(value, nullptr);
  if (!chars) {
    if (env->ExceptionCheck()) env->ExceptionClear();
    return {};
  }
  const jsize len = env->GetStringUTFLength(value);
  std::string result(chars, static_cast<size_t>(len >= 0 ? len : 0));
  env->ReleaseStringUTFChars(value, chars);
  return result;
}

jstring newUtf8JString(JNIEnv* env, const std::string& utf8) {
  if (!env) return nullptr;
  // Convert UTF-8 to UTF-16 so non-BMP characters never violate JNI Modified UTF-8.
  std::vector<jchar> utf16;
  utf16.reserve(utf8.size());
  const auto* bytes = reinterpret_cast<const uint8_t*>(utf8.data());
  const size_t n = utf8.size();
  size_t i = 0;
  while (i < n) {
    const uint8_t b0 = bytes[i];
    if (b0 < 0x80) {
      utf16.push_back(static_cast<jchar>(b0));
      ++i;
      continue;
    }
    uint32_t cp = 0xFFFDu;
    size_t adv = 1;
    if ((b0 & 0xE0) == 0xC0 && i + 1 < n && (bytes[i + 1] & 0xC0) == 0x80) {
      cp = ((b0 & 0x1Fu) << 6) | (bytes[i + 1] & 0x3Fu);
      adv = 2;
    } else if ((b0 & 0xF0) == 0xE0 && i + 2 < n &&
               (bytes[i + 1] & 0xC0) == 0x80 && (bytes[i + 2] & 0xC0) == 0x80) {
      cp = ((b0 & 0x0Fu) << 12) | ((bytes[i + 1] & 0x3Fu) << 6) | (bytes[i + 2] & 0x3Fu);
      adv = 3;
    } else if ((b0 & 0xF8) == 0xF0 && i + 3 < n &&
               (bytes[i + 1] & 0xC0) == 0x80 && (bytes[i + 2] & 0xC0) == 0x80 &&
               (bytes[i + 3] & 0xC0) == 0x80) {
      cp = ((b0 & 0x07u) << 18) | ((bytes[i + 1] & 0x3Fu) << 12) |
           ((bytes[i + 2] & 0x3Fu) << 6) | (bytes[i + 3] & 0x3Fu);
      adv = 4;
    }
    i += adv;
    if (cp <= 0xFFFFu) {
      utf16.push_back(static_cast<jchar>(cp));
    } else if (cp <= 0x10FFFFu) {
      cp -= 0x10000u;
      utf16.push_back(static_cast<jchar>(0xD800u + (cp >> 10)));
      utf16.push_back(static_cast<jchar>(0xDC00u + (cp & 0x3FFu)));
    } else {
      utf16.push_back(static_cast<jchar>(0xFFFDu));
    }
  }
  return env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_twilightecho_android_nativeintegration_TwilightAudioEngineJni_nativeGetDiagnosticLogJson(
    JNIEnv* env, jobject, jlong handle, jlong sinceSequence, jint maxEntries) {
  TAE_EngineHandle engine = toEngineHandle(handle);
  if (!engine) {
    return env->NewStringUTF("{\"nextSequence\":0,\"entries\":[]}");
  }
  const uint64_t since = sinceSequence > 0 ? static_cast<uint64_t>(sinceSequence) : 0ULL;
  const size_t maxCount = maxEntries > 0 ? static_cast<size_t>(maxEntries) : 128U;

  size_t required = 0;
  uint64_t nextSeq = since;
  TAE_Result probe = TAE_GetDiagnosticLog(engine, since, maxCount, nullptr, 0, &required, &nextSeq);
  if (probe != TAE_RESULT_OK && probe != TAE_RESULT_INVALID_ARGUMENT) {
    return env->NewStringUTF("{\"nextSequence\":0,\"entries\":[]}");
  }

  std::vector<char> buffer(required == 0 ? 1 : required, '\0');
  TAE_Result fill = TAE_RESULT_OK;
  for (int attempt = 0; attempt < 3; ++attempt) {
    fill = TAE_GetDiagnosticLog(engine, since, maxCount, buffer.data(), buffer.size(), &required, &nextSeq);
    if (fill == TAE_RESULT_OK) break;
    if (fill != TAE_RESULT_INVALID_ARGUMENT || required <= buffer.size()) break;
    buffer.assign(required, '\0');
  }
  if (fill != TAE_RESULT_OK) {
    return env->NewStringUTF("{\"nextSequence\":0,\"entries\":[]}");
  }
  const std::string entriesJson = buffer.data()[0] != '\0' ? std::string(buffer.data()) : std::string("[]");
  char header[64];
  std::snprintf(header, sizeof(header), "{\"nextSequence\":%llu,\"entries\":",
                static_cast<unsigned long long>(nextSeq));
  return newUtf8JString(env, std::string(header) + entriesJson + "}");
}

JNIEXPORT jstring JNICALL
Java_com_twilightecho_android_nativeintegration_TwilightAudioEngineJni_nativeAnalyzeLoudnessJson(
    JNIEnv* env, jobject, jlong handle, jstring source, jstring optionsJson) {
  TAE_EngineHandle engine = toEngineHandle(handle);
  if (!engine) {
    return env->NewStringUTF("{\"available\":false,\"error\":\"engine_not_initialized\"}");
  }
  const std::string sourceUtf8 = jstringToUtf8(env, source);
  const std::string optionsUtf8 = jstringToUtf8(env, optionsJson);
  const char* optPtr = optionsUtf8.empty() ? "{}" : optionsUtf8.c_str();

  size_t required = 0;
  TAE_Result probe = TAE_AnalyzeLoudness(engine, sourceUtf8.c_str(), optPtr, nullptr, 0, &required);
  if (probe != TAE_RESULT_OK && probe != TAE_RESULT_INVALID_ARGUMENT) {
    return env->NewStringUTF("{\"available\":false,\"error\":\"loudness_analysis_failed\"}");
  }
  std::vector<char> buffer(required == 0 ? 1 : required, '\0');
  TAE_Result fill = TAE_RESULT_OK;
  for (int attempt = 0; attempt < 3; ++attempt) {
    fill = TAE_AnalyzeLoudness(engine, sourceUtf8.c_str(), optPtr, buffer.data(), buffer.size(), &required);
    if (fill == TAE_RESULT_OK) break;
    if (fill != TAE_RESULT_INVALID_ARGUMENT || required <= buffer.size()) break;
    buffer.assign(required, '\0');
  }
  if (fill != TAE_RESULT_OK) {
    return env->NewStringUTF("{\"available\":false,\"error\":\"loudness_analysis_failed\"}");
  }
  return newUtf8JString(env, buffer.data()[0] != '\0' ? std::string(buffer.data()) : std::string("{}"));
}

JNIEXPORT jstring JNICALL
Java_com_twilightecho_android_nativeintegration_TwilightAudioEngineJni_nativeExtractExtraMetadataJson(
    JNIEnv* env, jobject, jstring source, jobject input) {
  const std::string sourceUtf8 = jstringToUtf8(env, source);
  const std::string json = twilight::android_ext::extractExtraMetadataJson(env, sourceUtf8, input);
  return newUtf8JString(env, json);
}

JNIEXPORT jlong JNICALL
Java_com_twilightecho_android_nativeintegration_TwilightAudioEngineJni_nativeCreateOpenSlBridge(
    JNIEnv*, jobject, jlong engineHandle) {
  TAE_EngineHandle engine = toEngineHandle(engineHandle);
  if (!engine) return 0;
  auto* sink = new twilight::android_ext::OpenslEsBridgeSink(engine);
  return static_cast<jlong>(reinterpret_cast<uintptr_t>(sink));
}

JNIEXPORT jint JNICALL
Java_com_twilightecho_android_nativeintegration_TwilightAudioEngineJni_nativeStartOpenSlBridge(
    JNIEnv*, jobject, jlong bridgeHandle, jint sampleRate) {
  auto* sink = toBridgeSink(bridgeHandle);
  if (!sink) return TAE_RESULT_NOT_INITIALIZED;
  return sink->start(static_cast<int>(sampleRate));
}

JNIEXPORT void JNICALL
Java_com_twilightecho_android_nativeintegration_TwilightAudioEngineJni_nativeStopOpenSlBridge(
    JNIEnv*, jobject, jlong bridgeHandle) {
  auto* sink = toBridgeSink(bridgeHandle);
  if (sink) sink->stop();
}

JNIEXPORT void JNICALL
Java_com_twilightecho_android_nativeintegration_TwilightAudioEngineJni_nativeDestroyOpenSlBridge(
    JNIEnv*, jobject, jlong bridgeHandle) {
  auto* sink = toBridgeSink(bridgeHandle);
  delete sink;
}

}  // extern "C"
