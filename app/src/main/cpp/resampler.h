// Cascaded, streaming, bandlimited resampler: 2x half-band stages + one fractional Kaiser-windowed-sinc polyphase stage.
// Every stage is time-aligned (zero group delay in the output timeline), so output sample j corresponds to input time j*r.
#pragma once
#include "dsp_common.h"
namespace dsp {
enum Quality { kFast = 0, kHigh = 1, kMastering = 2 };
struct QCfg { double fp, atten; int sincT, phases; double beta; };
inline QCfg qcfg(int q) {
  switch (q) {
    case kFast: return {0.2, 70, 12, 256, 7.5};
    case kMastering: return {0.2375, 120, 48, 1024, 13.0};  // 95% passband, ~120 dB stopband, linear phase
    default: return {0.225, 96, 24, 512, 10.0};
  }
}

inline std::vector<double> designHalfband(double fp, double atten) {
  double delta = 0.5 - 2 * fp;
  int taps = (int)std::ceil((atten - 7.95) / (14.36 * delta)) + 1;
  while (taps % 4 != 3) taps++;
  double beta = atten > 50 ? 0.1102 * (atten - 8.7) : 0.5842 * std::pow(atten - 21, 0.4) + 0.07886 * (atten - 21);
  int M = (taps - 1) / 2;
  std::vector<double> h(taps); double sum = 0;
  for (int n = -M; n <= M; n++) {
    double v = n == 0 ? 0.5 : (n % 2 == 0 ? 0.0 : std::sin(kPi * n / 2) / (kPi * n));
    v *= kaiser(n / (M + 0.5), beta); h[n + M] = v; sum += v;
  }
  for (auto& v : h) v /= sum;
  return h;
}

struct Stage {
  virtual ~Stage() {}
  virtual void run(const float* in, size_t n, std::vector<float>& out) = 0;  // appends to out
  virtual size_t lookahead() const = 0;  // input samples needed beyond the last real one to flush
};

class HalfbandDecim : public Stage {
 public:
  HalfbandDecim(double fp, double atten) {
    auto h = designHalfband(fp, atten); M_ = ((int)h.size() - 1) / 2; c0_ = (float)h[M_];
    for (int k = 1; k <= M_; k += 2) hk_.push_back((float)h[M_ + k]);
    buf_.assign(M_, 0.f); n0_ = -M_;
  }
  void run(const float* in, size_t n, std::vector<float>& out) override {
    buf_.insert(buf_.end(), in, in + n);
    while (2 * next_ + M_ < n0_ + (int64_t)buf_.size()) {
      const float* c = &buf_[2 * next_ - n0_];
      float s = c0_ * c[0];
      for (size_t i = 0; i < hk_.size(); i++) { int k = 2 * (int)i + 1; s += hk_[i] * (c[-k] + c[k]); }
      out.push_back(s); next_++;
    }
    int64_t drop = (2 * next_ - M_) - n0_;
    if (drop > 8192) { buf_.erase(buf_.begin(), buf_.begin() + drop); n0_ += drop; }
  }
  size_t lookahead() const override { return M_ + 2; }
 private:
  int M_; float c0_; std::vector<float> hk_, buf_; int64_t n0_ = 0, next_ = 0;
};

class HalfbandInterp : public Stage {
 public:
  HalfbandInterp(double fp, double atten) {
    auto h = designHalfband(fp, atten); int M = ((int)h.size() - 1) / 2;
    dmin_ = -(M - 1) / 2; dmax_ = (M + 1) / 2;
    for (int d = dmin_; d <= dmax_; d++) c_.push_back((float)(2 * h[M + 1 - 2 * d]));
    pre_ = -dmin_; buf_.assign(pre_, 0.f); n0_ = -pre_;
  }
  void run(const float* in, size_t n, std::vector<float>& out) override {
    buf_.insert(buf_.end(), in, in + n);
    while (next_ + dmax_ < n0_ + (int64_t)buf_.size()) {
      const float* x = &buf_[next_ + dmin_ - n0_];
      out.push_back(buf_[next_ - n0_]);
      out.push_back(dot(c_.data(), x, (int)c_.size())); next_++;
    }
    int64_t drop = (next_ + dmin_) - n0_;
    if (drop > 8192) { buf_.erase(buf_.begin(), buf_.begin() + drop); n0_ += drop; }
  }
  size_t lookahead() const override { return dmax_ + 2; }
 private:
  int dmin_, dmax_, pre_; std::vector<float> c_, buf_; int64_t n0_ = 0, next_ = 0;
};

class Fractional : public Stage {
 public:
  Fractional(double step, double cutoff, const QCfg& q) : step_(step), T_(q.sincT), P_(q.phases), W_(2 * q.sincT) {
    tab_.assign((size_t)(P_ + 1) * W_, 0.f);
    for (int p = 0; p <= P_; p++) {
      double f = (double)p / P_, sum = 0; std::vector<double> row(W_);
      for (int t = 0; t < W_; t++) {
        double d = (t - (T_ - 1)) - f;
        double v = 2 * cutoff * sincPi(2 * cutoff * d) * kaiser(d / T_, q.beta);
        row[t] = v; sum += v;
      }
      for (int t = 0; t < W_; t++) tab_[(size_t)p * W_ + t] = (float)(row[t] / sum);
    }
    buf_.assign(T_ - 1, 0.f); n0_ = -(T_ - 1);
  }
  void run(const float* in, size_t n, std::vector<float>& out) override {
    buf_.insert(buf_.end(), in, in + n);
    for (;;) {
      double p = (double)j_ * step_; int64_t ip = (int64_t)std::floor(p);
      if (ip + T_ >= n0_ + (int64_t)buf_.size()) break;
      double q = (p - ip) * P_; int qi = (int)q; float a = (float)(q - qi);
      const float* x = &buf_[ip - (T_ - 1) - n0_];
      float y0 = dot(&tab_[(size_t)qi * W_], x, W_), y1 = dot(&tab_[(size_t)(qi + 1) * W_], x, W_);
      out.push_back(y0 + a * (y1 - y0)); j_++;
    }
    int64_t keep = (int64_t)std::floor((double)j_ * step_) - (T_ - 1);
    int64_t drop = keep - n0_;
    if (drop > 8192) { buf_.erase(buf_.begin(), buf_.begin() + drop); n0_ += drop; }
  }
  size_t lookahead() const override { return T_ + 2; }
 private:
  double step_; int T_, P_, W_; std::vector<float> tab_, buf_; int64_t n0_ = 0, j_ = 0;
};

// r = input samples consumed per output sample. speed is only used for the anti-alias cutoff rule.
class Resampler {
 public:
  Resampler(double r, double speed, double srcRate, double dstRate, int quality) {
    if (std::fabs(r - 1.0) < 1e-9) { pass_ = true; return; }
    QCfg q = qcfg(quality); int nd = 0, ni = 0;
    if (r >= 2) nd = (int)std::floor(std::log2(r) + 1e-12); else if (r <= 0.5) ni = (int)std::floor(std::log2(1.0 / r) + 1e-12);
    double rf = r / std::pow(2.0, nd) * std::pow(2.0, ni);
    double limit = 0.475 * std::min(srcRate, dstRate) / (srcRate * std::max(speed, 1.0));
    double cut = std::min({0.475 * std::min(1.0, 1.0 / rf), limit * std::pow(2.0, nd - ni), 0.4975});
    size_t look = 0;
    for (int i = 0; i < nd; i++) { stages_.emplace_back(new HalfbandDecim(q.fp, q.atten)); look += stages_.back()->lookahead() << i; }
    for (int i = 0; i < ni; i++) stages_.emplace_back(new HalfbandInterp(q.fp, q.atten));
    stages_.emplace_back(new Fractional(rf, cut, q));
    look += stages_.back()->lookahead() << nd; flush_ = look + 64;
  }
  bool passthrough() const { return pass_; }
  size_t flushFrames() const { return flush_; }
  void process(const float* in, size_t n, std::vector<float>& out) {
    out.clear();
    if (pass_) { out.assign(in, in + n); return; }
    const float* cur = in; size_t cn = n; int which = 0;
    for (size_t s = 0; s < stages_.size(); s++) {
      std::vector<float>& dst = (s + 1 == stages_.size()) ? out : tmp_[which];
      dst.clear(); stages_[s]->run(cur, cn, dst);
      cur = dst.data(); cn = dst.size(); which ^= 1;
    }
  }
 private:
  bool pass_ = false; size_t flush_ = 0; std::vector<std::unique_ptr<Stage>> stages_; std::vector<float> tmp_[2];
};
}  // namespace dsp
