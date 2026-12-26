#pragma once
#include "../app/src/main/cpp/render.h"
#include <cstdio>
#include <cstdlib>
#include <random>
using namespace dsp;
static int g_fail = 0;
#define CHECK(cond, ...) do { bool ok_ = (cond); printf("  [%s] ", ok_ ? "PASS" : "FAIL"); printf(__VA_ARGS__); printf("\n"); if (!ok_) g_fail++; } while (0)

// Run a signal through a Render with a throwaway spool and return the output (channel-planar).
static std::vector<std::vector<float>> runRender(const RenderConfig& c, const std::vector<std::vector<float>>& in, uint64_t* target = nullptr) {
  FILE* sp = tmpfile(); Render r(c, sp); size_t n = in[0].size(); std::vector<float> il(4096 * c.channels);
  for (size_t o = 0; o < n; o += 4096) { size_t m = std::min<size_t>(4096, n - o);
    for (size_t i = 0; i < m; i++) for (int ch = 0; ch < c.channels; ch++) il[i * c.channels + ch] = in[ch][o + i];
    r.push(il.data(), m); }
  r.finish(); uint64_t frames = std::min(r.written(), r.targetFrames()); if (target) *target = r.targetFrames();
  rewind(sp); std::vector<float> raw(frames * c.channels); fread(raw.data(), 4, raw.size(), sp); fclose(sp);
  std::vector<std::vector<float>> out(c.channels, std::vector<float>(frames));
  for (uint64_t i = 0; i < frames; i++) for (int ch = 0; ch < c.channels; ch++) out[ch][i] = raw[i * c.channels + ch];
  return out;
}
static std::vector<float> sine(size_t n, double f, double sr, double amp = 0.5, double ph = 0) { std::vector<float> x(n); for (size_t i = 0; i < n; i++) x[i] = (float)(amp * std::sin(2 * kPi * f * i / sr + ph)); return x; }

// 4-term Blackman-Harris spectrum (-92 dB sidelobes). Returns power per bin plus the window energy so tone levels can be integrated.
struct Spec { std::vector<double> p; double wsum2; int N; };
static Spec spectrumBH(const float* x, int N) {
  FFT f(N); std::vector<double> re(N), im(N, 0.0); double w2 = 0;
  for (int i = 0; i < N; i++) { double t = 2 * kPi * i / N, w = 0.35875 - 0.48829 * std::cos(t) + 0.14128 * std::cos(2 * t) - 0.01168 * std::cos(3 * t); re[i] = x[i] * w; w2 += w * w; }
  f.run(re.data(), im.data(), false); Spec s{std::vector<double>(N / 2), w2, N};
  for (int k = 0; k < N / 2; k++) s.p[k] = re[k] * re[k] + im[k] * im[k];
  return s;
}
// Tone amplitude (dBFS) by integrating the main lobe, and the strongest component outside it, both in dBFS.
static void tone(const Spec& s, int& pk, double& lvl, double& spur) {
  pk = 1; for (int k = 1; k < s.N / 2; k++) if (s.p[k] > s.p[pk]) pk = k;
  double e = 0; for (int k = std::max(1, pk - 5); k <= pk + 5 && k < s.N / 2; k++) e += s.p[k];
  lvl = 20 * std::log10(std::max(1e-12, 2 * std::sqrt(e / (s.N * s.wsum2))));
  double m = 0; for (int k = 1; k < s.N / 2; k++) if (std::abs(k - pk) > 8) m = std::max(m, s.p[k]);
  spur = 20 * std::log10(std::max(1e-15, 2 * std::sqrt(m / (s.N * s.wsum2))));
}
