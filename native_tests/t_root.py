# Host test of the root helper (needs to run as root). python3 t_root.py ./roothelper
import os, socket, subprocess, sys, time
H = os.path.abspath(sys.argv[1]); APP = 1234; fails = 0
def check(ok, msg):
    global fails; print(("  [PASS] " if ok else "  [FAIL] ") + msg); fails += (not ok)
def server(server_uid, expected_uid, script):
    """Listen as server_uid, start the helper expecting expected_uid, run `script` against it."""
    name = "h%d-%f" % (os.getpid(), time.time()); r, w = os.pipe(); pid = os.fork()
    if pid == 0:
        os.setgid(server_uid); os.setuid(server_uid)
        s = socket.socket(socket.AF_UNIX); s.bind("\0" + name); s.listen(1); os.write(w, b"x"); s.settimeout(10)
        c, _ = s.accept(); c.settimeout(10); out = script(c); os.write(w, out.encode()); c.close(); os._exit(0)
    os.read(r, 1); p = subprocess.Popen([H, str(expected_uid), name]); os.waitpid(pid, 0); os.close(w); out = os.read(r, 8192).decode(); rc = p.wait(10); return out, rc
def ask(c, line):
    c.sendall((line + "\n").encode()); return c.recv(4096).decode().strip()
def silent(c):
    try: c.sendall(b"LIST\n"); return "got:" + c.recv(100).decode()
    except OSError: return "got:"
out, rc = server(4321, APP, silent)
check(rc == 77 and out == "got:", "peer uid 4321 while expecting %d: rejected (exit %d), no reply to commands" % (APP, rc))
out, rc = server(APP, APP, lambda c: ask(c, "HELLO"))
check(out == "ERR unknown command" and rc == 0, "matching uid accepted: %r" % out)
# boost a process owned by the app uid, then confirm everything is restored
target = subprocess.Popen(["sleep", "30"], user=APP, group=APP)
def attrs():
    a = os.sched_getaffinity(target.pid); u = subprocess.run("grep -E 'uclamp.(min|max)' /proc/%d/sched | awk '{print $3}'" % target.pid, shell=True, capture_output=True, text=True).stdout.split(); return (sorted(a), u)
before = attrs(); mid = []
def s1(c):
    r = ask(c, "BOOST %d" % target.pid); during = attrs(); u = ask(c, "UNBOOST"); return r + "|" + u + "|" + repr(during) + "|" + repr(attrs())
out, rc = server(APP, APP, s1); r, u, during, after = out.split("|")
check(u == "OK" and after == repr(before), "boost (%s) then UNBOOST restores affinity/uclamp: before %s, during %s, after %s" % (r, before, during, after))
def s2(c): return ask(c, "BOOST %d" % target.pid)          # then close without UNBOOST
out, rc = server(APP, APP, s2); check(attrs() == before and rc == 0, "closing the socket alone also restores (%s)" % out)
other = subprocess.Popen(["sleep", "30"], user=4321, group=4321)
out, rc = server(APP, APP, lambda c: ask(c, "BOOST %d" % other.pid)); check(out == "OK -1", "refuses to boost another app's process: %s" % out)
out, rc = server(APP, APP, lambda c: ask(c, "PLAY 48000 2 16 0 0")); check(out.startswith("ERR") and rc == 0, "no sound device here -> clean error: %s" % out)
target.kill(); other.kill()
print("ALL PASSED" if not fails else "FAILED %d" % fails); sys.exit(fails)
