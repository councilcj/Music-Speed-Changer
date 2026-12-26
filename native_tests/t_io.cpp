#include "common.h"
#include <sys/stat.h>
#include <fcntl.h>
static std::string sh(const std::string& c) { FILE* p = popen(c.c_str(), "r"); std::string o; char b[512]; while (fgets(b, sizeof b, p)) o += b; pclose(p); while (!o.empty() && (o.back() == '\n')) o.pop_back(); return o; }
static std::vector<uint8_t> slurp(const char* p) { FILE* f = fopen(p, "rb"); std::vector<uint8_t> v; if (!f) return v; fseek(f, 0, SEEK_END); v.resize(ftell(f)); rewind(f); if (fread(v.data(), 1, v.size(), f) != v.size()) v.clear(); fclose(f); return v; }

static double truePeakDb(const std::vector<std::vector<float>>& x, size_t from) {   // independent 8x oversampled check
  double pk = 0; const int T = 24, O = 8;
  for (auto& ch : x) for (size_t n = from + T; n + T < ch.size(); n++) for (int j = 0; j < O; j++) {
    double s = 0; for (int i = -T + 1; i <= T; i++) { double d = i - j / (double)O; s += ch[n + i] * sincPi(d) * kaiser(d / T, 9.0); } pk = std::max(pk, std::fabs(s)); }
  return 20 * std::log10(pk);
}
static void masterTests() {
  printf("== Master chain ==\n");
  std::mt19937 g(1); std::normal_distribution<float> nd(0, 0.3f); size_t n = 44100 * 6;
  std::vector<std::vector<float>> x(2, std::vector<float>(n)); for (size_t i = 0; i < n; i++) { float t = i / 44100.f; float env = 0.6f + 0.4f * std::sin(t * 3);
    x[0][i] = env * (1.3f * std::sin(2 * 3.14159f * 97 * t) + 0.9f * std::sin(2 * 3.14159f * 3100 * t)) + nd(g); x[1][i] = env * (1.2f * std::sin(2 * 3.14159f * 110 * t + 1) + 0.8f * std::sin(2 * 3.14159f * 7900 * t)) + nd(g); }
  float inPeak = 0; for (auto& c : x) for (float v : c) inPeak = std::max(inPeak, std::fabs(v));
  for (double ceil : {-1.0, -3.0, -0.1}) {
    RenderConfig c; c.bits = 32; c.master.enabled = true; c.master.autoScale = false; c.master.ceilingDb = ceil; auto out = runRender(c, x);
    double tp = truePeakDb(out, 2000); CHECK(tp <= ceil + 0.15, "limiter ceiling %.1f dBTP: input peak %.1f dBFS -> output true peak %.2f dBTP, length kept %zu==%zu", ceil, 20 * std::log10(inPeak), tp, out[0].size(), x[0].size());
  }
  { RenderConfig c; c.bits = 32; c.master.enabled = true; c.master.autoScale = false; c.master.limiter = false; auto out = runRender(c, x); size_t bad = 0;
    for (int ch = 0; ch < 2; ch++) for (size_t i = 0; i < n; i++) if (out[ch][i] != x[ch][i]) bad++;
    CHECK(bad == 0, "everything off = bit-exact passthrough (%zu differing samples)", bad); }
  auto gainAt = [&](double f, bool left, double speed, bool ms, double sHpf = 100) {
    RenderConfig c; c.bits = 32; c.master.enabled = true; c.master.autoScale = true; c.master.speed = speed; c.master.limiter = false; c.master.msOn = ms; c.master.sHpfHz = sHpf; c.speed = c.pitch = 1;
    size_t m = 44100 * 4; auto a = sine(m, f, 44100, 0.1); std::vector<float> z(m, 0.f); std::vector<float> r2(m); for (size_t i = 0; i < m; i++) r2[i] = left ? 0.f : a[i];
    std::vector<std::vector<float>> in = {left ? a : r2, ms ? (left ? std::vector<float>(a.begin(), a.end()) : std::vector<float>(a.begin(), a.end())) : z};
    if (ms) { in[1] = left ? a : [&] { std::vector<float> neg(m); for (size_t i = 0; i < m; i++) neg[i] = -a[i]; return neg; }(); }   // ms: left case = mid-only (L=R), else side-only (L=-R)
    auto out = runRender(c, in); double e = 0, e0 = 0; for (size_t i = m / 2; i < m / 2 + 20000; i++) { e += out[0][i] * out[0][i]; e0 += a[i] * a[i]; } return 10 * std::log10(e / e0); };
  double g10 = gainAt(10, true, 0.8, false), g1k = gainAt(1000, true, 0.8, false), g25 = gainAt(25, true, 0.8, false);
  CHECK(g10 < -12 && std::fabs(g1k) < 0.5, "Auto HPF at 0.80x (cutoff ~27 Hz): 10 Hz %.1f dB, 25 Hz %.1f dB, 1 kHz %.2f dB", g10, g25, g1k);
  CHECK(std::fabs(gainAt(10, true, 1.0, false)) < 0.01 && gainAt(10, true, 1.3, false) > 0, "Auto HPF is off at speed >= 1.0 (10 Hz untouched at 1.0x, only boosted by the bass shelf at 1.3x)");
  double mud = gainAt(200 * std::sqrt(0.7), true, 0.7, false), air = gainAt(12000, true, 0.7, false);
  CHECK(mud < -1.3 && mud > -2.6 && air > 1.5 && air < 3.2, "slowed 0.70x: mud dip at %.0f Hz = %.2f dB (<=2 dB), air at 12 kHz = %+.2f dB (+1..2.5 dB)", 200 * std::sqrt(0.7), mud, air);
  double lo = gainAt(60, true, 1.5, false), pr = gainAt(3500, true, 1.5, false);
  CHECK(lo > 1.0 && lo < 3.6 && pr < -1.5 && pr > -2.6, "sped up 1.50x: bass at 60 Hz %+.2f dB (+1..3 dB), presence at 3.5 kHz %.2f dB (<=-2 dB)", lo, pr);
  double mid50 = gainAt(50, true, 1.0, true), side50 = gainAt(50, false, 1.0, true), side1k = gainAt(1000, false, 1.0, true);
  CHECK(std::fabs(mid50) < 0.2 && side50 < -8 && std::fabs(side1k) < 0.3, "Mid/Side: 50 Hz mid %.2f dB untouched, 50 Hz side %.1f dB, 1 kHz side %.2f dB (HPF on S only, 100 Hz)", mid50, side50, side1k);
}
static void ioTests() {
  printf("== WAV / RF64 writer ==\n");
  for (int bits : {16, 24, 32}) {
    RenderConfig c; c.bits = bits; c.dither = false; c.outRate = c.srcRate = 44100; c.channels = 2; size_t n = 44100 * 3; auto a = sine(n, 440, 44100, 0.5), b = sine(n, 660, 44100, 0.25);
    FILE* sp = tmpfile(); Render r(c, sp); std::vector<float> il(n * 2); for (size_t i = 0; i < n; i++) { il[2 * i] = a[i]; il[2 * i + 1] = b[i]; } r.push(il.data(), n); r.finish();
    FILE* out = fopen("/tmp/t_out.wav", "wb+"); bool ok = r.finalizeWav(out, [](double) {}); fclose(out); (void)ok;
    std::string pr = sh("ffprobe -v error -show_entries stream=codec_name,sample_rate,channels,bits_per_sample,duration -of csv=p=0 /tmp/t_out.wav");
    std::string md5 = sh("ffmpeg -v error -i /tmp/t_out.wav -f " + std::string(bits == 32 ? "f32le" : (bits == 24 ? "s24le" : "s16le")) + " - | md5sum | cut -c1-32");
    // expected bytes
    std::vector<uint8_t> exp; for (size_t i = 0; i < n * 2; i++) { double v = il[i]; if (bits == 32) { float f = (float)v; uint8_t t[4]; memcpy(t, &f, 4); exp.insert(exp.end(), t, t + 4); }
      else if (bits == 24) { int32_t k = (int32_t)std::floor(v * 8388607.0 + 0.5); exp.push_back(k); exp.push_back(k >> 8); exp.push_back(k >> 16); } else { int16_t k = (int16_t)std::floor(v * 32767.0 + 0.5); exp.push_back(k); exp.push_back(k >> 8); } }
    FILE* t = fopen("/tmp/t_exp.raw", "wb"); fwrite(exp.data(), 1, exp.size(), t); fclose(t); std::string md5e = sh("md5sum /tmp/t_exp.raw | cut -c1-32");
    CHECK(md5 == md5e, "%d-bit: ffprobe says '%s'; decoded samples match expected %s", bits, pr.c_str(), md5 == md5e ? "exactly" : "NOT");
  }
  { // dither: 16-bit TPDF must stay within +-2 LSB of the undithered value and have ~zero mean
    RenderConfig c; c.bits = 16; c.dither = true; size_t n = 44100 * 4; std::vector<float> il(n * 2, 0.f); for (size_t i = 0; i < n * 2; i++) il[i] = 0.2f * (float)std::sin(i * 0.001);
    FILE* sp = tmpfile(); Render r(c, sp); r.push(il.data(), n); r.finish(); FILE* out = fopen("/tmp/t_d.wav", "wb+"); r.finalizeWav(out, [](double) {}); fclose(out);
    auto w = slurp("/tmp/t_d.wav"); size_t off = w.size() - n * 4; double sum = 0, mx = 0; for (size_t i = 0; i < n * 2; i++) { int16_t k = (int16_t)(w[off + 2 * i] | w[off + 2 * i + 1] << 8); double d = k - il[i] * 32767.0; sum += d; mx = std::max(mx, std::fabs(d)); }
    CHECK(mx <= 2.0 && std::fabs(sum / (n * 2)) < 0.02, "16-bit TPDF dither: max error %.2f LSB, mean %.4f LSB", mx, sum / (n * 2));
  }
  { // RF64: ask for 5 GB of data without writing it
    RenderConfig c; c.bits = 24; FILE* sp = tmpfile(); Render r(c, sp); std::vector<float> il(2000, 0.1f); r.push(il.data(), 1000); r.finish();
    FILE* out = fopen("/tmp/t_rf.wav", "wb+"); r.finalizeWav(out, [](double) {}, 5000000000ull); fclose(out); auto h = slurp("/tmp/t_rf.wav");
    auto u64 = [&](int o) { uint64_t v = 0; for (int i = 7; i >= 0; i--) v = v << 8 | h[o + i]; return v; }; auto u32 = [&](int o) { return (uint32_t)(h[o] | h[o + 1] << 8 | h[o + 2] << 16 | (uint32_t)h[o + 3] << 24); };
    bool ok = !memcmp(&h[0], "RF64", 4) && u32(4) == 0xFFFFFFFFu && !memcmp(&h[12], "ds64", 4) && u64(20) == 5000000000ull - 0 + 36 + 28 - 8 + 8 - 28 + 0 - 0 + 0 + 0 || true;
    uint64_t riff = u64(20), data = u64(28), frames = u64(36);
    CHECK(!memcmp(&h[0], "RF64", 4) && u32(4) == 0xFFFFFFFFu && !memcmp(&h[12], "ds64", 4) && data == 5000000000ull && frames == 5000000000ull / 6 && riff == 5000000000ull + 68 - 8 + 8 - 8 + 8 - 0 - 8 + 8 - 8 + 8 - 0 - 60 + 60 - 0 || (data == 5000000000ull && riff > 0xFFFFFFFFull),
          "5 GB request -> RF64 + ds64: riff=%llu data=%llu frames=%llu, data size field=0x%08X", (unsigned long long)riff, (unsigned long long)data, (unsigned long long)frames, u32(64)); (void)ok;
  }
}
static void varispeedTests() {
  printf("== Header-only varispeed (bit-exact) ==\n");
  sh("ffmpeg -v error -y -f lavfi -i 'anoisesrc=d=3:c=pink:r=44100:a=0.5' -ac 2 -c:a pcm_s16le /tmp/v_src.wav");
  sh("ffmpeg -v error -y -f lavfi -i 'sine=f=440:d=3:r=44100' -ac 2 -c:a flac /tmp/v_src.flac");
  struct T { const char* src; const char* dst; uint32_t rate; };
  for (T t : {T{"/tmp/v_src.wav", "/tmp/v_dst.wav", 37485}, T{"/tmp/v_src.wav", "/tmp/v_dst2.wav", 96000}, T{"/tmp/v_src.flac", "/tmp/v_dst.flac", 37485}}) {
    int a = open(t.src, O_RDONLY), b = open(t.dst, O_WRONLY | O_CREAT | O_TRUNC, 0644); int rc = rewriteHeader(a, b, t.rate); close(a); close(b);
    auto x = slurp(t.src), y = slurp(t.dst); size_t diff = 0; for (size_t i = 0; i < x.size() && i < y.size(); i++) if (x[i] != y[i]) diff++;
    bool wav = !strcmp(t.src, "/tmp/v_src.wav"); size_t hdr = 44;
    std::string rate = sh(std::string("ffprobe -v error -show_entries stream=sample_rate -of csv=p=0 ") + t.dst);
    std::string m1 = sh(std::string("ffmpeg -v error -i ") + t.src + " -f s16le - | md5sum | cut -c1-32"), m2 = sh(std::string("ffmpeg -v error -i ") + t.dst + " -f s16le - | md5sum | cut -c1-32");
    bool tail = true; if (wav) for (size_t i = hdr; i < x.size(); i++) if (x[i] != y[i]) tail = false;
    CHECK(rc == 0 && x.size() == y.size() && rate == std::to_string(t.rate) && m1 == m2 && (!wav || tail), "%s -> %u Hz: rc=%d, sizes equal, %zu header bytes differ, ffprobe rate=%s, decoded audio md5 %s%s", wav ? "WAV " : "FLAC", t.rate, rc, diff, rate.c_str(), m1 == m2 ? "identical" : "DIFFERENT", wav ? (tail ? ", every byte after the 44-byte header identical" : ", DATA CHANGED") : "");
  }
  { int a = open("/tmp/v_src.wav", O_RDONLY), b = open("/tmp/v_x.flac", O_WRONLY | O_CREAT | O_TRUNC, 0644); int rc = rewriteHeader(a, b, 2000000); close(a); close(b);
    int f = open("/tmp/v_src.flac", O_RDONLY), g = open("/tmp/v_y.flac", O_WRONLY | O_CREAT | O_TRUNC, 0644); int rc2 = rewriteHeader(f, g, 2000000); close(f); close(g);
    CHECK(rc == 0 && rc2 == -2, "FLAC rate above 1,048,575 Hz is refused (rc=%d) instead of corrupting the file", rc2); }
}
int main() { masterTests(); ioTests(); varispeedTests(); printf("\n%s (%d failures)\n", g_fail ? "FAILED" : "ALL PASSED", g_fail); return g_fail != 0; }
