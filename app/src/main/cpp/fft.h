#pragma once
#include "dsp_common.h"
namespace dsp {
// In-place radix-2 complex FFT in double precision (frames are processed in double so 24-bit output stays clean).
class FFT {
 public:
  explicit FFT(int n) : n_(n), cs_(n / 2), sn_(n / 2), rev_(n) {
    for (int i = 0; i < n / 2; i++) { cs_[i] = std::cos(2 * kPi * i / n); sn_[i] = -std::sin(2 * kPi * i / n); }
    int bits = 0; while ((1 << bits) < n) bits++;
    for (int i = 0; i < n; i++) { int r = 0; for (int b = 0; b < bits; b++) if (i & (1 << b)) r |= 1 << (bits - 1 - b); rev_[i] = r; }
  }
  void run(double* re, double* im, bool inverse) const {
    for (int i = 0; i < n_; i++) { int j = rev_[i]; if (i < j) { std::swap(re[i], re[j]); std::swap(im[i], im[j]); } }
    for (int len = 2; len <= n_; len <<= 1) {
      int half = len / 2, step = n_ / len;
      for (int i = 0; i < n_; i += len)
        for (int k = 0; k < half; k++) {
          double wr = cs_[k * step], wi = inverse ? -sn_[k * step] : sn_[k * step];
          int u = i + k, v = u + half;
          double tr = re[v] * wr - im[v] * wi, ti = re[v] * wi + im[v] * wr;
          re[v] = re[u] - tr; im[v] = im[u] - ti; re[u] += tr; im[u] += ti;
        }
    }
  }
  int size() const { return n_; }
 private:
  int n_; std::vector<double> cs_, sn_; std::vector<int> rev_;
};
}  // namespace dsp
