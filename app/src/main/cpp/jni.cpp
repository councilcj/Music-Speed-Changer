#include <jni.h>
#include <string>
#include "render.h"
using namespace dsp;
#define JF(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_councilcj_speedchanger_Native_##name

// layout: enabled, auto, hpf, mud, air, low, pres, ms, sHpf, limiter, ceiling, speed
static MasterParams parseMaster(const double* a) {
  MasterParams p; p.enabled = a[0] > 0.5; p.autoScale = a[1] > 0.5; p.hpfHz = a[2]; p.mudDb = a[3]; p.airDb = a[4]; p.lowDb = a[5]; p.presDb = a[6];
  p.msOn = a[7] > 0.5; p.sHpfHz = a[8]; p.limiter = a[9] > 0.5; p.ceilingDb = a[10]; p.speed = a[11]; return p;
}
struct Job { FILE* spool = nullptr; std::unique_ptr<Render> r; ~Job() { r.reset(); if (spool) fclose(spool); } };

static RenderConfig parseConfig(JNIEnv* e, jdoubleArray cfg) {
  double a[26]; e->GetDoubleArrayRegion(cfg, 0, 26, a);
  RenderConfig c; c.channels = (int)a[0]; c.srcRate = (int)a[1]; c.outRate = (int)a[2]; c.headerRate = (int)a[3]; c.speed = a[4]; c.pitch = a[5];
  c.quality = (int)a[6]; c.fft = (int)a[7]; c.reverb = a[8]; c.reverbPre = a[9] > 0.5; c.tailSec = a[10]; c.master = parseMaster(a + 11);
  c.bits = (int)a[23]; c.dither = a[24] > 0.5; c.normalize = a[25] > 0.5;
  return c;
}
JF(jlong, create)(JNIEnv* e, jobject, jdoubleArray cfg, jstring path) {
  RenderConfig c = parseConfig(e, cfg);
  const char* s = e->GetStringUTFChars(path, nullptr); auto* j = new Job(); j->spool = fopen(s, "wb+"); e->ReleaseStringUTFChars(path, s);
  if (!j->spool) { delete j; return 0; }
  j->r.reset(new Render(c, j->spool)); return (jlong)(intptr_t)j;
}
static Job* job(jlong h) { return (Job*)(intptr_t)h; }
JF(jboolean, push)(JNIEnv* e, jobject, jlong h, jfloatArray buf, jint frames) {
  jfloat* p = e->GetFloatArrayElements(buf, nullptr); bool ok = job(h)->r->push(p, (size_t)frames); e->ReleaseFloatArrayElements(buf, p, JNI_ABORT);
  return ok && !ferror(job(h)->spool);
}
JF(jboolean, finish)(JNIEnv*, jobject, jlong h) { return job(h)->r->finish() && !ferror(job(h)->spool); }
JF(jboolean, finalizeWav)(JNIEnv* e, jobject, jlong h, jstring path, jobject progress) {
  const char* s = e->GetStringUTFChars(path, nullptr); FILE* out = fopen(s, "wb+"); e->ReleaseStringUTFChars(path, s); if (!out) return false;
  jmethodID m = e->GetMethodID(e->GetObjectClass(progress), "onProgress", "(F)V"); int tick = 0;
  bool ok = job(h)->r->finalizeWav(out, [&](double p) { if ((tick++ % 16) == 0 || p >= 1.0) e->CallVoidMethod(progress, m, (jfloat)p); });
  ok = ok && !ferror(out); ok = fclose(out) == 0 && ok; return ok;
}
JF(void, cancel)(JNIEnv*, jobject, jlong h) { job(h)->r->cancel(); }
JF(void, destroy)(JNIEnv*, jobject, jlong h) { delete job(h); }
JF(jint, sniff)(JNIEnv*, jobject, jint fd) { return sniff(fd); }
JF(jint, rewriteHeader)(JNIEnv*, jobject, jint in, jint out, jint rate) { return rewriteHeader(in, out, (uint32_t)rate); }

struct Live { std::unique_ptr<MasterChain> m; int ch; std::vector<float> a, b; };
static Live* live(jlong h) { return (Live*)(intptr_t)h; }
JF(jlong, masterCreate)(JNIEnv*, jobject, jint sr, jint ch) { auto* l = new Live(); l->ch = ch; l->m.reset(new MasterChain(sr, ch)); return (jlong)(intptr_t)l; }
JF(void, masterSet)(JNIEnv* e, jobject, jlong h, jdoubleArray params) { double a[12]; e->GetDoubleArrayRegion(params, 0, 12, a); live(h)->m->setParams(parseMaster(a)); }
JF(void, masterProcess)(JNIEnv* e, jobject, jlong h, jshortArray data, jint frames) {
  DenormalGuard g; Live* l = live(h); l->a.resize(frames); l->b.resize(frames); jshort* p = e->GetShortArrayElements(data, nullptr);
  for (int i = 0; i < frames; i++) { l->a[i] = p[i * l->ch] / 32768.f; if (l->ch == 2) l->b[i] = p[i * 2 + 1] / 32768.f; }
  float* x[2] = {l->a.data(), l->b.data()}; l->m->process(x, frames);
  for (int i = 0; i < frames; i++) for (int c = 0; c < l->ch; c++) p[i * l->ch + c] = (jshort)std::min(32767.f, std::max(-32768.f, x[c][i] * 32768.f));
  e->ReleaseShortArrayElements(data, p, 0);
}
JF(void, masterDestroy)(JNIEnv*, jobject, jlong h) { delete live(h); }

// ---- Studio Engine: the export graph run in real time ----
#include "livegraph.h"
static dsp::LiveGraph* lg(jlong h) { return (LiveGraph*)(intptr_t)h; }
JF(jlong, liveCreate)(JNIEnv* e, jobject, jdoubleArray cfg) { return (jlong)(intptr_t) new LiveGraph(parseConfig(e, cfg)); }
JF(jshortArray, liveProcess)(JNIEnv* e, jobject, jlong h, jshortArray in, jint frames, jboolean end) {
  LiveGraph* g = lg(h); jshort* p = e->GetShortArrayElements(in, nullptr); g->process(p, (size_t)frames, end); e->ReleaseShortArrayElements(in, p, JNI_ABORT);
  jshortArray out = e->NewShortArray((jsize)g->pcm.size()); if (out && !g->pcm.empty()) e->SetShortArrayRegion(out, 0, (jsize)g->pcm.size(), g->pcm.data()); return out;
}
JF(void, liveSet)(JNIEnv* e, jobject, jlong h, jdouble reverb, jdoubleArray master) {
  double a[12]; e->GetDoubleArrayRegion(master, 0, 12, a); lg(h)->set(reverb, parseMaster(a));
}
JF(void, liveDestroy)(JNIEnv*, jobject, jlong h) { delete lg(h); }
