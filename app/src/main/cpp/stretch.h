// Streaming phase vocoder with identity phase locking (peak-region rotation, shared across channels from the mid signal)
// and spectral-flux transient reset. Hann window, 75% overlap, selectable FFT size.
#pragma once
#include "fft.h"
namespace dsp {
class Stretcher {
 public:
  Stretcher(int channels, int fftSize, double factor)
      : C_(channels), N_(fftSize), half_(fftSize / 2), Hs_(hopFor(fftSize, factor)), Ha_(hopFor(fftSize, factor) / factor), fft_(fftSize),
        win_(fftSize), in_(channels), acc_(channels, std::vector<double>(fftSize, 0.0)), norm_(fftSize, 0.0),
        re_(channels, std::vector<double>(fftSize)), im_(channels, std::vector<double>(fftSize)),
        mag_(half_ + 1), prevMag_(half_ + 1, 0.0), ph_(half_ + 1), last_(half_ + 1, 0.0), syn_(half_ + 1, 0.0), rot_(half_ + 1, 0.0),
        peaks_(half_ + 1) {
    for (int i = 0; i < N_; i++) win_[i] = 0.5 - 0.5 * std::cos(2 * kPi * i / N_);
    for (auto& b : in_) b.assign(N_ / 2, 0.f);   // virtual silence before time 0
    inStart_ = -(int64_t)N_ / 2; anaPos_ = (double)inStart_; synStart_ = inStart_;
  }
  // 75% overlap (hop N/4). Above 2x speed the analysis hop would outgrow the window, so the overlap is raised to keep frames contiguous.
  static int hopFor(int n, double factor) { double speed = 1.0 / factor; return speed > 2.0 ? std::max(16, (int)(n / (2.0 * speed))) : n / 4; }
  void setTransientReset(bool on) { transientOn_ = on; }
  size_t flushFrames() const { return (size_t)N_ * 2; }
  // in: planar input, n frames. Appends finished output to out[c].
  void process(const float* const* in, size_t n, std::vector<float>* out) {
    for (int c = 0; c < C_; c++) in_[c].insert(in_[c].end(), in[c], in[c] + n);
    for (;;) {
      int64_t pos = (int64_t)std::llround(anaPos_);
      if (pos + N_ > inStart_ + (int64_t)in_[0].size()) break;
      frame(pos, out); prevPos_ = pos; anaPos_ += Ha_; frameNo_++;
      int64_t keep = (int64_t)std::llround(anaPos_) - inStart_;
      if (keep > 16384) { for (auto& b : in_) b.erase(b.begin(), b.begin() + keep); inStart_ += keep; }
    }
  }
 private:
  void frame(int64_t pos, std::vector<float>* out) {
    const int64_t off = pos - inStart_;
    for (int c = 0; c < C_; c++) {
      for (int i = 0; i < N_; i++) { re_[c][i] = (double)in_[c][off + i] * win_[i]; im_[c][i] = 0; }
      fft_.run(re_[c].data(), im_[c].data(), false);
    }
    double sumMag = 0, flux = 0;
    for (int k = 0; k <= half_; k++) {
      double r = 0, m = 0; for (int c = 0; c < C_; c++) { r += re_[c][k]; m += im_[c][k]; }
      mag_[k] = std::hypot(r, m); ph_[k] = std::atan2(m, r);
      double a = std::sqrt(mag_[k]), b = std::sqrt(prevMag_[k]); sumMag += a; if (a > b) flux += a - b;
    }
    flux /= (sumMag + 1e-12);
    double energy = 0; for (int k = 0; k <= half_; k++) energy += mag_[k] * mag_[k];
    bool onset = transientOn_ && frameNo_ > 0 && !inTrans_ && flux > 0.45 && flux > 2.0 * fluxAvg_;
    if (onset) inTrans_ = true;
    // keep resetting while the click is still moving toward the window centre (energy rising), then release
    bool transient = inTrans_;
    if (inTrans_ && !onset && energy < prevEnergy_) { inTrans_ = false; transient = false; }
    prevEnergy_ = energy;
    fluxAvg_ += 0.2 * (flux - fluxAvg_);
    int count = 0;
    for (int k = 2; k < half_ - 1; k++)
      if (mag_[k] > 1e-9 && mag_[k] > mag_[k - 1] && mag_[k] > mag_[k - 2] && mag_[k] >= mag_[k + 1] && mag_[k] >= mag_[k + 2]) peaks_[count++] = k;
    const int64_t hop = pos - prevPos_;
    if (frameNo_ == 0 || hop == 0 || transient || count == 0) {
      std::fill(rot_.begin(), rot_.end(), 0.0);   // phase reset: transients keep their original phase coherence
    } else {
      for (int p = 0; p < count; p++) {
        int k = peaks_[p]; double w = 2 * kPi * k / N_;
        double d = ph_[k] - last_[k] - w * (double)hop; d -= 2 * kPi * std::round(d / (2 * kPi));
        double target = syn_[k] + (w + d / (double)hop) * Hs_;          // horizontal propagation at the peak
        int from = p == 0 ? 0 : (peaks_[p - 1] + k) / 2 + 1, to = p == count - 1 ? half_ : (k + peaks_[p + 1]) / 2;
        for (int b = from; b <= to; b++) rot_[b] = target - ph_[k];     // vertical locking: whole region follows its peak
      }
    }
    for (int k = 0; k <= half_; k++) { syn_[k] = ph_[k] + rot_[k]; last_[k] = ph_[k]; prevMag_[k] = mag_[k]; }
    for (int c = 0; c < C_; c++) {
      double* re = re_[c].data(); double* im = im_[c].data();
      for (int k = 0; k <= half_; k++) {
        double cr = std::cos(rot_[k]), ci = std::sin(rot_[k]), r = re[k], m = im[k];
        re[k] = r * cr - m * ci; im[k] = r * ci + m * cr;
      }
      im[0] = 0; im[half_] = 0;
      for (int k = 1; k < half_; k++) { re[N_ - k] = re[k]; im[N_ - k] = -im[k]; }
      fft_.run(re, im, true);
      for (int i = 0; i < N_; i++) acc_[c][i] += re[i] / N_ * win_[i];
    }
    for (int i = 0; i < N_; i++) norm_[i] += win_[i] * win_[i];
    for (int i = 0; i < Hs_; i++) {                                     // the first Hs samples are now final
      int64_t g = synStart_ + i; if (g < 0) continue;
      for (int c = 0; c < C_; c++) out[c].push_back(norm_[i] > 1e-6 ? (float)(acc_[c][i] / norm_[i]) : 0.f);
    }
    for (int c = 0; c < C_; c++) { std::memmove(acc_[c].data(), acc_[c].data() + Hs_, (N_ - Hs_) * sizeof(double)); std::fill(acc_[c].end() - Hs_, acc_[c].end(), 0.0); }
    std::memmove(norm_.data(), norm_.data() + Hs_, (N_ - Hs_) * sizeof(double)); std::fill(norm_.end() - Hs_, norm_.end(), 0.0);
    synStart_ += Hs_;
  }
  int C_, N_, half_, Hs_; double Ha_; FFT fft_;
  std::vector<double> win_; std::vector<std::vector<float>> in_; std::vector<std::vector<double>> acc_; std::vector<double> norm_;
  std::vector<std::vector<double>> re_, im_; std::vector<double> mag_, prevMag_, ph_, last_, syn_, rot_; std::vector<int> peaks_;
  int64_t inStart_ = 0, synStart_ = 0, prevPos_ = 0, frameNo_ = 0; double anaPos_ = 0, fluxAvg_ = 0; bool inTrans_ = false; double prevEnergy_ = 0; bool transientOn_ = true;
};
}  // namespace dsp
