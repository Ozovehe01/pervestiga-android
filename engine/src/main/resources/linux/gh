#!/usr/bin/env -S python3 -I
# GitHub's own program (gh) with the connection the user made in Pervestiga. What it asks GitHub goes by way of the
# same gate as git's (the app's engine/GitGate.kt; the web's /api/git for the cloud's machine), which adds the user's key
# outside: nothing in here ever has it. A sign-in the user made here (gh auth login), or a token they set, comes first.
import os, re, shutil, signal, socket, ssl, subprocess, sys, tempfile, threading

here = os.path.realpath(__file__)
def programs():
    for d in os.environ.get("PATH", "").split(":"):
        p = os.path.join(d or ".", "gh")
        if os.path.isfile(p) and os.access(p, os.X_OK) and os.path.realpath(p) != here: yield p
real = next(programs(), None)
if not real: sys.exit("bash: gh: command not found")
args = sys.argv[1:]
def plain(): os.execv(real, [real] + args)

own = os.environ.get("GH_CONFIG_DIR") or os.path.join(os.environ.get("XDG_CONFIG_HOME") or os.path.expanduser("~/.config"), "gh")
def text(path):
    try:
        with open(path) as f: return f.read()
    except OSError: return ""
git = text(os.environ.get("GIT_CONFIG_SYSTEM") or "/etc/gitconfig")
gate = re.search(r'^\[url "(https?)://([^/:"]+)(?::(\d+))?(/[^"]*?)/?"\]', git, re.M) if git.startswith("# Kept by Pervestiga.") else None
if (not gate or not args or any(os.environ.get(k) for k in ("GH_TOKEN", "GITHUB_TOKEN")) or os.environ.get("GH_HOST", "github.com") != "github.com"
        or text(os.path.join(own, "hosts.yml")).strip() or args[0] in ("config", "alias", "completion", "help", "version", "--version", "--help")
        or (args[0] == "auth" and args[1:2] != ["status"])): plain()
# The cloud's gate is told by a ticket which command it is for.
ticket = re.search(r'^\textraHeader = "([^"\n]+)"', git, re.M)
scheme, host, port, path = gate[1], gate[2], int(gate[3] or (443 if gate[1] == "https" else 80)), gate[4]

def head(c):
    b = b""
    while b"\r\n\r\n" not in b:
        part = c.recv(65536)
        if not part or len(b) > 200_000: return None, b""
        b += part
    i = b.index(b"\r\n\r\n")
    return b[:i].decode("latin-1").split("\r\n"), b[i + 4:]

def tls(to, port): return ssl.create_default_context().wrap_socket(through(to, port), server_hostname=to)
def through(to, port):
    # A build machine may only reach the internet by a proxy; a phone has none.
    p = re.match(r"https?://(?:[^@/]*@)?([^:/]+):(\d+)", os.environ.get("https_proxy") or os.environ.get("HTTPS_PROXY") or "")
    if not p: return socket.create_connection((to, port), 30)
    s = socket.create_connection((p[1], int(p[2])), 30)
    s.sendall(("CONNECT %s:%d HTTP/1.1\r\nHost: %s:%d\r\n\r\n" % (to, port, to, port)).encode())
    b = b""
    while not b.endswith(b"\r\n\r\n"):
        part = s.recv(1)
        if not part: raise OSError("the proxy closed the connection")
        b += part
    if b" 200" not in b.split(b"\r\n")[0]: raise OSError("the proxy refused the connection")
    return s

def carry(a, b):
    try:
        while part := a.recv(65536): b.sendall(part)
    except OSError: pass

def serve(c):
    with c:
        out = None
        try:
            lines, rest = head(c)
            if not lines: return
            method, target, _ = lines[0].split(" ", 2)
            to = next((l.split(":", 1)[1].strip() for l in lines[1:] if l.lower().startswith("host:")), "").split(":")[0].lower()
            keep = [l for l in lines[1:] if not l.lower().startswith(("host:", "authorization:", "connection:"))]
            if to in ("api.github.com", "uploads.github.com"):
                target = path + "/" + to + target
                out = tls(host, port) if scheme == "https" else socket.create_connection((host, port), 30)
                to = host
                if ticket: keep.append(ticket[1])
            else: out = tls(to, 443) # a file GitHub keeps elsewhere, whose address is all it takes
            out.settimeout(None)
            out.sendall("\r\n".join(["%s %s HTTP/1.1" % (method, target), "Host: " + to, "Connection: close"] + keep + ["", ""]).encode("latin-1") + rest)
            threading.Thread(target=carry, args=(c, out), daemon=True).start()
            carry(out, c)
        except (OSError, ValueError) as e:
            said = ('{"message":"GitHub can\'t be reached: %s"}' % str(e).replace("\\", "").replace('"', "'")).encode()
            try: c.sendall(b"HTTP/1.1 502 Bad Gateway\r\nContent-Type: application/json\r\nConnection: close\r\nContent-Length: %d\r\n\r\n" % len(said) + said)
            except OSError: pass
        finally:
            # Said to both ends: closing alone does nothing while the other way is still being read.
            for s in (c, out):
                try: s and s.shutdown(socket.SHUT_RDWR)
                except OSError: pass
            if out: out.close()

at = tempfile.mkdtemp(prefix="gh-")
code = 1
try:
    door = socket.socket(socket.AF_UNIX)
    door.bind(at + "/s"); door.listen(64)
    def let():
        while True:
            try: c, _ = door.accept()
            except OSError: return
            threading.Thread(target=serve, args=(c,), daemon=True).start()
    threading.Thread(target=let, daemon=True).start()
    who = re.search(r"^\[user\]\n\tname = (.+)$", git, re.M)
    who = who[1] if who and re.fullmatch(r"[A-Za-z0-9-]+", who[1]) else "github"
    # The user's own settings of gh, with the way out. The token is only a word: the gate puts the real one in its place.
    mine = [l for l in text(os.path.join(own, "config.yml")).splitlines() if not re.match(r"(http_unix_socket|version)\s*:", l)]
    with open(at + "/config.yml", "w") as f: f.write("\n".join(mine + ['version: "1"', "http_unix_socket: " + at + "/s", ""]))
    with open(at + "/hosts.yml", "w") as f:
        f.write("github.com:\n    git_protocol: https\n    users:\n        %s:\n            oauth_token: connected-in-pervestiga\n    user: %s\n    oauth_token: connected-in-pervestiga\n" % (who, who))
    child = None
    def pass_on(n, _):
        if child and n in (signal.SIGTERM, signal.SIGHUP): child.send_signal(n)
    for n in (signal.SIGINT, signal.SIGQUIT, signal.SIGTERM, signal.SIGHUP): signal.signal(n, pass_on)
    child = subprocess.Popen([real] + args, env={**os.environ, "GH_CONFIG_DIR": at})
    code = child.wait()
finally: shutil.rmtree(at, ignore_errors=True)
sys.exit(code if code >= 0 else 128 - code)
