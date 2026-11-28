#include "OpenslEsBridgeSink.h"

#include <android/log.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>

namespace twilight::android_ext {

OpenslEsBridgeSink::OpenslEsBridgeSink(TAE_EngineHandle engine)
    : engine_(engine), ringBuffer_(kRingCapacityFrames * kChannels, 0.0f) {
  for (size_t i = 0; i < kNumBuffers; ++i) {
    floatSlBuffers_[i].resize(kBufferFrames * kChannels, 0.0f);
    pcm16SlBuffers_[i].resize(kBufferFrames * kChannels, 0);
  }
}

OpenslEsBridgeSink::~OpenslEsBridgeSink() {
  stop();
}

int OpenslEsBridgeSink::start(int sampleRate) {
  if (!engine_ || sampleRate < 44100 || sampleRate > 192000) {
    return TAE_RESULT_INVALID_ARGUMENT;
  }
  if (running_.load(std::memory_order_acquire) && sampleRate_ == sampleRate && playerPlay_) {
    (*playerPlay_)->SetPlayState(playerPlay_, SL_PLAYSTATE_PLAYING);
    return TAE_RESULT_OK;
  }

  stop();
  sampleRate_ = sampleRate;
  writeFrame_.store(0, std::memory_order_relaxed);
  readFrame_.store(0, std::memory_order_relaxed);
  nextSlBufferIndex_ = 0;

  if (slCreateEngine(&engineObject_, 0, nullptr, 0, nullptr, nullptr) != SL_RESULT_SUCCESS) {
    destroySlObjects();
    return TAE_RESULT_BACKEND_UNAVAILABLE;
  }
  if ((*engineObject_)->Realize(engineObject_, SL_BOOLEAN_FALSE) != SL_RESULT_SUCCESS) {
    destroySlObjects();
    return TAE_RESULT_BACKEND_UNAVAILABLE;
  }
  if ((*engineObject_)->GetInterface(engineObject_, SL_IID_ENGINE, &engineInterface_) != SL_RESULT_SUCCESS) {
    destroySlObjects();
    return TAE_RESULT_BACKEND_UNAVAILABLE;
  }
  if ((*engineInterface_)->CreateOutputMix(engineInterface_, &outputMixObject_, 0, nullptr, nullptr) != SL_RESULT_SUCCESS) {
    destroySlObjects();
    return TAE_RESULT_BACKEND_UNAVAILABLE;
  }
  if ((*outputMixObject_)->Realize(outputMixObject_, SL_BOOLEAN_FALSE) != SL_RESULT_SUCCESS) {
    destroySlObjects();
    return TAE_RESULT_BACKEND_UNAVAILABLE;
  }

  SLDataLocator_AndroidSimpleBufferQueue locBufQ{
      SL_DATALOCATOR_ANDROIDSIMPLEBUFFERQUEUE,
      static_cast<SLuint32>(kNumBuffers)};

  SLAndroidDataFormat_PCM_EX formatFloat{};
  formatFloat.formatType = SL_ANDROID_DATAFORMAT_PCM_EX;
  formatFloat.numChannels = kChannels;
  formatFloat.sampleRate = static_cast<SLuint32>(sampleRate) * 1000u;
  formatFloat.bitsPerSample = 32;
  formatFloat.containerSize = 32;
  formatFloat.channelMask = SL_SPEAKER_FRONT_LEFT | SL_SPEAKER_FRONT_RIGHT;
  formatFloat.endianness = SL_BYTEORDER_LITTLEENDIAN;
  formatFloat.representation = SL_ANDROID_PCM_REPRESENTATION_FLOAT;

  SLDataSource audioSrcFloat{&locBufQ, &formatFloat};
  SLDataLocator_OutputMix locOutMix{SL_DATALOCATOR_OUTPUTMIX, outputMixObject_};
  SLDataSink audioSnk{&locOutMix, nullptr};

  const SLInterfaceID ids[1] = {SL_IID_ANDROIDSIMPLEBUFFERQUEUE};
  const SLboolean req[1] = {SL_BOOLEAN_TRUE};

  useFloatOutput_ = true;
  SLresult res = (*engineInterface_)->CreateAudioPlayer(
      engineInterface_, &playerObject_, &audioSrcFloat, &audioSnk, 1, ids, req);
  if (res != SL_RESULT_SUCCESS) {
    useFloatOutput_ = false;
    SLDataFormat_PCM formatPcm16{};
    formatPcm16.formatType = SL_DATAFORMAT_PCM;
    formatPcm16.numChannels = kChannels;
    formatPcm16.samplesPerSec = static_cast<SLuint32>(sampleRate) * 1000u;
    formatPcm16.bitsPerSample = SL_PCMSAMPLEFORMAT_FIXED_16;
    formatPcm16.containerSize = SL_PCMSAMPLEFORMAT_FIXED_16;
    formatPcm16.channelMask = SL_SPEAKER_FRONT_LEFT | SL_SPEAKER_FRONT_RIGHT;
    formatPcm16.endianness = SL_BYTEORDER_LITTLEENDIAN;
    SLDataSource audioSrcPcm16{&locBufQ, &formatPcm16};
    res = (*engineInterface_)->CreateAudioPlayer(
        engineInterface_, &playerObject_, &audioSrcPcm16, &audioSnk, 1, ids, req);
  }
  if (res != SL_RESULT_SUCCESS || !playerObject_) {
    destroySlObjects();
    return TAE_RESULT_BACKEND_UNAVAILABLE;
  }

  if ((*playerObject_)->Realize(playerObject_, SL_BOOLEAN_FALSE) != SL_RESULT_SUCCESS ||
      (*playerObject_)->GetInterface(playerObject_, SL_IID_PLAY, &playerPlay_) != SL_RESULT_SUCCESS ||
      (*playerObject_)->GetInterface(playerObject_, SL_IID_ANDROIDSIMPLEBUFFERQUEUE, &playerBufferQueue_) != SL_RESULT_SUCCESS) {
    destroySlObjects();
    return TAE_RESULT_BACKEND_UNAVAILABLE;
  }

  if ((*playerBufferQueue_)->RegisterCallback(playerBufferQueue_, &OpenslEsBridgeSink::bufferQueueCallback, this) != SL_RESULT_SUCCESS) {
    destroySlObjects();
    return TAE_RESULT_BACKEND_UNAVAILABLE;
  }

  running_.store(true, std::memory_order_release);
  feederThread_ = std::thread(&OpenslEsBridgeSink::feederLoop, this);

  // Prime OpenSL ES buffer queue before transitioning to PLAYING so callbacks
  // cannot race with the caller's priming loop.
  for (size_t i = 0; i < kNumBuffers; ++i) {
    onBufferConsumed();
  }

  if ((*playerPlay_)->SetPlayState(playerPlay_, SL_PLAYSTATE_PLAYING) != SL_RESULT_SUCCESS) {
    stop();
    return TAE_RESULT_BACKEND_UNAVAILABLE;
  }

  return TAE_RESULT_OK;
}

void OpenslEsBridgeSink::stop() {
  running_.store(false, std::memory_order_release);
  if (feederThread_.joinable()) {
    feederThread_.join();
  }
  if (playerPlay_) {
    (*playerPlay_)->SetPlayState(playerPlay_, SL_PLAYSTATE_STOPPED);
  }
  if (playerBufferQueue_) {
    (*playerBufferQueue_)->Clear(playerBufferQueue_);
  }
  destroySlObjects();
  sampleRate_ = 0;
}

void OpenslEsBridgeSink::destroySlObjects() {
  if (playerObject_) {
    (*playerObject_)->Destroy(playerObject_);
    playerObject_ = nullptr;
    playerPlay_ = nullptr;
    playerBufferQueue_ = nullptr;
  }
  if (outputMixObject_) {
    (*outputMixObject_)->Destroy(outputMixObject_);
    outputMixObject_ = nullptr;
  }
  if (engineObject_) {
    (*engineObject_)->Destroy(engineObject_);
    engineObject_ = nullptr;
    engineInterface_ = nullptr;
  }
}

void OpenslEsBridgeSink::bufferQueueCallback(SLAndroidSimpleBufferQueueItf, void* context) {
  auto* self = static_cast<OpenslEsBridgeSink*>(context);
  if (self && self->running_.load(std::memory_order_acquire)) {
    self->onBufferConsumed();
  }
}

void OpenslEsBridgeSink::onBufferConsumed() {
  if (!playerBufferQueue_ || !running_.load(std::memory_order_acquire)) return;

  const size_t idx = nextSlBufferIndex_;
  nextSlBufferIndex_ = (nextSlBufferIndex_ + 1) % kNumBuffers;

  const uint64_t write = writeFrame_.load(std::memory_order_acquire);
  const uint64_t read = readFrame_.load(std::memory_order_relaxed);
  const uint64_t available = write >= read ? (write - read) : 0;
  const size_t framesToCopy = static_cast<size_t>(
      std::min<uint64_t>(static_cast<uint64_t>(kBufferFrames), available));

  auto& fBuf = floatSlBuffers_[idx];
  for (size_t i = 0; i < framesToCopy; ++i) {
    const size_t ringSlot = static_cast<size_t>((read + i) & static_cast<uint64_t>(kRingCapacityFrames - 1));
    fBuf[i * 2] = ringBuffer_[ringSlot * 2];
    fBuf[i * 2 + 1] = ringBuffer_[ringSlot * 2 + 1];
  }
  if (framesToCopy < kBufferFrames) {
    std::fill(fBuf.begin() + framesToCopy * kChannels, fBuf.end(), 0.0f);
  }
  if (framesToCopy > 0) {
    readFrame_.store(read + static_cast<uint64_t>(framesToCopy), std::memory_order_release);
  }

  if (useFloatOutput_) {
    (*playerBufferQueue_)->Enqueue(
        playerBufferQueue_,
        fBuf.data(),
        static_cast<SLuint32>(kBufferFrames * kChannels * sizeof(float)));
  } else {
    auto& iBuf = pcm16SlBuffers_[idx];
    for (size_t i = 0; i < kBufferFrames * kChannels; ++i) {
      const float clamped = std::clamp(fBuf[i], -1.0f, 1.0f);
      iBuf[i] = static_cast<int16_t>(std::lrintf(clamped * 32767.0f));
    }
    (*playerBufferQueue_)->Enqueue(
        playerBufferQueue_,
        iBuf.data(),
        static_cast<SLuint32>(kBufferFrames * kChannels * sizeof(int16_t)));
  }
}

void OpenslEsBridgeSink::feederLoop() {
  std::vector<float> scratch(kBufferFrames * kChannels, 0.0f);
  unsigned int consecutiveErrors = 0;
  while (running_.load(std::memory_order_acquire)) {
    const uint64_t read = readFrame_.load(std::memory_order_acquire);
    const uint64_t write = writeFrame_.load(std::memory_order_relaxed);
    const uint64_t used = write >= read ? (write - read) : static_cast<uint64_t>(kRingCapacityFrames);
    const size_t freeFrames = used < kRingCapacityFrames
        ? static_cast<size_t>(kRingCapacityFrames - used)
        : 0;

    if (freeFrames >= kBufferFrames) {
      TAE_BridgePcmInfo info{};
      const TAE_Result rc = TAE_PullBridgePcm(engine_, scratch.data(), kBufferFrames, &info);
      if (rc == TAE_RESULT_OK) {
        consecutiveErrors = 0;
        if (info.playing && info.frames > 0) {
          const size_t count = std::min<size_t>(info.frames, freeFrames);
          for (size_t i = 0; i < count; ++i) {
            const size_t slot = static_cast<size_t>((write + i) & static_cast<uint64_t>(kRingCapacityFrames - 1));
            ringBuffer_[slot * 2] = scratch[i * 2];
            ringBuffer_[slot * 2 + 1] = scratch[i * 2 + 1];
          }
          writeFrame_.store(write + static_cast<uint64_t>(count), std::memory_order_release);
          continue;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
      } else {
        ++consecutiveErrors;
        if (consecutiveErrors == 1 || (consecutiveErrors % 100u) == 0u) {
          __android_log_print(
              ANDROID_LOG_WARN,
              "OpenslEsBridgeSink",
              "TAE_PullBridgePcm failed rc=%d (count=%u)",
              static_cast<int>(rc),
              consecutiveErrors);
        }
        const int backoffMs = std::min(50, 5 * static_cast<int>(consecutiveErrors));
        std::this_thread::sleep_for(std::chrono::milliseconds(backoffMs));
      }
    } else {
      std::this_thread::sleep_for(std::chrono::milliseconds(3));
    }
  }
}

}  // namespace twilight::android_ext
