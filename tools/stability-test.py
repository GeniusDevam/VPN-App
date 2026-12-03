#!/usr/bin/env python3
"""Tunnel stability against LIVE VPN Gate relays, with the app's reconnect settings and with the engine defaults.

For a handful of relays (TCP and, when listed, UDP) it runs a real OpenVPN client with the app's relay-identity policy and:
  1. records what the relay pushes (its keepalive: SoftEther sends "ping 3,ping-restart 10") and the VPN address it assigns;
  2. holds the tunnel for HOLD seconds and counts restarts (natural instability on this network);
  3. cuts all traffic to and from the relay for STALL seconds with iptables (a dead zone on a phone), then measures how long
     the tunnel takes to come back, and whether the relay assigned a different VPN address afterwards (apps' connections break
     when it does);
  4. repeats with the engine's default retry timing, for comparison.
Nothing is routed (--route-noexec --ifconfig-noexec); only the relay's own address is blocked during the stall.
Live volunteers differ from run to run: this is a report, not a gate. Writes a Markdown table to $GITHUB_STEP_SUMMARY if set.
Needs root (tun devices, iptables)."""
import base64, csv, concurrent.futures as cf, os, re, subprocess, sys, tempfile, time, urllib.request

N = int(os.environ.get("N", "4"))          # relays
HOLD = int(os.environ.get("HOLD", "45"))   # seconds of quiet hold before the stall
STALL = int(os.environ.get("STALL", "12"))  # seconds of total blackout
AFTER = int(os.environ.get("AFTER", "60"))  # seconds observed after the stall

# Timing-relevant options, exactly as TunnelManager.buildProfile produces them, and the engine defaults they replace.
VARIANTS = {
    "app": ["--connect-retry", "1", "5", "--connect-timeout", "10"],
    "defaults": ["--connect-retry", "2", "300"],
    # the two halves of "app", to tell which one matters when the two differ
    "retry-only": ["--connect-retry", "1", "5"],
    "timeout-only": ["--connect-retry", "2", "300", "--connect-timeout", "10"],
}
PAUSE = int(os.environ.get("PAUSE", "20"))  # seconds between two runs on the same relay, so one run's attempts do not affect the next
INTERESTING = re.compile(r"SIGUSR1|Restart pause|Attempting to establish|TCP connection established|TCP: connect|Connection reset|"
                         r"server_poll|Server poll|TLS Error|TLS handshake|AUTH|Initialization Sequence|Peer Connection|"
                         r"Inactivity|error|refused|timed out|Network is unreachable", re.I)
IPV4 = re.compile(r"\b(\d{1,3})\.(\d{1,3})\.\d{1,3}\.\d{1,3}\b")

raw = urllib.request.urlopen("https://www.vpngate.net/api/iphone/", timeout=60).read().decode("utf-8", "replace")
rows = [r for r in csv.reader(l for l in raw.splitlines() if l and l[0] not in "*#") if len(r) >= 15]
servers = []
for r in rows:
    try:
        cfg = base64.b64decode(r[-1]).decode("utf-8", "replace")
        proto = re.search(r"^proto\s+(\S+)", cfg, re.M)
        if not proto or "tls-crypt" in cfg or "tls-auth" in cfg:
            continue
        servers.append(dict(id=r[0], ip=r[1], score=int(r[2] or 0), cfg=cfg, proto=proto.group(1)))
    except Exception:
        pass
servers.sort(key=lambda s: -s["score"])
udp = [s for s in servers if s["proto"].startswith("udp")][: max(1, N // 4)]
tcp = [s for s in servers if s["proto"].startswith("tcp")][: N - len(udp)]
pick = tcp + udp
print(f"relays listed: {len(servers)}; testing {len(pick)}: " + ", ".join(f"{s['id']} ({s['proto']})" for s in pick))
creds = tempfile.NamedTemporaryFile("w", delete=False); creds.write("vpn\nvpn\n"); creds.close()


def ipt(action, ip):
    for chain, flag in (("OUTPUT", "-d"), ("INPUT", "-s")):
        subprocess.run(["sudo", "iptables", action, chain, flag, ip, "-j", "DROP"], capture_output=True)


def run(idx, s, variant):
    f = tempfile.NamedTemporaryFile("w", suffix=".ovpn", delete=False); f.write(s["cfg"]); f.close()
    log = tempfile.NamedTemporaryFile("w", suffix=".log", delete=False).name
    dev = f"tun{60 + idx}"
    cmd = ["sudo", "openvpn", "--config", f.name, "--dev", dev, "--verb", "4", "--auth-user-pass", creds.name,
           "--route-noexec", "--ifconfig-noexec", "--script-security", "0", "--nobind", "--persist-tun", "--persist-key",
           "--pull-filter", "ignore", "redirect-gateway", "--pull-filter", "ignore", "dhcp-option",
           "--remote-cert-tls", "server", "--verify-x509-name", "opengw.net", "name", "--allow-compression", "no",
           "--log", log] + VARIANTS[variant]
    p = subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    t0 = time.time()
    out = dict(relay=s["id"], proto=s["proto"], variant=variant)
    def text():
        try: return open(log, errors="replace").read()
        except Exception: return ""
    while time.time() - t0 < 30 and "Initialization Sequence Completed" not in text():
        time.sleep(0.5)
    if "Initialization Sequence Completed" not in text():
        subprocess.run(["sudo", "kill", str(p.pid)]); p.wait()
        out["result"] = "no initial connection"
        out["log_tail"] = tail(text(), 0)
        return out
    out["connect_s"] = round(time.time() - t0, 1)
    time.sleep(HOLD)
    hold_restarts = text().count("SIGUSR1[")
    ipt("-I", s["ip"]); time.sleep(STALL); ipt("-D", s["ip"])
    stall_end = time.time()
    inits_before = text().count("Initialization Sequence Completed")
    back = None
    while time.time() - stall_end < AFTER:
        time.sleep(0.5)
        t = text()
        restarted = t.count("SIGUSR1[") > hold_restarts
        if not restarted and time.time() - stall_end > 15:
            back = 0.0  # the tunnel never restarted: it rode out the stall
            break
        if restarted and t.count("Initialization Sequence Completed") > inits_before:
            back = round(time.time() - stall_end, 1)
            break
    subprocess.run(["sudo", "kill", str(p.pid)]); p.wait()
    t = text()
    push = re.findall(r"PUSH: Received control message: '([^']*)'", t)
    keep = sorted(set(re.findall(r"ping(?:-restart)? \d+", ",".join(push))))
    ips = [m for m in re.findall(r"ifconfig (\d+\.\d+\.\d+\.\d+)", ",".join(push))]
    out.update(
        pushed_keepalive=" ".join(keep) or "-",
        hold_restarts=hold_restarts,
        restart_reasons=",".join(sorted(set(re.findall(r"SIGUSR1\[soft,([^\]]+)\]", t)))) or "-",
        recovered_s=back if back is not None else f">{AFTER}",
        attempts=len(re.findall(r"Attempting to establish|UDP link remote", t)),
        same_ip_after=("yes" if len(set(ips)) == 1 else "no") if len(ips) >= 2 else "n/a (no reconnect)",
        result="ok",
    )
    if back is None:
        out["log_tail"] = tail(t, stall_end - 2)
    return out


def tail(t, since):
    """Engine log lines from [since] on (OpenVPN's own timestamps), only the interesting ones, addresses masked."""
    lines = []
    for line in t.splitlines():
        m = re.match(r"(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d)", line)
        if m and time.mktime(time.strptime(m.group(1), "%Y-%m-%d %H:%M:%S")) < since:
            continue
        if INTERESTING.search(line):
            lines.append(IPV4.sub(r"\1.\2.x.x", line[:200]))
    return lines[-40:]


# The two variants of one relay run one after the other (same relay, same blackout rules); relays run in parallel.
def per_relay(i_s):
    i, s = i_s
    names = list(VARIANTS)
    order = names[i % len(names):] + names[: i % len(names)]  # rotate, so no variant always runs first on a fresh relay
    res = []
    for k, v in enumerate(order):
        if k:
            time.sleep(PAUSE)
        res.append(run(i * len(names) + k, s, v))
    return res

with cf.ThreadPoolExecutor(len(pick) or 1) as ex:
    results = [r for rs in ex.map(per_relay, enumerate(pick)) for r in rs]

cols = ["relay", "proto", "variant", "result", "connect_s", "pushed_keepalive", "hold_restarts", "restart_reasons", "recovered_s", "attempts", "same_ip_after"]
lines = ["| " + " | ".join(cols) + " |", "|" + "---|" * len(cols)]
for r in results:
    lines.append("| " + " | ".join(str(r.get(c, "")) for c in cols) + " |")
report = f"### Tunnel stability against live relays (hold {HOLD} s, blackout {STALL} s, observe {AFTER} s)\n\n" + "\n".join(lines) + "\n"
print(report)
for r in results:
    if r.get("log_tail"):
        print(f"--- {r['relay']} ({r['proto']}), variant {r['variant']}: {r['result']}, recovered {r.get('recovered_s', '-')}")
        print("\n".join(r["log_tail"]))
if os.environ.get("GITHUB_STEP_SUMMARY"):
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as fh:
        fh.write(report)
ok = [r for r in results if r.get("result") == "ok"]
if not ok:
    print("INCONCLUSIVE: no relay could be connected from this runner")
sys.exit(0)
