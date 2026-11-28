#pragma once

#include <jni.h>
#include <string>

namespace twilight::android_ext {

/**
 * Extracts embedded lyrics (USLT / SYLT / LYRICS / UNSYNCEDLYRICS / ©lyr) and
 * ReplayGain / R128 tags via FFmpeg AVFormatContext (supporting both file paths and
 * NativeAudioInput custom AVIO for content:// URIs). Returns pure-ASCII escaped JSON.
 */
std::string extractExtraMetadataJson(JNIEnv* env, const std::string& source, jobject inputObj);

}  // namespace twilight::android_ext
