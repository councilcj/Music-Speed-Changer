#include "common.h"
static void analyse(const std::vector<float>& x, double sr, double& f0, double& lvl, double& spur) {
  int N = 65536; size_t off = x.size() / 2 > (size_t)N / 2 ? x.size() / 2 - N / 2 : 0; auto sp = spectrumBH(&x[off], N);
  int pk; double l, sd; tone(sp, pk, l, sd); f0 = pk * sr / N; lvl = l; spur = sd;
}
static void resamplerTests() {
  printf("== Resampler (tape mode, pitch = speed), 1 kHz tone, level -6 dBFS ==\n");
  struct Case { double speed; int src, dst; };
  Case cs[] = {{1.0, 44100, 48000}, {0.85, 44100, 44100}, {1.35, 44100, 44100}, {2.0, 44100, 44100}, {3.0, 44100, 44100}, {8.0, 44100, 44100}, {0.5, 44100, 44100}, {0.25, 44100, 44100}, {0.05, 44100, 44100}, {1.0, 96000, 44100}, {1.25, 44100, 96000}};
  const char* qn[] = {"Fast", "High", "Mastering"};
  for (int q = 0; q < 3; q++) for (auto& c : cs) {
    if (q != 1 && !(c.speed == 0.85 || c.speed == 8.0 || c.speed == 0.05 || c.speed == 1.35)) continue;
    RenderConfig rc; rc.channels = 1; rc.srcRate = c.src; rc.outRate = c.dst; rc.speed = rc.pitch = c.speed; rc.quality = q; rc.bits = 32;
    size_t n = (size_t)(c.src * (c.speed < 0.1 ? 3 : (c.speed > 4 ? 30 : 8)));
    auto out = runRender(rc, {sine(n, 1000, c.src, 0.5)}); double f0, lvl, spur; analyse(out[0], c.dst, f0, lvl, spur);
    double want = 1000 * c.speed; bool ok = std::fabs(f0 - want) < want * 0.002 + 1.0 && std::fabs(lvl - (-6.02)) < 0.05 && spur - lvl < (q == 0 ? -70 : (q == 1 ? -90 : -95));
    CHECK(ok, "%-9s speed %.2f %5d->%5d Hz: tone %.1f Hz (want %.1f) level %.2f dB spur %.1f dBc", qn[q], c.speed, c.src, c.dst, f0, want, lvl, spur - lvl);
  }
  printf("== Anti-alias rejection when speeding up ==\n");
  for (double sp : {2.0, 3.0, 8.0}) {
    RenderConfig rc; rc.channels = 1; rc.speed = rc.pitch = sp; rc.quality = kMastering; rc.bits = 32;
    double f = 20000; size_t n = 44100 * 20; auto out = runRender(rc, {sine(n, f, 44100, 0.5)});
    double rms = 0; size_t a = out[0].size() / 4, b = out[0].size() * 3 / 4; for (size_t i = a; i < b; i++) rms += out[0][i] * out[0][i]; rms = std::sqrt(rms / (b - a));
    double db = 20 * std::log10(std::max(1e-12, rms / 0.35355));
    CHECK(db < -90, "20 kHz tone at %.0fx: leaks %.1f dB (must stay below -90 dB, i.e. no foldback)", sp, db);
  }
  printf("== Time alignment: impulse stays put ==\n");
  for (double sp : {0.5, 2.0, 0.05, 8.0}) {
    RenderConfig rc; rc.channels = 1; rc.speed = rc.pitch = sp; rc.quality = kHigh; rc.bits = 32;
    std::vector<float> x(44100 * 4, 0.f); size_t at = 44100 * 2; x[at] = 1.f; auto out = runRender(rc, {x});
    size_t pk = 0; for (size_t i = 0; i < out[0].size(); i++) if (std::fabs(out[0][i]) > std::fabs(out[0][pk])) pk = i;
    double want = at / sp; CHECK(std::fabs((double)pk - want) <= 1.0, "speed %.2f: impulse at %zu (want %.1f)", sp, pk, want);
  }
}
static void stretchTests() {
  printf("== Phase vocoder (pitch kept, speed changed) ==\n");
  struct Case { double speed; int fft; };
  for (Case c : {Case{0.5, 4096}, Case{0.85, 4096}, Case{1.5, 2048}, Case{3.0, 4096}, Case{0.25, 8192}, Case{0.05, 16384}, Case{8.0, 2048}}) {
    RenderConfig rc; rc.channels = 2; rc.speed = c.speed; rc.pitch = 1.0; rc.fft = c.fft; rc.bits = 32; size_t n = 44100 * (c.speed < 0.1 ? 2 : (c.speed > 4 ? 40 : 10));
    uint64_t target; auto out = runRender(rc, {sine(n, 440, 44100, 0.5), sine(n, 440, 44100, 0.5, 1.0)}, &target);
    double f0, lvl, spur; analyse(out[0], 44100, f0, lvl, spur);
    double want = n / c.speed; bool ok = std::fabs(f0 - 440) < 1.0 && std::fabs(lvl + 6.02) < 0.6 && std::fabs((double)out[0].size() - want) <= 1.0;
    CHECK(ok, "speed %.2f FFT %5d: pitch %.1f Hz, level %.2f dB, length %zu (want %.0f), spur %.1f dBc", c.speed, c.fft, f0, lvl, out[0].size(), want, spur - lvl);
    // stereo phase relationship preserved between channels
    size_t mid = out[0].size() / 2; double dot = 0, a2 = 0, b2 = 0; for (size_t i = mid; i < mid + 20000 && i < out[0].size(); i++) { dot += out[0][i] * out[1][i]; a2 += out[0][i] * out[0][i]; b2 += out[1][i] * out[1][i]; }
    double corr = dot / std::sqrt(a2 * b2 + 1e-20); CHECK(std::fabs(corr - std::cos(1.0)) < 0.03, "   stereo phase offset kept: correlation %.3f (want %.3f)", corr, std::cos(1.0));
  }
  printf("== Transient handling: clicks on silence, energy kept within +-3 ms of each click (higher = tighter) ==\n");
  for (double sp : {0.5, 0.85}) for (int fft : {2048, 4096, 8192}) {
    double res[2];
    for (int on = 0; on < 2; on++) {
      std::vector<float> x(44100 * 8, 0.f); for (size_t i = 22050; i + 22050 < x.size(); i += 22050) x[i] = 0.9f;
      std::vector<float> y; Stretcher st(1, fft, 1.0 / sp); st.setTransientReset(on); std::vector<float> o[1]; const float* p[1] = {x.data()};
      st.process(p, x.size(), o); y = o[0]; double tot = 0, near = 0;
      for (size_t k = 22050; k + 22050 < x.size(); k += 22050) { size_t c = (size_t)(k / sp);
        for (long i = -8000; i <= 8000; i++) { if (c + i >= y.size()) continue; double e = y[c + i] * y[c + i]; tot += e; if (std::labs(i) <= 132) near += e; } }
      res[on] = 100 * near / std::max(tot, 1e-12);
    }
    printf("  speed %.2f FFT %5d: reset off %.1f%%, reset on %.1f%%\n", sp, fft, res[0], res[1]);
  }
}
static void stereoTests() {
  printf("== Stereo channels stay independent (different tone on each side) ==\n");
  for (double sp : {0.5, 0.85, 2.0, 8.0}) {
    RenderConfig rc; rc.channels = 2; rc.speed = rc.pitch = sp; rc.bits = 32; size_t n = 44100 * 4;
    auto l = sine(n, 440, 44100, 0.5), r = sine(n, 1770, 44100, 0.3); auto st = runRender(rc, {l, r});
    rc.channels = 1; auto ml = runRender(rc, {l}), mr = runRender(rc, {r});
    bool ok = st[0] == ml[0] && st[1] == mr[0];
    CHECK(ok, "speed %.2f: left and right are bit-identical to their mono renders", sp);
  }
}
int main() { stereoTests(); resamplerTests(); stretchTests(); printf("\n%s (%d failures)\n", g_fail ? "FAILED" : "ALL PASSED", g_fail); return g_fail != 0; }
