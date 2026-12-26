// Constant-memory streaming render: decoded blocks -> [reverb pre] -> phase vocoder -> cascaded resampler -> [reverb post]
// -> master chain -> raw float32 spool file (peak tracked) -> finalize pass (gain, dither, quantize) -> WAV / RF64.
#pragma once
#include <atomic>
#include "master.h"
#include "resampler.h"
#include "reverb.h"
#include "stretch.h"
#include "wav.h"

namespace dsp {
struct RenderConfig {
  int channels = 2, srcRate = 44100, outRate = 44100, headerRate = 0;   // headerRate 0 = outRate
  double speed = 1.0, pitch = 1.0; int quality = kHigh, fft = 4096;
  double reverb = 0; bool reverbPre = false; double tailSec = 2.0;
  MasterParams master;
  int bits = 24; bool dither = true, normalize = false;
};

class Render {
 public:
  static constexpr size_t kBlock = 4096;
  // sink != nullptr: live mode. Output is appended to memory instead of the spool file and reverb stays adjustable.
  Render(const RenderConfig& c, FILE* spool, std::vector<float>* sink = nullptr)
      : c_(c), spool_(spool), sink_(sink), outCh_(c.channels) {
    for (int ch = 0; ch < c.channels; ch++)   // one stateful resampler per channel
      res_.emplace_back(new Resampler(c.pitch * c.srcRate / c.outRate, c.speed, c.srcRate, c.outRate, c.quality));
    double factor = c.pitch / c.speed;
    if (std::fabs(factor - 1.0) > 1e-6) st_.reset(new Stretcher(c.channels, c.fft, factor));
    int hr = c.headerRate ? c.headerRate : c.outRate;
    if (c.reverb > 0 || sink) rev_.reset(new Reverb(c.reverbPre ? c.srcRate : hr, c.channels));
    if (c.master.enabled) { master_.reset(new MasterChain(hr, c.channels)); master_->setParams(c.master); skip_ = master_->latency(); }
    a_.resize(c.channels); b_.resize(c.channels); r_.resize(c.channels);
  }
  void cancel() { cancelled_ = true; }
  void setReverb(double a) { c_.reverb = a; }
  void setMaster(const MasterParams& p) { if (master_) master_->setParams(p); }
  bool cancelled() const { return cancelled_; }
  uint64_t inFrames() const { return in_; }
  uint64_t written() const { return written_; }
  double peak() const { return peak_; }

  // interleaved float source frames
  bool push(const float* x, size_t frames) {
    DenormalGuard g;
    for (size_t o = 0; o < frames; o += kBlock) {
      if (cancelled_) return false;
      size_t n = std::min(kBlock, frames - o);
      for (int c = 0; c < c_.channels; c++) { a_[c].resize(n); for (size_t i = 0; i < n; i++) a_[c][i] = x[(o + i) * c_.channels + c]; }
      in_ += n; block(n);
    }
    return true;
  }
  // Flushes the pipeline with silence until the exact expected length is on disk.
  bool finish() {
    DenormalGuard g;
    double perSrc = (double)c_.outRate / (c_.speed * c_.srcRate);
    target_ = (uint64_t)std::floor((double)in_ * perSrc) + (c_.reverb > 0 ? (uint64_t)std::ceil(c_.tailSec * c_.outRate) : 0);
    size_t zeros = kBlock; std::vector<float> z(kBlock * c_.channels, 0.f); int stalls = 0;
    while (written_ < target_) {
      if (cancelled_) return false;
      uint64_t before = written_; if (!push(z.data(), zeros)) return false; in_ -= zeros;
      if (written_ == before) { if (++stalls > 4096) break; } else stalls = 0;
    }
    if (spool_) fflush(spool_); return true;
  }
  uint64_t targetFrames() const { return target_; }

  // Reads the spool, applies gain/dither/quantize, writes the WAV. prog(0..1) reports the pass.
  template <class P> bool finalizeWav(FILE* out, P prog, uint64_t forceDataBytes = 0) {
    int hr = c_.headerRate ? c_.headerRate : c_.outRate; bool fl = c_.bits == 32;
    WavWriter w; if (!w.open(out, c_.channels, hr, c_.bits, fl)) return false;
    double ceil = c_.master.enabled && c_.master.limiter ? std::pow(10, c_.master.ceilingDb / 20) : 1.0;
    double target = std::min(0.989, ceil), gain = 1.0;
    if (c_.normalize && peak_ > 0) gain = target / peak_; else if (!fl && peak_ > 1.0) gain = 0.989 / peak_;
    rewind(spool_); uint64_t left = std::min<uint64_t>(target_, written_), done = 0, total = left;
    const size_t chunk = 16384; std::vector<float> in(chunk * c_.channels); std::vector<uint8_t> o(chunk * c_.channels * (c_.bits / 8));
    uint64_t rng = 0x9E3779B97F4A7C15ull;
    auto rnd = [&]() { rng ^= rng << 13; rng ^= rng >> 7; rng ^= rng << 17; return (double)(rng >> 11) / 9007199254740992.0; };
    while (left > 0) {
      if (cancelled_) return false;
      size_t n = (size_t)std::min<uint64_t>(chunk, left), cnt = n * c_.channels;
      if (fread(in.data(), sizeof(float), cnt, spool_) != cnt) return false;
      uint8_t* p = o.data();
      for (size_t i = 0; i < cnt; i++) {
        double v = in[i] * gain;
        if (fl) { float f = (float)v; memcpy(p, &f, 4); p += 4; }
        else if (c_.bits == 24) { double q = std::floor(v * 8388607.0 + 0.5); q = std::min(8388607.0, std::max(-8388608.0, q)); int32_t k = (int32_t)q; p[0] = k; p[1] = k >> 8; p[2] = k >> 16; p += 3; }
        else { double d = c_.dither ? (rnd() + rnd() - 1.0) : 0.0; double q = std::floor(v * 32767.0 + d + 0.5); q = std::min(32767.0, std::max(-32768.0, q)); int16_t k = (int16_t)q; p[0] = k; p[1] = k >> 8; p += 2; }
      }
      if (!w.write(o.data(), p - o.data())) return false;
      left -= n; done += n; prog((double)done / (double)std::max<uint64_t>(1, total));
    }
    return w.finish(forceDataBytes);
  }

 private:
  void block(size_t n) {
    std::vector<std::vector<float>>* cur = &a_; size_t cn = n;
    if (rev_ && c_.reverbPre) for (int c = 0; c < c_.channels; c++) rev_->process(c, (*cur)[c].data(), cn, (float)c_.reverb);
    if (st_) {
      for (int c = 0; c < c_.channels; c++) s_[c].clear();
      const float* ptr[2] = {(*cur)[0].data(), c_.channels > 1 ? (*cur)[1].data() : nullptr};
      st_->process(ptr, cn, s_.data());
      for (int c = 0; c < c_.channels; c++) b_[c].swap(s_[c]);
      cur = &b_; cn = b_[0].size();
    }
    for (int c = 0; c < c_.channels; c++) res_[c]->process((*cur)[c].data(), cn, r_[c]);
    cn = r_[0].size();
    if (rev_ && !c_.reverbPre) for (int c = 0; c < c_.channels; c++) rev_->process(c, r_[c].data(), cn, (float)c_.reverb);
    float* p[2] = {r_[0].data(), c_.channels > 1 ? r_[1].data() : nullptr};
    if (master_) master_->process(p, cn);
    emit(cn);
  }
  void emit(size_t n) {
    size_t from = 0; if (skip_ > 0) { size_t k = std::min<size_t>(skip_, n); skip_ -= (int)k; from = k; }
    out_.resize((n - from) * c_.channels);
    for (size_t i = from; i < n; i++) for (int c = 0; c < c_.channels; c++) {
      float v = r_[c][i]; double a = std::fabs(v); if (a > peak_) peak_ = a; out_[(i - from) * c_.channels + c] = v; }
    if (!out_.empty()) {
      if (sink_) sink_->insert(sink_->end(), out_.begin(), out_.end()); else fwrite(out_.data(), sizeof(float), out_.size(), spool_);
      written_ += out_.size() / c_.channels; }
  }
  RenderConfig c_; FILE* spool_; std::vector<float>* sink_; int outCh_; std::vector<std::unique_ptr<Resampler>> res_; std::unique_ptr<Stretcher> st_; std::unique_ptr<Reverb> rev_; std::unique_ptr<MasterChain> master_;
  std::vector<std::vector<float>> a_, b_, r_, s_ = std::vector<std::vector<float>>(2); std::vector<float> out_;
  int skip_ = 0; uint64_t in_ = 0, written_ = 0, target_ = ~0ull; double peak_ = 0; std::atomic<bool> cancelled_{false};
};
}  // namespace dsp
