// WAV / RF64 streaming writer with header backpatching, plus bit-exact header-only sample-rate rewriting for WAV and FLAC.
#pragma once
#include <cstdio>
#include <unistd.h>
#include "dsp_common.h"
namespace dsp {
inline void put32(uint8_t* p, uint32_t v) { for (int i = 0; i < 4; i++) p[i] = (uint8_t)(v >> (8 * i)); }
inline void put64(uint8_t* p, uint64_t v) { for (int i = 0; i < 8; i++) p[i] = (uint8_t)(v >> (8 * i)); }
inline void put16(uint8_t* p, uint16_t v) { p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); }

class WavWriter {
 public:
  // The file always starts with a reserved JUNK chunk that becomes the RF64 ds64 chunk if the file grows past 4 GiB.
  bool open(FILE* f, int channels, int rate, int bits, bool isFloat) {
    f_ = f; ch_ = channels; isFloat_ = isFloat; dataBytes_ = 0; std::vector<uint8_t> h(256, 0); size_t o = 0;
    auto tag = [&](const char* t) { memcpy(&h[o], t, 4); o += 4; };
    tag("RIFF"); o += 4; tag("WAVE"); tag("JUNK"); put32(&h[o], 28); o += 4; o += 28;
    tag("fmt "); int fmtSize = isFloat ? 18 : 16; put32(&h[o], fmtSize); o += 4;
    put16(&h[o], isFloat ? 3 : 1); put16(&h[o + 2], (uint16_t)channels); put32(&h[o + 4], rate);
    put32(&h[o + 8], rate * channels * (bits / 8)); put16(&h[o + 12], (uint16_t)(channels * (bits / 8))); put16(&h[o + 14], (uint16_t)bits);
    if (isFloat) put16(&h[o + 16], 0);
    o += fmtSize;
    if (isFloat) { tag("fact"); put32(&h[o], 4); o += 4; factOff_ = o; o += 4; }
    tag("data"); dataSizeOff_ = o; o += 4; hdr_ = o; frameBytes_ = channels * (bits / 8);
    return fwrite(h.data(), 1, hdr_, f_) == hdr_;
  }
  bool write(const void* p, size_t bytes) { dataBytes_ += bytes; return fwrite(p, 1, bytes, f_) == bytes; }
  // forceDataBytes != 0 lets tests exercise the >4 GiB path without writing 4 GiB.
  bool finish(uint64_t forceDataBytes = 0) {
    uint64_t data = forceDataBytes ? forceDataBytes : dataBytes_;
    if (!forceDataBytes && (data & 1)) { uint8_t z = 0; fwrite(&z, 1, 1, f_); }
    uint64_t riff = hdr_ - 8 + data + (data & 1), frames = frameBytes_ ? data / frameBytes_ : 0; uint8_t b[32];
    auto at = [&](long off, const uint8_t* v, size_t n) { return fseeko(f_, off, SEEK_SET) == 0 && fwrite(v, 1, n, f_) == n; };
    bool big = riff > 0xFFFFFFFFull; bool ok = true;
    if (big) {
      ok &= at(0, (const uint8_t*)"RF64", 4); put32(b, 0xFFFFFFFFu); ok &= at(4, b, 4);
      ok &= at(12, (const uint8_t*)"ds64", 4); put32(b, 28); ok &= at(16, b, 4);
      put64(b, riff); put64(b + 8, data); put64(b + 16, frames); put32(b + 24, 0); ok &= at(20, b, 28);
      put32(b, 0xFFFFFFFFu); ok &= at(dataSizeOff_, b, 4); if (isFloat_) ok &= at(factOff_, b, 4);
    } else {
      put32(b, (uint32_t)riff); ok &= at(4, b, 4); put32(b, (uint32_t)data); ok &= at(dataSizeOff_, b, 4);
      if (isFloat_) { put32(b, (uint32_t)frames); ok &= at(factOff_, b, 4); }
    }
    fflush(f_); return ok;
  }
  uint64_t dataBytes() const { return dataBytes_; }
 private:
  FILE* f_ = nullptr; int ch_ = 0; bool isFloat_ = false; uint64_t dataBytes_ = 0, frameBytes_ = 0; size_t hdr_ = 0, dataSizeOff_ = 0, factOff_ = 0;
};

enum Container { kOther = 0, kWav = 1, kFlac = 2 };
inline int sniff(int fd) {
  uint8_t h[12]; if (pread(fd, h, 12, 0) != 12) return kOther;
  if ((!memcmp(h, "RIFF", 4) || !memcmp(h, "RF64", 4)) && !memcmp(h + 8, "WAVE", 4)) return kWav;
  if (!memcmp(h, "fLaC", 4)) return kFlac;
  return kOther;
}

inline uint8_t crc8(const uint8_t* p, size_t n) { uint8_t c = 0; for (size_t i = 0; i < n; i++) { c ^= p[i]; for (int b = 0; b < 8; b++) c = (uint8_t)((c & 0x80) ? (c << 1) ^ 0x07 : c << 1); } return c; }
struct Crc16 {
  uint16_t t[256];
  Crc16() { for (int i = 0; i < 256; i++) { uint16_t c = (uint16_t)(i << 8); for (int b = 0; b < 8; b++) c = (uint16_t)((c & 0x8000) ? (c << 1) ^ 0x8005 : c << 1); t[i] = c; } }
  uint16_t step(uint16_t c, uint8_t v) const { return (uint16_t)((c << 8) ^ t[(c >> 8) ^ v]); }
};
// Length of a valid FLAC frame header at p (including its CRC-8), or 0.
inline size_t flacHeader(const uint8_t* p, size_t n) {
  if (n < 6 || p[0] != 0xFF || (p[1] & 0xFE) != 0xF8) return 0;
  int bs = p[2] >> 4, sr = p[2] & 0xF; if (bs == 0 || sr == 15 || (p[3] >> 4) > 10 || (p[3] & 1)) return 0;
  uint8_t u = p[4]; size_t len = u < 0x80 ? 1 : (u >> 5) == 6 ? 2 : (u >> 4) == 14 ? 3 : (u >> 3) == 30 ? 4 : (u >> 2) == 62 ? 5 : (u >> 1) == 126 ? 6 : u == 0xFE ? 7 : 0;
  if (!len) return 0;
  size_t h = 4 + len + (bs == 6 ? 1 : bs == 7 ? 2 : 0) + (sr == 12 ? 1 : (sr == 13 || sr == 14) ? 2 : 0);
  if (h + 1 > n || crc8(p, h) != p[h]) return 0;
  return h + 1;
}
inline bool writeAll(int fd, const uint8_t* p, size_t n) { while (n) { ssize_t k = write(fd, p, n); if (k <= 0) return false; p += k; n -= k; } return true; }

// Every FLAC frame header repeats the sample-rate code, so STREAMINFO alone is not enough: each frame's code is reset to
// "use STREAMINFO" and its CRC-8 / CRC-16 are recomputed. Compressed audio subframes are copied untouched.
inline int rewriteFlacFrames(int inFd, int outFd, off_t pos) {
  Crc16 crc; std::vector<uint8_t> buf; size_t start = 0; bool eof = false;
  auto fill = [&](size_t need) { while (!eof && buf.size() < need) { size_t old = buf.size(); buf.resize(old + (1 << 18)); ssize_t k = pread(inFd, buf.data() + old, 1 << 18, pos); if (k <= 0) { buf.resize(old); eof = true; } else { buf.resize(old + k); pos += k; } } };
  for (;;) {
    if (start > (1u << 20)) { buf.erase(buf.begin(), buf.begin() + start); start = 0; }
    fill(start + 32); if (start >= buf.size()) return 0;
    size_t h = flacHeader(&buf[start], buf.size() - start); if (!h) return -1;
    uint16_t c = 0; size_t done = start, end = 0;                     // c = CRC of buf[start, done)
    for (size_t q = start + h + 2; !end; q++) {
      fill(q + 32);
      if (q >= buf.size()) { if (!eof || q > buf.size()) return -1; }
      while (done < q - 2) c = crc.step(c, buf[done++]);
      bool match = c == (uint16_t)((buf[q - 2] << 8) | buf[q - 1]);
      if (q == buf.size()) { if (!match) return -1; end = q; }
      else if (match && flacHeader(&buf[q], buf.size() - q)) end = q;
      if (end == 0 && q - start > (8u << 20)) return -1;
    }
    std::vector<uint8_t> frame(buf.begin() + start, buf.begin() + end - 2);
    int code = frame[2] & 0xF; if (code >= 12) return -1;            // explicit in-header rates are not rewritten
    frame[2] &= 0xF0; frame[h - 1] = crc8(frame.data(), h - 1);
    uint16_t f = 0; for (uint8_t v : frame) f = crc.step(f, v); frame.push_back((uint8_t)(f >> 8)); frame.push_back((uint8_t)f);
    if (!writeAll(outFd, frame.data(), frame.size())) return -3;
    start = end;
  }
}

// Copies inFd to outFd changing only the stored sample rate. Every audio byte is copied untouched.
// Returns 0 on success, -1 unsupported/corrupt, -2 rate out of range for the container, -3 I/O error.
inline int rewriteHeader(int inFd, int outFd, uint32_t newRate) {
  std::vector<uint8_t> head(65536); ssize_t got = pread(inFd, head.data(), head.size(), 0); if (got < 44) return -1; head.resize(got);
  int kind = sniff(inFd);
  if (kind == kWav) {
    size_t p = 12; bool found = false;
    while (p + 8 <= head.size()) {
      uint32_t sz = head[p + 4] | head[p + 5] << 8 | head[p + 6] << 16 | (uint32_t)head[p + 7] << 24;
      if (!memcmp(&head[p], "fmt ", 4)) {
        if (p + 8 + 16 > head.size()) return -1;
        uint8_t* f = &head[p + 8]; uint16_t align = f[12] | f[13] << 8;
        put32(f + 4, newRate); put32(f + 8, newRate * align); found = true; break;
      }
      p += 8 + sz + (sz & 1);
    }
    if (!found) return -1;
  } else if (kind == kFlac) {
    if (newRate == 0 || newRate > 1048575u) return -2;
    if (got < 8 + 34 || (head[4] & 0x7F) != 0) return -1;           // first block must be STREAMINFO
    uint8_t* s = &head[8];
    s[10] = (uint8_t)(newRate >> 12); s[11] = (uint8_t)(newRate >> 4); s[12] = (uint8_t)((s[12] & 0x0F) | ((newRate & 0xF) << 4));
    // copy every metadata block untouched (art can be large), then rewrite the frame headers
    off_t p = 4; bool lastBlock = false;
    while (!lastBlock) {
      uint8_t bh[4]; if (pread(inFd, bh, 4, p) != 4) return -1;
      lastBlock = bh[0] & 0x80; size_t len = 4 + ((size_t)bh[1] << 16 | (size_t)bh[2] << 8 | bh[3]);
      std::vector<uint8_t> block(len); if (pread(inFd, block.data(), len, p) != (ssize_t)len) return -1;
      if (p == 4) memcpy(block.data() + 4, s, 34);
      if (p == 4 && !writeAll(outFd, (const uint8_t*)"fLaC", 4)) return -3;
      if (!writeAll(outFd, block.data(), len)) return -3;
      p += len;
    }
    return rewriteFlacFrames(inFd, outFd, p);
  } else return -1;
  size_t w = 0; while (w < head.size()) { ssize_t k = write(outFd, head.data() + w, head.size() - w); if (k <= 0) return -3; w += k; }
  std::vector<uint8_t> buf(1 << 20); off_t pos = head.size();
  for (;;) {
    ssize_t k = pread(inFd, buf.data(), buf.size(), pos); if (k < 0) return -3; if (k == 0) break;
    size_t o = 0; while (o < (size_t)k) { ssize_t m = write(outFd, buf.data() + o, k - o); if (m <= 0) return -3; o += m; }
    pos += k;
  }
  return 0;
}
}  // namespace dsp
