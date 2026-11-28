#include "FfmpegExtraTagReader.h"

extern "C" {
#include <libavformat/avformat.h>
#include <libavformat/avio.h>
#include <libavutil/dict.h>
#include <libavutil/error.h>
#include <libavutil/mem.h>
}

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <optional>
#include <sstream>
#include <string>
#include <vector>

namespace twilight::android_ext {
namespace {

struct JniInputState {
  JNIEnv* env = nullptr;
  jobject input = nullptr;
  jbyteArray buffer = nullptr;
  jint bufferCapacity = 0;
  jmethodID sizeMethod = nullptr;
  jmethodID readAtMethod = nullptr;
  int64_t position = 0;
  int64_t totalSize = -1;
};

bool clearException(JNIEnv* env) {
  if (!env || !env->ExceptionCheck()) return false;
  env->ExceptionClear();
  return true;
}

int avioReadPacket(void* opaque, uint8_t* buf, int bufSize) {
  auto* state = static_cast<JniInputState*>(opaque);
  if (!state || !state->env || !state->input || !buf || bufSize <= 0) {
    return AVERROR(EINVAL);
  }
  if (state->totalSize >= 0 && state->position >= state->totalSize) {
    return AVERROR_EOF;
  }
  const jint count = std::min<jint>(bufSize, state->bufferCapacity);
  const jint read = state->env->CallIntMethod(
      state->input,
      state->readAtMethod,
      static_cast<jlong>(state->position),
      state->buffer,
      static_cast<jint>(0),
      count);
  if (clearException(state->env)) {
    return AVERROR(EIO);
  }
  if (read < 0) {
    return AVERROR_EOF;
  }
  if (read == 0) {
    return AVERROR_EOF;
  }
  state->env->GetByteArrayRegion(
      state->buffer, 0, read, reinterpret_cast<jbyte*>(buf));
  if (clearException(state->env)) {
    return AVERROR(EIO);
  }
  state->position += read;
  return read;
}

int64_t avioSeekPacket(void* opaque, int64_t offset, int whence) {
  auto* state = static_cast<JniInputState*>(opaque);
  if (!state) return AVERROR(EINVAL);
  if (whence == AVSEEK_SIZE) {
    return state->totalSize >= 0 ? state->totalSize : AVERROR(ENOSYS);
  }
  int64_t nextPos = -1;
  switch (whence & ~AVSEEK_FORCE) {
    case SEEK_SET:
      nextPos = offset;
      break;
    case SEEK_CUR:
      nextPos = state->position + offset;
      break;
    case SEEK_END:
      if (state->totalSize < 0) return AVERROR(ENOSYS);
      nextPos = state->totalSize + offset;
      break;
    default:
      return AVERROR(EINVAL);
  }
  if (nextPos < 0) return AVERROR(EINVAL);
  state->position = nextPos;
  return state->position;
}

std::string toLowerAscii(std::string s) {
  for (char& ch : s) {
    ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
  }
  return s;
}

std::string trimString(std::string s) {
  size_t start = 0;
  while (start < s.size() && static_cast<unsigned char>(s[start]) <= 0x20) {
    ++start;
  }
  size_t end = s.size();
  while (end > start && static_cast<unsigned char>(s[end - 1]) <= 0x20) {
    --end;
  }
  return s.substr(start, end - start);
}

std::optional<double> parseDbNumber(const char* raw) {
  if (!raw) return std::nullopt;
  char* endPtr = nullptr;
  const double value = std::strtod(raw, &endPtr);
  if (endPtr == raw || !std::isfinite(value)) return std::nullopt;
  return value;
}

std::optional<double> parseR128GainDb(const char* raw) {
  if (!raw) return std::nullopt;
  char* endPtr = nullptr;
  const double value = std::strtod(raw, &endPtr);
  if (endPtr == raw || !std::isfinite(value)) return std::nullopt;
  const std::string lower = toLowerAscii(raw);
  if (lower.find("db") != std::string::npos) {
    return value;
  }
  // R128_*_GAIN is stored in Q7.8 fixed-point dB units (1/256 dB).
  return value / 256.0;
}

bool isLyricsKey(const std::string& lowerKey) {
  if (lowerKey == "lyrics" || lowerKey == "unsyncedlyrics" ||
      lowerKey == "unsynced lyrics" || lowerKey == "uslt" ||
      lowerKey == "sylt" || lowerKey == "\xC2\xA9lyr" || lowerKey == "lyr") {
    return true;
  }
  if (lowerKey.rfind("lyrics-", 0) == 0 || lowerKey.rfind("lyrics_", 0) == 0 ||
      lowerKey.rfind("uslt", 0) == 0) {
    return true;
  }
  return false;
}

// Decodes UTF-8 codepoint and emits pure-ASCII JSON escaping for safety with JNI NewStringUTF.
void appendJsonEscapedUtf8(std::string& out, const std::string& input) {
  out.push_back('"');
  const auto* bytes = reinterpret_cast<const uint8_t*>(input.data());
  const size_t n = input.size();
  size_t i = 0;
  auto hex4 = [&out](uint32_t v) {
    char buf[7];
    std::snprintf(buf, sizeof(buf), "\\u%04x", v & 0xFFFFu);
    out.append(buf);
  };
  while (i < n) {
    const uint8_t b0 = bytes[i];
    if (b0 < 0x80) {
      switch (b0) {
        case '"': out.append("\\\""); break;
        case '\\': out.append("\\\\"); break;
        case '\b': out.append("\\b"); break;
        case '\f': out.append("\\f"); break;
        case '\n': out.append("\\n"); break;
        case '\r': out.append("\\r"); break;
        case '\t': out.append("\\t"); break;
        default:
          if (b0 < 0x20) {
            hex4(b0);
          } else {
            out.push_back(static_cast<char>(b0));
          }
          break;
      }
      ++i;
      continue;
    }
    uint32_t cp = 0xFFFD;
    size_t advance = 1;
    if ((b0 & 0xE0) == 0xC0 && i + 1 < n && (bytes[i + 1] & 0xC0) == 0x80) {
      cp = ((b0 & 0x1Fu) << 6) | (bytes[i + 1] & 0x3Fu);
      advance = 2;
    } else if ((b0 & 0xF0) == 0xE0 && i + 2 < n &&
               (bytes[i + 1] & 0xC0) == 0x80 && (bytes[i + 2] & 0xC0) == 0x80) {
      cp = ((b0 & 0x0Fu) << 12) | ((bytes[i + 1] & 0x3Fu) << 6) | (bytes[i + 2] & 0x3Fu);
      advance = 3;
    } else if ((b0 & 0xF8) == 0xF0 && i + 3 < n &&
               (bytes[i + 1] & 0xC0) == 0x80 && (bytes[i + 2] & 0xC0) == 0x80 &&
               (bytes[i + 3] & 0xC0) == 0x80) {
      cp = ((b0 & 0x07u) << 18) | ((bytes[i + 1] & 0x3Fu) << 12) |
           ((bytes[i + 2] & 0x3Fu) << 6) | (bytes[i + 3] & 0x3Fu);
      advance = 4;
    }
    i += advance;
    if (cp <= 0xFFFFu) {
      hex4(cp);
    } else if (cp <= 0x10FFFFu) {
      cp -= 0x10000u;
      hex4(0xD800u + (cp >> 10));
      hex4(0xDC00u + (cp & 0x3FFu));
    } else {
      hex4(0xFFFDu);
    }
  }
  out.push_back('"');
}

void appendUtf8Codepoint(std::string& out, uint32_t cp) {
  if (cp < 0x80) {
    out.push_back(static_cast<char>(cp));
  } else if (cp < 0x800) {
    out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
    out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
  } else if (cp < 0x10000) {
    out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
    out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
    out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
  } else if (cp <= 0x10FFFF) {
    out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
    out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
    out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
    out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
  }
}

std::string decodeId3String(uint8_t encoding, const uint8_t* data, size_t len, size_t* consumed) {
  if (encoding == 0 || encoding == 3) {
    // ISO-8859-1 or UTF-8, single NUL terminated
    size_t end = 0;
    while (end < len && data[end] != 0) ++end;
    *consumed = (end < len) ? end + 1 : len;
    if (encoding == 3) {
      return std::string(reinterpret_cast<const char*>(data), end);
    }
    std::string utf8;
    utf8.reserve(end * 2);
    for (size_t i = 0; i < end; ++i) {
      appendUtf8Codepoint(utf8, data[i]);
    }
    return utf8;
  }
  // UTF-16 (encoding 1 with BOM, 2 UTF-16BE)
  size_t end = 0;
  while (end + 1 < len && !(data[end] == 0 && data[end + 1] == 0)) {
    end += 2;
  }
  *consumed = (end + 1 < len) ? end + 2 : len;
  bool littleEndian = false;
  size_t start = 0;
  if (encoding == 1 && end >= 2) {
    if (data[0] == 0xFF && data[1] == 0xFE) {
      littleEndian = true;
      start = 2;
    } else if (data[0] == 0xFE && data[1] == 0xFF) {
      littleEndian = false;
      start = 2;
    }
  }
  std::string utf8;
  for (size_t i = start; i + 1 < end; i += 2) {
    const uint16_t unit = littleEndian
        ? static_cast<uint16_t>(data[i] | (data[i + 1] << 8))
        : static_cast<uint16_t>((data[i] << 8) | data[i + 1]);
    if (unit >= 0xD800 && unit <= 0xDBFF && i + 3 < end) {
      const uint16_t low = littleEndian
          ? static_cast<uint16_t>(data[i + 2] | (data[i + 3] << 8))
          : static_cast<uint16_t>((data[i + 2] << 8) | data[i + 3]);
      if (low >= 0xDC00 && low <= 0xDFFF) {
        const uint32_t cp = 0x10000u + (((unit - 0xD800u) << 10) | (low - 0xDC00u));
        appendUtf8Codepoint(utf8, cp);
        i += 2;
        continue;
      }
    }
    appendUtf8Codepoint(utf8, unit);
  }
  return utf8;
}

std::string parseId3v2Sylt(AVIOContext* pb) {
  if (!pb) return {};
  if (avio_seek(pb, 0, SEEK_SET) < 0) return {};
  uint8_t header[10]{};
  if (avio_read(pb, header, 10) != 10) return {};
  if (header[0] != 'I' || header[1] != 'D' || header[2] != '3') return {};
  const uint8_t major = header[3];
  if (major != 3 && major != 4) return {};
  const uint8_t flags = header[5];
  const uint32_t tagSize =
      ((header[6] & 0x7Fu) << 21) | ((header[7] & 0x7Fu) << 14) |
      ((header[8] & 0x7Fu) << 7) | (header[9] & 0x7Fu);
  if (tagSize == 0 || tagSize > 2u * 1024u * 1024u) return {};

  std::vector<uint8_t> buf(tagSize);
  const int got = avio_read(pb, buf.data(), static_cast<int>(tagSize));
  if (got <= 10) return {};
  const size_t limit = static_cast<size_t>(got);
  size_t pos = 0;
  // Skip optional extended header
  if ((flags & 0x40u) != 0 && limit >= 4) {
    const uint32_t rawExtSize = major == 4
        ? (((buf[0] & 0x7Fu) << 21) | ((buf[1] & 0x7Fu) << 14) | ((buf[2] & 0x7Fu) << 7) | (buf[3] & 0x7Fu))
        : ((static_cast<uint32_t>(buf[0]) << 24) | (static_cast<uint32_t>(buf[1]) << 16) |
           (static_cast<uint32_t>(buf[2]) << 8) | static_cast<uint32_t>(buf[3]));
    if (major == 4) {
      if (static_cast<size_t>(rawExtSize) <= limit) pos = static_cast<size_t>(rawExtSize);
    } else if (static_cast<size_t>(rawExtSize) <= limit - 4u) {
      pos = static_cast<size_t>(rawExtSize) + 4u;
    }
  }

  while (limit >= 10 && pos <= limit - 10) {
    if (buf[pos] == 0) break;  // ID3 padding
    const char id[5] = {
        static_cast<char>(buf[pos]), static_cast<char>(buf[pos + 1]),
        static_cast<char>(buf[pos + 2]), static_cast<char>(buf[pos + 3]), '\0'
    };
    const uint32_t frameSize = major == 4
        ? (((buf[pos + 4] & 0x7Fu) << 21) | ((buf[pos + 5] & 0x7Fu) << 14) |
           ((buf[pos + 6] & 0x7Fu) << 7) | (buf[pos + 7] & 0x7Fu))
        : ((buf[pos + 4] << 24) | (buf[pos + 5] << 16) | (buf[pos + 6] << 8) | buf[pos + 7]);
    pos += 10;
    if (frameSize == 0 || static_cast<size_t>(frameSize) > limit - pos) break;
    if (std::strcmp(id, "SYLT") == 0 && frameSize >= 7) {
      const uint8_t* f = buf.data() + pos;
      const uint8_t enc = f[0];
      const uint8_t tsFormat = f[4];
      if (tsFormat == 2) {  // milliseconds
        size_t offset = 6;
        size_t descLen = 0;
        decodeId3String(enc, f + offset, frameSize - offset, &descLen);
        offset += descLen;
        std::ostringstream lrc;
        bool anyLine = false;
        while (offset < frameSize) {
          size_t textLen = 0;
          std::string lineText = decodeId3String(enc, f + offset, frameSize - offset, &textLen);
          offset += textLen;
          if (offset + 4 > frameSize) break;
          const uint32_t ms = (static_cast<uint32_t>(f[offset]) << 24) |
                              (static_cast<uint32_t>(f[offset + 1]) << 16) |
                              (static_cast<uint32_t>(f[offset + 2]) << 8) |
                              static_cast<uint32_t>(f[offset + 3]);
          offset += 4;
          for (char& c : lineText) {
            if (c == '\r' || c == '\n') c = ' ';
          }
          const uint32_t mins = ms / 60000u;
          const uint32_t secs = (ms % 60000u) / 1000u;
          const uint32_t centis = (ms % 1000u) / 10u;
          char ts[24];
          std::snprintf(ts, sizeof(ts), "[%02u:%02u.%02u]", mins, secs, centis);
          if (anyLine) lrc << '\n';
          lrc << ts << trimString(lineText);
          anyLine = true;
        }
        if (anyLine) return lrc.str();
      }
    }
    pos += frameSize;
  }
  return {};
}

}  // namespace

std::string extractExtraMetadataJson(JNIEnv* env, const std::string& source, jobject inputObj) {
  AVFormatContext* fmtCtx = nullptr;
  AVIOContext* avioCtx = nullptr;
  JniInputState inputState{};
  bool usingCustomIo = false;

  if (env && inputObj) {
    jclass cls = env->GetObjectClass(inputObj);
    if (cls) {
      inputState.env = env;
      inputState.input = inputObj;
      inputState.sizeMethod = env->GetMethodID(cls, "size", "()J");
      inputState.readAtMethod = env->GetMethodID(cls, "readAt", "(J[BII)I");
      env->DeleteLocalRef(cls);
      if (inputState.sizeMethod && inputState.readAtMethod) {
        inputState.totalSize = env->CallLongMethod(inputObj, inputState.sizeMethod);
        if (clearException(env)) inputState.totalSize = -1;
        constexpr jint kIoBufSize = 65536;
        inputState.buffer = env->NewByteArray(kIoBufSize);
        inputState.bufferCapacity = kIoBufSize;
        if (inputState.buffer) {
          auto* avioBuf = static_cast<uint8_t*>(av_malloc(kIoBufSize));
          if (avioBuf) {
            avioCtx = avio_alloc_context(
                avioBuf, kIoBufSize, 0, &inputState, &avioReadPacket, nullptr, &avioSeekPacket);
            if (avioCtx) {
              fmtCtx = avformat_alloc_context();
              if (fmtCtx) {
                fmtCtx->pb = avioCtx;
                fmtCtx->flags |= AVFMT_FLAG_CUSTOM_IO;
                usingCustomIo = true;
              }
            } else {
              av_free(avioBuf);
            }
          }
        }
      }
    }
  }

  int openRc = -1;
  if (usingCustomIo && fmtCtx) {
    openRc = avformat_open_input(&fmtCtx, nullptr, nullptr, nullptr);
  } else if (!usingCustomIo && !inputObj && !source.empty()) {
    openRc = avformat_open_input(&fmtCtx, source.c_str(), nullptr, nullptr);
  }

  std::string embeddedLyrics;
  std::optional<double> rgTrackGain;
  std::optional<double> rgAlbumGain;
  std::optional<double> rgTrackPeak;
  std::optional<double> rgAlbumPeak;
  std::optional<double> r128TrackGain;
  std::optional<double> r128AlbumGain;

  auto scanDict = [&](AVDictionary* dict) {
    if (!dict) return;
    AVDictionaryEntry* entry = nullptr;
    while ((entry = av_dict_get(dict, "", entry, AV_DICT_IGNORE_SUFFIX)) != nullptr) {
      if (!entry->key || !entry->value) continue;
      const std::string keyLower = toLowerAscii(entry->key);
      if (embeddedLyrics.empty() && isLyricsKey(keyLower)) {
        const std::string text = trimString(entry->value);
        if (!text.empty()) embeddedLyrics = text;
      } else if (!rgTrackGain && keyLower == "replaygain_track_gain") {
        rgTrackGain = parseDbNumber(entry->value);
      } else if (!rgAlbumGain && keyLower == "replaygain_album_gain") {
        rgAlbumGain = parseDbNumber(entry->value);
      } else if (!rgTrackPeak && keyLower == "replaygain_track_peak") {
        rgTrackPeak = parseDbNumber(entry->value);
      } else if (!rgAlbumPeak && keyLower == "replaygain_album_peak") {
        rgAlbumPeak = parseDbNumber(entry->value);
      } else if (!r128TrackGain && keyLower == "r128_track_gain") {
        r128TrackGain = parseR128GainDb(entry->value);
      } else if (!r128AlbumGain && keyLower == "r128_album_gain") {
        r128AlbumGain = parseR128GainDb(entry->value);
      }
    }
  };

  if (openRc >= 0 && fmtCtx) {
    avformat_find_stream_info(fmtCtx, nullptr);
    scanDict(fmtCtx->metadata);
    for (unsigned int i = 0; i < fmtCtx->nb_streams; ++i) {
      if (fmtCtx->streams[i]) {
        scanDict(fmtCtx->streams[i]->metadata);
      }
    }
    if (embeddedLyrics.empty() && fmtCtx->pb) {
      embeddedLyrics = parseId3v2Sylt(fmtCtx->pb);
    }
  }

  if (fmtCtx) {
    avformat_close_input(&fmtCtx);
  }
  if (avioCtx) {
    av_freep(&avioCtx->buffer);
    avio_context_free(&avioCtx);
  }
  if (env && inputState.buffer) {
    env->DeleteLocalRef(inputState.buffer);
  }

  std::string json = "{";
  bool first = true;
  auto addComma = [&]() {
    if (!first) json.push_back(',');
    first = false;
  };
  if (!embeddedLyrics.empty()) {
    addComma();
    json.append("\"embeddedLyrics\":");
    appendJsonEscapedUtf8(json, embeddedLyrics);
  }
  auto addNum = [&](const char* key, const std::optional<double>& val) {
    if (!val || !std::isfinite(*val)) return;
    addComma();
    char numBuf[64];
    std::snprintf(numBuf, sizeof(numBuf), "%.6f", *val);
    json.push_back('"');
    json.append(key);
    json.append("\":");
    json.append(numBuf);
  };
  addNum("replayGainTrackGain", rgTrackGain);
  addNum("replayGainAlbumGain", rgAlbumGain);
  addNum("replayGainTrackPeak", rgTrackPeak);
  addNum("replayGainAlbumPeak", rgAlbumPeak);
  addNum("r128TrackGain", r128TrackGain);
  addNum("r128AlbumGain", r128AlbumGain);
  json.push_back('}');
  return json;
}

}  // namespace twilight::android_ext
