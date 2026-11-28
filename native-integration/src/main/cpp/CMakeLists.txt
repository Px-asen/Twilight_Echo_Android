cmake_minimum_required(VERSION 3.25)

project(TwilightAudioAndroidExt VERSION 0.1.0 LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

set(TAE_SDK_ANDROID_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../Twilight_Echo/sdk/android")
get_filename_component(TAE_SDK_ANDROID_DIR "${TAE_SDK_ANDROID_DIR}" ABSOLUTE)
if(NOT EXISTS "${TAE_SDK_ANDROID_DIR}/CMakeLists.txt")
  message(FATAL_ERROR "Missing Twilight_Echo sdk/android CMakeLists.txt at ${TAE_SDK_ANDROID_DIR}")
endif()

add_subdirectory("${TAE_SDK_ANDROID_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/twilight_sdk_android")

add_library(twilight_audio_ext_jni SHARED
  twilight_audio_ext_jni.cpp
  FfmpegExtraTagReader.cpp
  OpenslEsBridgeSink.cpp
)

get_filename_component(TAE_AUDIO_ENGINE_DIR "${TAE_SDK_ANDROID_DIR}/../../audio-engine" ABSOLUTE)
target_include_directories(twilight_audio_ext_jni
  PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}"
    "${TAE_AUDIO_ENGINE_DIR}/include"
)

target_link_libraries(twilight_audio_ext_jni
  PRIVATE
    twilight_audio_engine
)

if(ANDROID)
  set(_ffmpeg_ext "${TAE_FFMPEG_ROOT}/${ANDROID_ABI}")
  if(NOT EXISTS "${_ffmpeg_ext}/include/libavformat/avformat.h")
    message(FATAL_ERROR "Android FFmpeg headers not found at ${_ffmpeg_ext}/include")
  endif()
  target_include_directories(twilight_audio_ext_jni PRIVATE "${_ffmpeg_ext}/include")
  foreach(component avformat avcodec avutil)
    set(_lib "${_ffmpeg_ext}/lib/lib${component}.so")
    if(NOT EXISTS "${_lib}")
      message(FATAL_ERROR "Missing Android FFmpeg library: ${_lib}")
    endif()
    add_library(tae_ext_ffmpeg_${component} SHARED IMPORTED)
    set_target_properties(tae_ext_ffmpeg_${component} PROPERTIES IMPORTED_LOCATION "${_lib}")
    target_link_libraries(twilight_audio_ext_jni PRIVATE tae_ext_ffmpeg_${component})
  endforeach()
  target_link_libraries(twilight_audio_ext_jni
    PRIVATE
      OpenSLES
      log
      android
  )
  target_link_options(twilight_audio_ext_jni PRIVATE "-Wl,-z,max-page-size=16384")
else()
  find_package(JNI QUIET)
  if(JNI_FOUND)
    target_include_directories(twilight_audio_ext_jni PRIVATE ${JNI_INCLUDE_DIRS})
  endif()
endif()

set_target_properties(twilight_audio_ext_jni PROPERTIES
  OUTPUT_NAME "twilight_audio_ext_jni"
)
