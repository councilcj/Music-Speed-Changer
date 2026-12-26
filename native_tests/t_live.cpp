// The live engine (random small buffers) must produce the same samples as the export path (64k blocks).
#include "common.h"
#include "../app/src/main/cpp/livegraph.h"
#include <chrono>
int main() {
  struct Case { double speed, pitch, reverb; bool master; int quality; const char* name; };
  Case cs[] = {{1, 1, 0, false, kHigh, "untouched"}, {0.85, 0.85, 0.45, false, kHigh, "slowed + reverb"}, {1.25, 1.0, 0, false, kHigh, "pitch kept 1.25x"},
    {0.5, 1.122, 0.2, true, kHigh, "slow, +2 st, master"}, {2.0, 2.0, 0, true, kMastering, "tape 2x mastering"}, {0.05, 1.0, 0, false, kHigh, "0.05x"}, {8.0, 8.0, 0, false, kFast, "8x tape"}};
  std::mt19937 g(7); size_t n = 44100 * 6; std::vector<int16_t> in(n * 2);
  for (size_t i = 0; i < n; i++) { in[2 * i] = (int16_t)(9000 * std::sin(i * 0.031) + (int)(g() % 2000) - 1000); in[2 * i + 1] = (int16_t)(7000 * std::sin(i * 0.11)); }
  for (auto& k : cs) {
    RenderConfig c; c.speed = k.speed; c.pitch = k.pitch; c.reverb = k.reverb; c.reverbPre = true; c.quality = k.quality; c.tailSec = 0; c.master.enabled = k.master; c.master.speed = k.speed;
    size_t m = k.speed < 0.1 ? n / 6 : n;
    std::vector<float> a; { Render r(c, nullptr, &a); std::vector<float> f(m * 2); for (size_t i = 0; i < m * 2; i++) f[i] = in[i] / 32768.f;
      for (size_t o = 0; o < m; o += 65536) r.push(f.data() + o * 2, std::min<size_t>(65536, m - o)); r.finish(); a.resize(std::min<size_t>(a.size(), r.targetFrames() * 2)); }
    LiveGraph live(c); std::vector<float> b; std::vector<int16_t> pcm; size_t o = 0; auto t0 = std::chrono::steady_clock::now();
    while (o < m) { size_t step = std::min<size_t>(1 + g() % 4096, m - o); live.process(&in[o * 2], step, false); o += step; b.insert(b.end(), live.floats().begin(), live.floats().end()); pcm.insert(pcm.end(), live.pcm.begin(), live.pcm.end()); }
    live.process(in.data(), 0, true); b.insert(b.end(), live.floats().begin(), live.floats().end()); pcm.insert(pcm.end(), live.pcm.begin(), live.pcm.end());
    double sec = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count(), rt = (b.size() / 2 / 44100.0) / sec;
    bool same = a.size() == b.size() && !memcmp(a.data(), b.data(), a.size() * 4);
    size_t want = (size_t)std::floor(m / k.speed); if (!same) { size_t fi = 0, cnt = 0; double mx = 0; for (size_t i = 0; i < std::min(a.size(), b.size()); i++) if (a[i] != b[i]) { if (!cnt) fi = i; cnt++; mx = std::max(mx, (double)std::fabs(a[i] - b[i])); } printf("    first diff at frame %zu, %zu samples, max %g\n", fi / 2, cnt, mx); }
    CHECK(same && b.size() / 2 == want, "%-20s live == export bit for bit: %s, %zu frames (want %zu), %.0fx realtime", k.name, same ? "yes" : "NO", b.size() / 2, want, rt);
    if (!k.master && k.speed == 1 && k.reverb == 0) CHECK(pcm.size() == m * 2 && !memcmp(pcm.data(), in.data(), pcm.size() * 2), "   untouched audio comes out identical to the input");
  }
  printf("\n%s (%d failures)\n", g_fail ? "FAILED" : "ALL PASSED", g_fail); return g_fail != 0;
}
