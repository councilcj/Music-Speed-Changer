// Shared 32-bit float DSP core. Header-only so the exact same code runs in the app (via JNI) and in host unit tests.
#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <memory>
#include <vector>
#if defined(__ARM_NEON)
#include <arm_neon.h>
#elif defined(__SSE2__)
#include <xmmintrin.h>
#endif

namespace dsp {
constexpr double kPi = 3.14159265358979323846;

// Flush-to-zero / denormals-are-zero for the lifetime of the object (x86 SSE and AArch64 FPCR.FZ).
struct DenormalGuard {
#if defined(__aarch64__)
  uint64_t saved = 0;
  DenormalGuard() { uint64_t v; __asm__ volatile("mrs %0, fpcr" : "=r"(v)); saved = v; v |= (1ull << 24);
    __asm__ volatile("msr fpcr, %0" ::"r"(v)); }
  ~DenormalGuard() { __asm__ volatile("msr fpcr, %0" ::"r"(saved)); }
#elif defined(__SSE2__)
  unsigned saved;
  DenormalGuard() { saved = _mm_getcsr(); _mm_setcsr(saved | 0x8040u); }
  ~DenormalGuard() { _mm_setcsr(saved); }
#else
  DenormalGuard() {}
#endif
};

inline float dot(const float* a, const float* b, int n) {
#if defined(__ARM_NEON)
  float32x4_t s0 = vdupq_n_f32(0), s1 = vdupq_n_f32(0);
  int i = 0;
  for (; i + 8 <= n; i += 8) {
    s0 = vfmaq_f32(s0, vld1q_f32(a + i), vld1q_f32(b + i));
    s1 = vfmaq_f32(s1, vld1q_f32(a + i + 4), vld1q_f32(b + i + 4));
  }
  float r = vaddvq_f32(vaddq_f32(s0, s1));
  for (; i < n; i++) r += a[i] * b[i];
  return r;
#else
  float s0 = 0, s1 = 0, s2 = 0, s3 = 0; int i = 0;
  for (; i + 4 <= n; i += 4) { s0 += a[i] * b[i]; s1 += a[i + 1] * b[i + 1]; s2 += a[i + 2] * b[i + 2]; s3 += a[i + 3] * b[i + 3]; }
  float r = (s0 + s1) + (s2 + s3);
  for (; i < n; i++) r += a[i] * b[i];
  return r;
#endif
}

inline double besselI0(double x) {
  double s = 1, t = 1; x = x * x / 4;
  for (int k = 1; k < 60; k++) { t *= x / ((double)k * k); s += t; if (t < 1e-18 * s) break; }
  return s;
}
inline double kaiser(double x, double beta) {  // x in [-1, 1]
  if (x <= -1 || x >= 1) return 0;
  return besselI0(beta * std::sqrt(1 - x * x)) / besselI0(beta);
}
inline double sincPi(double x) { return std::fabs(x) < 1e-12 ? 1.0 : std::sin(kPi * x) / (kPi * x); }
}  // namespace dsp
