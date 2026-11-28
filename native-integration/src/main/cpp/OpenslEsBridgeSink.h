#pragma once

#include "twilight_audio_engine.h"

#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>

#include <atomic>
#include <cstdint>
#include <thread>
#include <vector>

namespace twilight::android_ext {

/**
 * Compatibility PCM output sink using Android OpenSL ES SLAndroidSimpleBufferQueueItf.
 * Pulls post-DSP stereo Float32 frames from `TAE_PullBridgePcm` on a dedicated non-RT
 * feeder thread into a lock-free SPSC ring buffer consumed by the OpenSL ES audio callback.
 */
class OpenslEsBridgeSink {
 public:
  explicit OpenslEsBridgeSink(TAE_EngineHandle engine);
  ~OpenslEsBridgeSink();

  OpenslEsBridgeSink(const OpenslEsBridgeSink&) = delete;
  OpenslEsBridgeSink& operator=(const OpenslEsBridgeSink&) = delete;

  int start(int sampleRate);
  void stop();

 private:
  static void bufferQueueCallback(SLAndroidSimpleBufferQueueItf caller, void* context);
  void onBufferConsumed();
  void feederLoop();
  void destroySlObjects();

  static constexpr size_t kChannels = 2;
  static constexpr size_t kBufferFrames = 512;
  static constexpr size_t kNumBuffers = 4;
  static constexpr size_t kRingCapacityFrames = 32768;  // power of 2 (~680ms @ 48kHz)

  TAE_EngineHandle engine_ = nullptr;
  int sampleRate_ = 0;
  bool useFloatOutput_ = true;

  std::vector<float> ringBuffer_;
  std::atomic<uint64_t> writeFrame_{0};
  std::atomic<uint64_t> readFrame_{0};
  std::atomic<bool> running_{false};
  std::thread feederThread_;

  std::vector<float> floatSlBuffers_[kNumBuffers];
  std::vector<int16_t> pcm16SlBuffers_[kNumBuffers];
  size_t nextSlBufferIndex_ = 0;

  SLObjectItf engineObject_ = nullptr;
  SLEngineItf engineInterface_ = nullptr;
  SLObjectItf outputMixObject_ = nullptr;
  SLObjectItf playerObject_ = nullptr;
  SLPlayItf playerPlay_ = nullptr;
  SLAndroidSimpleBufferQueueItf playerBufferQueue_ = nullptr;
};

}  // namespace twilight::android_ext
