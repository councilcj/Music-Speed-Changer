// Master compensation: sub HPF, speed-scaled tonal rebalance, mid/side low-end focus, and a 4x oversampled true-peak limiter.
#pragma once
#include <deque>
#include "dsp_common.h"
namespace dsp {
inline double smooth01(double x) { x = std::min(1.0, std::max(0.0, x)); return x * x * (3 - 2 * x); }

struct MasterParams {
  bool enabled = false, autoScale = true, msOn = false, limiter = true;
  double speed = 1.0;                     // ratio used by Auto-Scale
  double hpfHz = 0, mudDb = 0, airDb = 0, lowDb = 0, presDb = 0;  // manual values (used when autoScale == false); hpfHz 0 = off
  double sHpfHz = 100, ceilingDb = -1.0;
};
struct Resolved { double hpf = 0, mudHz = 200, mudDb = 0, airDb = 0, lowDb = 0, presDb = 0; };

inline Resolved resolve(const MasterParams& p) {
  Resolved r;
  if (!p.autoScale) { r.hpf = p.hpfHz; r.mudDb = p.mudDb; r.airDb = p.airDb; r.lowDb = p.lowDb; r.presDb = p.presDb; r.mudHz = 200 * std::sqrt(std::min(1.0, p.speed)); return r; }
  double s = p.speed, a = std::fabs(std::log2(s)), k = smooth01(a / 0.5), ramp = smooth01(a / 0.05);
  if (s < 1.0) {
    r.hpf = 20 + 10 * smooth01((1 - s) / 0.15);
    r.mudHz = 200 * std::sqrt(s); r.mudDb = -2.0 * k;
    r.airDb = (1.0 + 1.5 * k) * ramp;
  } else if (s > 1.0) {
    r.lowDb = (1.0 + 2.0 * k) * ramp; r.presDb = -2.0 * k;
  }
  return r;
}

struct Biquad {
  double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1 = 0, z2 = 0; bool on = false;
  void set(double nb0, double nb1, double nb2, double a0, double na1, double na2) { b0 = nb0 / a0; b1 = nb1 / a0; b2 = nb2 / a0; a1 = na1 / a0; a2 = na2 / a0; on = true; }
  static double w0(double f, double sr) { return 2 * kPi * std::min(f, 0.45 * sr) / sr; }
  void highpass(double f, double sr, double Q = 0.70710678) { double w = w0(f, sr), c = std::cos(w), al = std::sin(w) / (2 * Q); set((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al); }
  void peaking(double f, double sr, double Q, double dB) { if (std::fabs(dB) < 0.01) { on = false; return; } double w = w0(f, sr), c = std::cos(w), al = std::sin(w) / (2 * Q), A = std::pow(10, dB / 40);
    set(1 + al * A, -2 * c, 1 - al * A, 1 + al / A, -2 * c, 1 - al / A); }
  void lowShelf(double f, double sr, double dB) { if (std::fabs(dB) < 0.01) { on = false; return; } double w = w0(f, sr), c = std::cos(w), al = std::sin(w) / (2 * 0.70710678), A = std::pow(10, dB / 40), be = 2 * std::sqrt(A) * al;
    set(A * ((A + 1) - (A - 1) * c + be), 2 * A * ((A - 1) - (A + 1) * c), A * ((A + 1) - (A - 1) * c - be), (A + 1) + (A - 1) * c + be, -2 * ((A - 1) + (A + 1) * c), (A + 1) + (A - 1) * c - be); }
  void highShelf(double f, double sr, double dB) { if (std::fabs(dB) < 0.01) { on = false; return; } double w = w0(f, sr), c = std::cos(w), al = std::sin(w) / (2 * 0.70710678), A = std::pow(10, dB / 40), be = 2 * std::sqrt(A) * al;
    set(A * ((A + 1) + (A - 1) * c + be), -2 * A * ((A - 1) + (A + 1) * c), A * ((A + 1) + (A - 1) * c - be), (A + 1) - (A - 1) * c + be, 2 * ((A - 1) - (A + 1) * c), (A + 1) - (A - 1) * c - be); }
  inline double tick(double x) { if (!on) return x; double y = b0 * x + z1; z1 = b1 * x - a1 * y + z2; z2 = b2 * x - a2 * y; return y; }
};

class TruePeakLimiter {
 public:
  TruePeakLimiter(int sr, int channels, double ceilingDb) : C_(channels), sr_(sr), ceil_(std::pow(10, ceilingDb / 20)) {
    D_ = std::max(48, (int)std::lround(0.0015 * sr)); W_ = D_ - kLag + 1;
    dl_.assign(C_, std::vector<float>(D_, 0.f)); hist_.assign(C_, std::vector<float>(kTaps, 0.f));
    for (int j = 1; j < kOver; j++) { double s = 0; for (int i = 0; i < kTaps; i++) { double d = i - (kMid + j / (double)kOver); kern_[j][i] = (float)(sincPi(d) * kaiser(d / (kTaps / 2), 6.0)); s += kern_[j][i]; }
      for (int i = 0; i < kTaps; i++) kern_[j][i] /= (float)s; }
    gm_.assign(W_, 1.f); gsum_ = W_; relFast_ = 1 - std::exp(-1.0 / (0.050 * sr)); relSlow_ = 1 - std::exp(-1.0 / (0.300 * sr));
    avgCoef_ = 1 - std::exp(-1.0 / (0.200 * sr));
  }
  void setCeiling(double db) { ceil_ = std::pow(10, db / 20); }
  int latency() const { return D_; }
  void process(float* const* x, size_t n) {
    for (size_t s = 0; s < n; s++) {
      float peak = 0;
      for (int c = 0; c < C_; c++) {
        auto& h = hist_[c]; std::memmove(h.data(), h.data() + 1, (kTaps - 1) * sizeof(float)); h[kTaps - 1] = x[c][s];
        peak = std::max(peak, std::fabs(h[kMid]));
        for (int j = 1; j < kOver; j++) peak = std::max(peak, std::fabs(dot(kern_[j], h.data(), kTaps)));
      }
      float r = peak > ceil_ ? (float)(ceil_ / peak) : 1.f;
      while (!dq_.empty() && dq_.back().second >= r) dq_.pop_back();      // monotonic deque: min over the last W_ requirements
      dq_.emplace_back(t_, r); while (dq_.front().first <= t_ - W_) dq_.pop_front(); t_++;
      float mn = dq_.front().second;
      gsum_ -= gm_[gi_]; gm_[gi_] = mn; gsum_ += mn; gi_ = (gi_ + 1) % W_;   // moving average of the min curve = attack ramp
      if ((t_ & 0xFFFFF) == 0) { gsum_ = 0; for (float v : gm_) gsum_ += v; }
      float ma = (float)(gsum_ / W_);
      float redDb = ma < 1.f ? -20.f * std::log10(std::max(ma, 1e-6f)) : 0.f;
      avgRed_ += avgCoef_ * (redDb - avgRed_);
      double rel = relFast_ + (relSlow_ - relFast_) * smooth01(avgRed_ / 6.0);
      float relaxed = (float)(g_ + (1.0 - g_) * rel);
      g_ = std::min(ma, relaxed);
      for (int c = 0; c < C_; c++) { float d = dl_[c][di_]; dl_[c][di_] = hist_[c][kTaps - 1]; x[c][s] = d * g_; }
      di_ = (di_ + 1) % D_;
    }
  }
 private:
  static constexpr int kTaps = 48, kOver = 8, kMid = kTaps / 2 - 1, kLag = kTaps - 1 - kMid;
  int C_, sr_, D_, W_; double ceil_; std::vector<std::vector<float>> dl_, hist_; float kern_[kOver][kTaps];
  std::vector<float> gm_; std::deque<std::pair<int64_t, float>> dq_; int64_t t_ = 0; int gi_ = 0, di_ = 0; double gsum_ = 0; float g_ = 1.f, avgRed_ = 0; double relFast_, relSlow_, avgCoef_;
};

class MasterChain {
 public:
  MasterChain(int sr, int channels) : sr_(sr), C_(channels) { hp_.resize(channels); mud_.resize(channels); air_.resize(channels); low_.resize(channels); pres_.resize(channels); }
  void setParams(const MasterParams& p) {
    p_ = p; Resolved r = resolve(p);
    for (int c = 0; c < C_; c++) {
      if (r.hpf > 1.0) { hp_[c].highpass(r.hpf, sr_); } else hp_[c].on = false;
      mud_[c].peaking(r.mudHz, sr_, 0.9, r.mudDb); air_[c].highShelf(9000, sr_, r.airDb);
      low_[c].lowShelf(110, sr_, r.lowDb); pres_[c].peaking(3500, sr_, 1.2, r.presDb);
    }
    if (C_ == 2) sHp_.highpass(std::min(180.0, std::max(60.0, p.sHpfHz)), sr_);
    if (!lim_) lim_.reset(new TruePeakLimiter(sr_, C_, p.ceilingDb)); else lim_->setCeiling(p.ceilingDb);
  }
  int latency() const { return p_.limiter && lim_ ? lim_->latency() : 0; }
  void process(float* const* x, size_t n) {
    for (size_t s = 0; s < n; s++) {
      for (int c = 0; c < C_; c++) { double v = x[c][s]; v = hp_[c].tick(v); v = mud_[c].tick(v); v = air_[c].tick(v); v = low_[c].tick(v); v = pres_[c].tick(v); x[c][s] = (float)v; }
      if (C_ == 2 && p_.msOn) { double m = 0.5 * (x[0][s] + x[1][s]), sd = sHp_.tick(0.5 * (x[0][s] - x[1][s])); x[0][s] = (float)(m + sd); x[1][s] = (float)(m - sd); }
    }
    if (p_.limiter && lim_) lim_->process(x, n);
  }
 private:
  int sr_, C_; MasterParams p_; std::vector<Biquad> hp_, mud_, air_, low_, pres_; Biquad sHp_; std::unique_ptr<TruePeakLimiter> lim_;
};
}  // namespace dsp
