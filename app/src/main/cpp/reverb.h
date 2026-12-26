// Freeverb-style comb + allpass network. Same math as the live ExoPlayer processor so preview and render match.
#pragma once
#include "dsp_common.h"
namespace dsp {
class Reverb {
 public:
  Reverb(int rate, int channels) {
    static const int cl[6] = {1116, 1188, 1277, 1356, 1422, 1491}, al[3] = {556, 441, 341};
    for (int c = 0; c < channels; c++) {
      std::vector<Line> cs, as;
      for (int i = 0; i < 6; i++) cs.push_back(Line(std::max(1, (int)((int64_t)(cl[i] + c * 23) * rate / 44100))));
      for (int i = 0; i < 3; i++) as.push_back(Line(std::max(1, (int)((int64_t)(al[i] + c * 23) * rate / 44100))));
      combs_.push_back(std::move(cs)); passes_.push_back(std::move(as));
    }
  }
  void process(int c, float* x, size_t n, float amount) {
    if (amount <= 0) return;
    for (size_t s = 0; s < n; s++) {
      float in = x[s], y = 0;
      for (auto& l : combs_[c]) { float o = l.b[l.i]; l.low = o * 0.7f + l.low * 0.3f; l.b[l.i] = in * 0.1f + l.low * 0.84f; if (++l.i == (int)l.b.size()) l.i = 0; y += o; }
      for (auto& l : passes_[c]) { float o = l.b[l.i]; l.b[l.i] = y + o * 0.5f; if (++l.i == (int)l.b.size()) l.i = 0; y = o - y; }
      x[s] = in * (1.f - amount * 0.3f) + y * amount;
    }
  }
 private:
  struct Line { std::vector<float> b; int i = 0; float low = 0; explicit Line(int n) : b(n, 0.f) {} };
  std::vector<std::vector<Line>> combs_, passes_;
};
}  // namespace dsp
