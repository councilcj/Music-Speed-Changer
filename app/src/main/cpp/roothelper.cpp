// Optional root helper. Runs only while the app keeps its socket open. Changes nothing on disk or system-wide:
// every scheduler/affinity change is remembered and restored, and mlockall / ALSA state die with this process.
// usage: roothelper <appUid> <abstractSocketName>
#include <dirent.h>
#include <fcntl.h>
#include <linux/sched.h>
#include <sched.h>
#include <signal.h>
#include <sound/asound.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/un.h>
#include <unistd.h>
#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <string>
#include <vector>

struct SchedAttr { uint32_t size, policy; uint64_t flags; int32_t nice; uint32_t priority; uint64_t runtime, deadline, period; uint32_t utilMin, utilMax; };
static const uint64_t KEEP_ALL = 0x18, CLAMP_MIN = 0x20, CLAMP_MAX = 0x40;
static volatile sig_atomic_t quit = 0;
static void onSignal(int) { quit = 1; }

static bool bigCores(cpu_set_t* set) {   // CPUs with at least half the capacity of the fastest one
  std::vector<std::pair<int, long>> caps; long mx = 0;
  for (int i = 0; i < 64; i++) { char p[96]; snprintf(p, sizeof p, "/sys/devices/system/cpu/cpu%d/cpu_capacity", i); FILE* f = fopen(p, "r"); if (!f) continue; long v = 0; if (fscanf(f, "%ld", &v) == 1) { caps.push_back({i, v}); if (v > mx) mx = v; } fclose(f); }
  CPU_ZERO(set); int n = 0; for (auto& c : caps) if (c.second * 2 >= mx) { CPU_SET(c.first, set); n++; }
  return n > 0;
}
static bool ownedBy(const std::string& path, uid_t uid) { struct stat st; return stat(path.c_str(), &st) == 0 && st.st_uid == uid; }

struct Saved { cpu_set_t mask; SchedAttr attr; bool haveMask, haveAttr; };
static std::map<pid_t, Saved> saved;

static int boost(pid_t pid, uid_t uid) {
  std::string dir = "/proc/" + std::to_string(pid);
  if (!ownedBy(dir, uid)) return -1;                                   // only ever touch the app's own threads
  cpu_set_t big; bool haveBig = bigCores(&big); DIR* d = opendir((dir + "/task").c_str()); if (!d) return -1; int n = 0;
  while (dirent* e = readdir(d)) {
    pid_t tid = atoi(e->d_name); if (tid <= 0) continue;
    if (!saved.count(tid)) {
      Saved s{}; s.haveMask = sched_getaffinity(tid, sizeof s.mask, &s.mask) == 0;
      s.haveAttr = syscall(__NR_sched_getattr, tid, &s.attr, sizeof s.attr, 0) == 0; saved[tid] = s;
    }
    bool did = false;
    if (haveBig && sched_setaffinity(tid, sizeof big, &big) == 0) did = true;
    SchedAttr a{}; a.size = sizeof a; a.flags = KEEP_ALL | CLAMP_MIN; a.utilMin = 512;   // schedutil floor at half capacity
    if (syscall(__NR_sched_setattr, tid, &a, 0) == 0) did = true;
    if (did) n++;
  }
  closedir(d); return n;
}
static void unboost() {
  for (auto& kv : saved) {
    Saved& s = kv.second;
    if (s.haveAttr) { SchedAttr a{}; a.size = sizeof a; a.flags = KEEP_ALL | CLAMP_MIN | CLAMP_MAX; a.utilMin = s.attr.utilMin; a.utilMax = s.attr.utilMax ? s.attr.utilMax : 1024; syscall(__NR_sched_setattr, kv.first, &a, 0); }
    if (s.haveMask) sched_setaffinity(kv.first, sizeof s.mask, &s.mask);
  }
  saved.clear();
}

static bool sendAll(int fd, const std::string& s) { return send(fd, s.data(), s.size(), MSG_NOSIGNAL) == (ssize_t)s.size(); }
static bool readLine(int fd, std::string& out) { out.clear(); char c; while (true) { ssize_t k = read(fd, &c, 1); if (k <= 0) return false; if (c == '\n') return true; out += c; if (out.size() > 256) return false; } }

// ---- direct ALSA PCM output through the raw kernel ioctls ----
static void maskSet(snd_pcm_hw_params& p, int param, unsigned v) { snd_mask& m = p.masks[param - SNDRV_PCM_HW_PARAM_FIRST_MASK]; memset(&m, 0, sizeof m); m.bits[v >> 5] |= 1u << (v & 31); }
static void intervalSet(snd_pcm_hw_params& p, int param, unsigned v) { snd_interval& i = p.intervals[param - SNDRV_PCM_HW_PARAM_FIRST_INTERVAL]; i.min = i.max = v; i.integer = 1; }
static int openPcm(int card, int dev, unsigned rate, unsigned ch, int format, std::string& err) {
  char path[64]; snprintf(path, sizeof path, "/dev/snd/pcmC%dD%dp", card, dev);
  int fd = open(path, O_WRONLY | O_NONBLOCK); if (fd < 0) { err = std::string(path) + ": " + strerror(errno); return -1; }
  fcntl(fd, F_SETFL, O_WRONLY);
  for (unsigned period : {1024u, 960u, 480u, 2048u, 256u}) {
    snd_pcm_hw_params p; memset(&p, 0, sizeof p);
    for (auto& m : p.masks) memset(m.bits, 0xFF, sizeof m.bits);
    for (auto& i : p.intervals) { i.min = 0; i.max = ~0u; }
    p.rmask = ~0u; p.info = ~0u;
    maskSet(p, SNDRV_PCM_HW_PARAM_ACCESS, SNDRV_PCM_ACCESS_RW_INTERLEAVED); maskSet(p, SNDRV_PCM_HW_PARAM_FORMAT, format); maskSet(p, SNDRV_PCM_HW_PARAM_SUBFORMAT, SNDRV_PCM_SUBFORMAT_STD);
    intervalSet(p, SNDRV_PCM_HW_PARAM_CHANNELS, ch); intervalSet(p, SNDRV_PCM_HW_PARAM_RATE, rate);
    intervalSet(p, SNDRV_PCM_HW_PARAM_PERIOD_SIZE, period); intervalSet(p, SNDRV_PCM_HW_PARAM_PERIODS, 4);
    if (ioctl(fd, SNDRV_PCM_IOCTL_HW_PARAMS, &p) == 0 && ioctl(fd, SNDRV_PCM_IOCTL_PREPARE) == 0) return fd;
    err = std::string("device rejected this format/rate: ") + strerror(errno);
  }
  close(fd); return -1;
}
static void play(int sock, unsigned rate, unsigned ch, int bits, int card, int dev) {
  if (ch < 1 || ch > 2 || (bits != 16 && bits != 24 && bits != 32) || rate < 8000 || rate > 768000) { sendAll(sock, "ERR unsupported format\n"); return; }
  int format = bits == 16 ? SNDRV_PCM_FORMAT_S16_LE : bits == 24 ? SNDRV_PCM_FORMAT_S24_3LE : SNDRV_PCM_FORMAT_S32_LE;
  std::string err; int pcm = openPcm(card, dev, rate, ch, format, err);
  if (pcm < 0) { sendAll(sock, "ERR " + err + "\n"); return; }
  sendAll(sock, "OK\n");
  mlockall(MCL_CURRENT | MCL_FUTURE); sched_param sp{}; sp.sched_priority = 2; sched_setscheduler(0, SCHED_FIFO, &sp);
  cpu_set_t big; if (bigCores(&big)) sched_setaffinity(0, sizeof big, &big);
  size_t frame = ch * bits / 8, have = 0; std::vector<uint8_t> buf(frame * 4096);
  while (!quit) {
    ssize_t k = read(sock, buf.data() + have, buf.size() - have); if (k <= 0) break;   // app closed the socket: stop
    have += k; size_t frames = have / frame; if (!frames) continue;
    if (bits == 32) for (size_t i = 0; i < frames * ch; i++) { float f; memcpy(&f, &buf[i * 4], 4); f = f > 1 ? 1 : f < -1 ? -1 : f; int32_t v = (int32_t)((double)f * 2147483647.0); memcpy(&buf[i * 4], &v, 4); }
    size_t done = 0; int errors = 0;
    while (done < frames && !quit && errors < 8) {
      snd_xferi x{}; x.buf = buf.data() + done * frame; x.frames = frames - done;
      if (ioctl(pcm, SNDRV_PCM_IOCTL_WRITEI_FRAMES, &x) == 0) { done += x.result; errors = 0; }
      else { errors++; if (ioctl(pcm, SNDRV_PCM_IOCTL_PREPARE) != 0) break; }
    }
    if (done < frames) break;
    have -= frames * frame; memmove(buf.data(), buf.data() + frames * frame, have);
  }
  ioctl(pcm, SNDRV_PCM_IOCTL_DROP); close(pcm);
}

int main(int argc, char** argv) {
  if (argc != 3) return 2;
  uid_t uid = (uid_t)strtoul(argv[1], nullptr, 10);
  struct sigaction sa{}; sa.sa_handler = onSignal; sigaction(SIGTERM, &sa, nullptr); sigaction(SIGINT, &sa, nullptr); sigaction(SIGHUP, &sa, nullptr); signal(SIGPIPE, SIG_IGN);
  int s = socket(AF_UNIX, SOCK_STREAM, 0); sockaddr_un a{}; a.sun_family = AF_UNIX;
  size_t len = strlen(argv[2]); if (s < 0 || len + 1 > sizeof a.sun_path) return 2;
  memcpy(a.sun_path + 1, argv[2], len);
  if (connect(s, (sockaddr*)&a, offsetof(sockaddr_un, sun_path) + 1 + len) != 0) return 3;
  // The other end must be the app itself. Anything else is dropped before a single command is read.
  ucred cred{}; socklen_t cl = sizeof cred;
  if (getsockopt(s, SOL_SOCKET, SO_PEERCRED, &cred, &cl) != 0 || cred.uid != uid) { close(s); return 77; }
  std::string line;
  while (!quit && readLine(s, line)) {
    int pid, ch, bits, card, dev; unsigned rate;
    if (sscanf(line.c_str(), "BOOST %d", &pid) == 1) sendAll(s, "OK " + std::to_string(boost(pid, uid)) + "\n");
    else if (line == "UNBOOST") { unboost(); sendAll(s, "OK\n"); }
    else if (line == "LIST") { FILE* f = fopen("/proc/asound/pcm", "r"); char b[256]; while (f && fgets(b, sizeof b, f)) if (strstr(b, "playback")) sendAll(s, b); if (f) fclose(f); sendAll(s, "END\n"); }
    else if (sscanf(line.c_str(), "PLAY %u %d %d %d %d", &rate, &ch, &bits, &card, &dev) == 5) { play(s, rate, ch, bits, card, dev); break; }
    else sendAll(s, "ERR unknown command\n");
  }
  unboost(); close(s); return 0;
}
