#include "common.h"
#include <sys/resource.h>
#include <chrono>
// Streams synthetic stereo audio through the full chain without ever holding more than one block. Spool goes to /dev/null.
int main(int argc, char** argv) {
  double hours = atof(argv[1]); bool tape = atoi(argv[2]);
  RenderConfig c; c.speed = 0.85; c.pitch = tape ? 0.85 : 1.0; c.reverb = 0.45; c.master.enabled = true; c.master.speed = 0.85; c.master.msOn = true; c.quality = kHigh;
  FILE* sp = fopen("/dev/null", "wb"); Render r(c, sp); std::vector<float> block(65536 * 2); uint64_t total = (uint64_t)(hours * 3600 * 44100), done = 0; long early = 0;
  auto t0 = std::chrono::steady_clock::now();
  while (done < total) { size_t n = (size_t)std::min<uint64_t>(65536, total - done); for (size_t i = 0; i < n; i++) { float v = 0.3f * (float)std::sin((done + i) * 0.03); block[2 * i] = v; block[2 * i + 1] = -v * 0.7f; } r.push(block.data(), n); done += n;
    if (!early && done > 44100 * 60) { rusage u; getrusage(RUSAGE_SELF, &u); early = u.ru_maxrss; } }
  r.finish(); rusage u; getrusage(RUSAGE_SELF, &u);
  double s = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
  printf("%s %.2f h in -> %.2f h out | peak RSS after 1 min: %.1f MB, at end: %.1f MB (limit 32) | %.0f s, %.0fx realtime\n", tape ? "tape   " : "stretch", hours, r.written() / 44100.0 / 3600, early / 1024.0, u.ru_maxrss / 1024.0, s, hours * 3600 / s);
  return u.ru_maxrss > 32 * 1024;
}
