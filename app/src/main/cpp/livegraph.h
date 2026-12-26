// 16-bit in / 16-bit out wrapper around Render, so live playback and export run literally the same DSP code.
#pragma once
#include "render.h"
namespace dsp {
class LiveGraph {
 public:
  explicit LiveGraph(RenderConfig c) : c_(c) { c_.tailSec = 0; r_.reset(new Render(c_, nullptr, &out_)); }
  void set(double reverb, const MasterParams& m) { c_.reverb = reverb; r_->setReverb(reverb); r_->setMaster(m); }
  // Fills pcm with whatever is ready. end = true flushes the tail and trims to the exact expected length.
  void process(const int16_t* in, size_t frames, bool end) {
    f_.resize(frames * c_.channels); for (size_t i = 0; i < f_.size(); i++) f_[i] = in[i] / 32768.f;
    out_.clear(); if (frames) r_->push(f_.data(), frames);
    if (end) { r_->finish(); uint64_t extra = r_->written() > r_->targetFrames() ? r_->written() - r_->targetFrames() : 0;
      out_.resize(out_.size() - (size_t)std::min<uint64_t>(extra * c_.channels, out_.size())); }
    // dither only when something actually changed the samples; an untouched signal stays bit-exact
    bool changed = c_.speed != 1.0 || c_.pitch != 1.0 || c_.reverb > 0 || c_.master.enabled;
    pcm.resize(out_.size());
    for (size_t i = 0; i < out_.size(); i++) {
      double d = 0; if (changed) d = rnd() + rnd() - 1.0;
      double q = std::floor((double)out_[i] * 32768.0 + d + 0.5); pcm[i] = (int16_t)std::min(32767.0, std::max(-32768.0, q));
    }
  }
  const std::vector<float>& floats() const { return out_; }
  std::vector<int16_t> pcm;
 private:
  double rnd() { rng_ ^= rng_ << 13; rng_ ^= rng_ >> 7; rng_ ^= rng_ << 17; return (double)(rng_ >> 11) / 9007199254740992.0; }
  RenderConfig c_; std::vector<float> out_, f_; std::unique_ptr<Render> r_; uint64_t rng_ = 0x2545F4914F6CDD1Dull;
};
}  // namespace dsp
