#!/usr/bin/env bash
# Stability lab: reproduces how an OpenVPN tunnel to a VPN Gate relay behaves through network trouble, on one Linux machine.
#
# Server: stock OpenVPN configured with SoftEther's OpenVPN timings (SoftEther VPN Stable, src/Cedar/Interop_OpenVPN.h/.c:
# PUSH_REPLY "ping 3,ping-restart 10"; the relay pings every 3 s; a session that sends it nothing for 10 s is deleted).
# Client: the app's timing-relevant options (variant "app"), the engine defaults ("defaults"), or the alternatives that were
# measured and rejected (see docs/STABILITY.md). Client and server run in separate network namespaces joined by a veth pair;
# stalls and packet loss are injected with iptables in the client's namespace. Nothing outside the namespaces is touched.
#
#   sudo tools/stability-lab.sh <tcp|udp> <defaults|app|keepalive30|ping1> <scenario>
#   scenarios: down<N> up<N> both<N> (one-way or two-way blackout of N s), loss<P> (P% random loss both ways for 60 s),
#              iloss<P> (the same for 120 s on an idle tunnel; count restarts, the outage column is not meaningful there),
#              restart30 (relay process down for 30 s), gone (relay unreachable for good)
# Prints one result line. Needs root, openvpn, openssl, iproute2, iptables, ping, python3.
set -uo pipefail
PROTO=$1 VAR=$2 SC=$3
LAB="${LAB_DIR:-/tmp/vpnapp-stability-lab}"; mkdir -p "$LAB"
if [ ! -f "$LAB/pki/ca.crt" ]; then
  ( mkdir -p "$LAB/pki" && cd "$LAB/pki"
    openssl req -x509 -newkey rsa:2048 -nodes -keyout ca.key -out ca.crt -days 30 -subj "/CN=lab-ca" 2>/dev/null
    printf 'basicConstraints=CA:FALSE\nkeyUsage=digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\n' > srv.ext
    printf 'basicConstraints=CA:FALSE\nkeyUsage=digitalSignature\nextendedKeyUsage=clientAuth\n' > cli.ext
    for n in srv cli; do
      cn=$([ $n = srv ] && echo lab-relay || echo lab-client)
      openssl req -newkey rsa:2048 -nodes -keyout $n.key -out $n.csr -subj "/CN=$cn" 2>/dev/null
      openssl x509 -req -in $n.csr -CA ca.crt -CAkey ca.key -CAcreateserial -out $n.crt -days 30 -extfile $n.ext 2>/dev/null
    done )
fi
PKI="$LAB/pki"
W=$(mktemp -d /tmp/lab.XXXX)   # per-case work dir
S=s$$ C=c$$
cleanup() {
  pkill -f "$W/" 2>/dev/null; sleep 0.3
  ip netns del $S 2>/dev/null; ip netns del $C 2>/dev/null
}
trap cleanup EXIT
ip netns add $S; ip netns add $C
ip link add vs$$ type veth peer name vc$$
ip link set vs$$ netns $S; ip link set vc$$ netns $C
ip -n $S addr add 10.99.0.1/24 dev vs$$; ip -n $C addr add 10.99.0.2/24 dev vc$$
ip -n $S link set vs$$ up; ip -n $C link set vc$$ up; ip -n $S link set lo up; ip -n $C link set lo up
# A realistic path (120 ms round trip, India <-> Japan) when the kernel has netem; without it the link has no added delay.
ip netns exec $S tc qdisc add dev vs$$ root netem delay 60ms 2>/dev/null || true
ip netns exec $C tc qdisc add dev vc$$ root netem delay 60ms 2>/dev/null || true

P=$([ $PROTO = tcp ] && echo "proto tcp-server" || echo "proto udp")
cat > $W/srv.conf <<X
mode server
tls-server
$P
port 443
dev tun
topology subnet
ifconfig 10.8.0.1 255.255.255.0
ifconfig-pool 10.8.0.10 10.8.0.200
push "topology subnet"
route-gateway 10.8.0.1
push "route-gateway 10.8.0.1"
ca $PKI/ca.crt
cert $PKI/srv.crt
key $PKI/srv.key
dh none
cipher AES-128-CBC
data-ciphers AES-128-CBC
auth SHA1
push "ping 3"
push "ping-restart 10"
ping 3
ping-restart 10
verb 3
X
CP=$([ $PROTO = tcp ] && echo "proto tcp-client" || echo "proto udp")
cat > $W/cli.conf <<X
client
dev tun
$CP
remote 10.99.0.1 443
nobind
persist-key
persist-tun
connect-retry 2 300
resolv-retry 60
remote-cert-tls server
verify-x509-name lab-relay name
tls-version-min 1.2
cipher AES-128-CBC
data-ciphers AES-128-CBC
data-ciphers-fallback AES-128-CBC
auth SHA1
ca $PKI/ca.crt
cert $PKI/cli.crt
key $PKI/cli.key
verb 3
X
case $VAR in
  defaults) ;;  # the engine's own timing: connect-retry 2 300, no connect timeout (OpenVPN default 120 s)
  app) printf 'connect-retry 1 5\nconnect-timeout 10\n' >> $W/cli.conf ;;  # what TunnelManager.buildProfile sets
  # measured and rejected (docs/STABILITY.md): a longer client keepalive, and one-second client pings
  keepalive30) printf 'pull-filter ignore "ping-restart"\nping-restart 30\nconnect-retry 1 5\nconnect-timeout 10\n' >> $W/cli.conf ;;
  ping1) printf 'pull-filter ignore "ping "\nping 1\nconnect-retry 1 5\nconnect-timeout 10\n' >> $W/cli.conf ;;
  *) echo "unknown variant $VAR" >&2; exit 64 ;;
esac

ip netns exec $S openvpn --config $W/srv.conf --log $W/srv.log --writepid $W/srv.pid --daemon
sleep 0.5
ip netns exec $C openvpn --config $W/cli.conf --log $W/cli.log --writepid $W/cli.pid --daemon
for i in $(seq 1 100); do grep -q "Initialization Sequence Completed" $W/cli.log 2>/dev/null && break; sleep 0.2; done
grep -q "Initialization Sequence Completed" $W/cli.log || { echo "$PROTO $VAR $SC: NO INITIAL CONNECTION"; tail -5 $W/cli.log; exit 1; }
ip netns exec $C ping -D -n -i 0.2 -W 1 10.8.0.1 > $W/ping.log 2>&1 &
PINGPID=$!
sleep 5
T0=$(date +%s.%N)
block() { # dir: down|up|both|none
  ip netns exec $C iptables -F
  case $1 in
    down) ip netns exec $C iptables -A INPUT -s 10.99.0.1 -j DROP ;;
    up) ip netns exec $C iptables -A OUTPUT -d 10.99.0.1 -j DROP ;;
    both) ip netns exec $C iptables -A INPUT -s 10.99.0.1 -j DROP; ip netns exec $C iptables -A OUTPUT -d 10.99.0.1 -j DROP ;;
  esac
}
OBS=45
case $SC in
  down*|up*|both*) D=${SC//[a-z]/}; block ${SC//[0-9]/}; sleep $D; block none ;;
  restart30) kill $(cat $W/srv.pid); sleep 30; ip netns exec $S openvpn --config $W/srv.conf --log-append $W/srv.log --writepid $W/srv.pid --daemon ;;
  gone) block both; OBS=150 ;;
  iloss*) # loss on an IDLE tunnel (no traffic but keepalives), as on a phone with the screen off; outage is not measurable here
         p=${SC//[a-z]/}; kill $PINGPID; ip netns exec $C iptables -A INPUT -s 10.99.0.1 -m statistic --mode random --probability 0.$p -j DROP
         ip netns exec $C iptables -A OUTPUT -d 10.99.0.1 -m statistic --mode random --probability 0.$p -j DROP
         sleep 120; block none; ip netns exec $C ping -D -n -i 0.2 -W 1 10.8.0.1 >> $W/ping.log 2>&1 & OBS=30 ;;
  loss*) p=${SC//[a-z]/}; ip netns exec $C iptables -A INPUT -s 10.99.0.1 -m statistic --mode random --probability 0.$p -j DROP
         ip netns exec $C iptables -A OUTPUT -d 10.99.0.1 -m statistic --mode random --probability 0.$p -j DROP
         sleep 60; block none ;;
esac
sleep $OBS
block none
python3 - "$W" "$T0" "$PROTO" "$VAR" "$SC" <<'PY'
import re,sys
w,t0,proto,var,sc=sys.argv[1],float(sys.argv[2]),*sys.argv[3:]
times=[float(m.group(1)) for m in re.finditer(r'^\[(\d+\.\d+)\].*bytes from', open(w+'/ping.log').read(), re.M)]
after=[t for t in times if t>=t0-1]
gaps=[b-a for a,b in zip(after,after[1:])]
outage=max(gaps) if gaps else float('nan')
recovered = bool(times) and times[-1] > t0 + 10
cli=open(w+'/cli.log').read(); srv=open(w+'/srv.log').read()
restarts=len(re.findall(r'SIGUSR1\[', cli))
reasons=sorted(set(re.findall(r'SIGUSR1\[soft,([^\]]+)\]', cli)))
inits=cli.count('Initialization Sequence Completed')-1
srvdrop=len(re.findall(r'Inactivity timeout|SIGUSR1\[soft,ping-restart\]', srv))
attempts=len(re.findall(r'Attempting to establish TCP connection|UDP link remote', cli))
print(f"{proto:3} {var:10} {sc:9} client-restarts={restarts} {','.join(reasons) or '-':28} server-dropped={srvdrop} reconnects={inits} attempts={attempts} longest-outage={outage:5.1f}s recovered={recovered}")
PY
