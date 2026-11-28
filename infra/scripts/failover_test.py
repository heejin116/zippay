#!/usr/bin/env python3
"""앱 계층 장애 시 서비스 연속성 측정 (VM 단계와 K8s 단계를 같은 방법으로).

LB 경유로 0.2초마다 API를 호출하면서, 중간에 장애를 넣었다가 되돌린다.
각 요청의 응답 코드와 응답한 upstream(X-Upstream 헤더)을 기록해 실패 건수와 복구 시간을 본다.

MODE (장애 종류)
    vm    : web VM 한 대의 백엔드 컨테이너 중단(STOP_AT) → 재기동(START_AT)          [기본]
    pod   : 백엔드 파드 1개 삭제(STOP_AT) → K8s가 새 파드를 띄워 Ready 2/2가 될 때까지
    drain : worker 노드 1대 drain(STOP_AT) → uncordon(START_AT). 파드가 남은 노드로 옮겨진다
    watch : 장애 없이 요청만 보낸다. 다른 터미널에서 배포(재배포·롤백)하는 동안 실패를 잴 때
PROBE (요청 종류)
    get  : GET  /api/users/me (로그인 없이 → 401)                                     [기본]
    post : POST /api/auth/login (없는 계정 → 401). lb는 POST를 다른 서버로 재시도하지 않아 결제 요청의 실패를 본다

사용 (zippay 루트에서, VPN 연결 상태, K8s 모드는 KUBECONFIG 필요):
    python3 infra/scripts/failover_test.py                      # VM: 첫 번째 web, 15초 중단 / 40초 재기동 / 60초
    MODE=pod   python3 infra/scripts/failover_test.py           # K8s: k8s-w1의 백엔드 파드 삭제
    MODE=drain DURATION=120 START_AT=90 python3 infra/scripts/failover_test.py   # K8s: k8s-w1 drain
    PROBE=post ...                                              # 같은 장애를 POST로

성공 판정: 401(백엔드가 응답) 또는 200. 그 외(502/503/504/000)는 실패.
drain 후에는 파드가 한 노드에 몰려 있다 → 끝나면 kubectl -n zippay rollout restart deploy, ingress-nginx도 같이.
"""
import csv, json, os, re, subprocess, sys, threading, time
from collections import Counter
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
INV = ROOT / "ansible" / "inventory.ini"

def parse_inventory():
    groups, cur = {}, None
    for line in INV.read_text().splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        m = re.match(r"\[(.+)\]", line)
        if m:
            cur = m.group(1); groups[cur] = []; continue
        if cur and "ansible_host=" in line:
            name = line.split()[0]
            ip = re.search(r"ansible_host=(\S+)", line).group(1)
            groups[cur].append((name, ip))
    return groups

g = parse_inventory()
LB_IP = g["lb"][0][1]
MODE = os.environ.get("MODE", "vm")
PROBE = os.environ.get("PROBE", "get")
DURATION = float(os.environ.get("DURATION", 60))
STOP_AT = float(os.environ.get("STOP_AT", 15))
START_AT = float(os.environ.get("START_AT", 40))
INTERVAL = 0.2
URL = f"https://{LB_IP}" + ("/api/auth/login" if PROBE == "post" else "/api/users/me")
COMPOSE = "sudo docker compose -f /opt/zippay/docker-compose.yml"
NS, SEL = "zippay", "app.kubernetes.io/name=zippay-backend"

def k8s_node_ips():
    m = re.search(r"^k8s_node_ips=(\[.*\])", INV.read_text(), re.M)
    return json.loads(m.group(1)) if m else []

def kubectl(*args):
    return subprocess.run(["kubectl", *args], capture_output=True, text=True)

def node_name(ip):  # worker IP → 노드 이름
    r = kubectl("get", "nodes", "-o", "json")
    for n in json.loads(r.stdout)["items"]:
        if any(a["address"] == ip for a in n["status"]["addresses"]):
            return n["metadata"]["name"]
    sys.exit(f"노드를 찾지 못했다: {ip}")

def backend_ready():  # Ready인 백엔드 파드 수
    r = kubectl("get", "pods", "-n", NS, "-l", SEL, "-o", "json")
    return sum(1 for p in json.loads(r.stdout)["items"]
               if p["metadata"].get("deletionTimestamp") is None
               and any(c["type"] == "Ready" and c["status"] == "True" for c in p["status"].get("conditions", [])))

if MODE == "watch":
    target_name, TARGET_IP = "-", "-"
elif MODE == "vm":
    target_name = sys.argv[1] if len(sys.argv) > 1 else g["web"][0][0]
    TARGET_IP = dict(g["web"])[target_name]
else:  # pod·drain: 기본 대상은 k8s-w1 (인자로 다른 worker IP)
    TARGET_IP = sys.argv[1] if len(sys.argv) > 1 else k8s_node_ips()[0]
    target_name = node_name(TARGET_IP)
    WANT = backend_ready()

events = []
t0 = time.time()

def mark(label):
    events.append((round(time.time() - t0, 2), label))

def ssh(cmd, label):
    mark(f"{label} 시작")
    subprocess.run(["ssh", "-o", "StrictHostKeyChecking=accept-new", f"ubuntu@{TARGET_IP}", cmd],
                   check=False, capture_output=True)
    mark(f"{label} 완료")

def wait_recovered(label):  # 백엔드 Ready 파드 수가 장애 전으로 돌아올 때까지 (최대 DURATION까지)
    time.sleep(1)
    while time.time() - t0 < DURATION:
        if backend_ready() >= WANT:
            mark(f"{label} (백엔드 Ready {WANT}/{WANT})"); return
        time.sleep(0.5)

def scheduler():
    if MODE == "watch":
        return
    time.sleep(STOP_AT)
    if MODE == "vm":
        ssh(f"{COMPOSE} stop backend", f"{target_name} 백엔드 중단")
        time.sleep(max(0, START_AT - (time.time() - t0))); ssh(f"{COMPOSE} start backend", f"{target_name} 백엔드 재기동")
    elif MODE == "pod":
        r = kubectl("get", "pods", "-n", NS, "-l", SEL, "--field-selector", f"spec.nodeName={target_name}",
                    "-o", "jsonpath={.items[0].metadata.name}")
        mark(f"파드 {r.stdout} 삭제 시작"); kubectl("delete", "pod", "-n", NS, r.stdout, "--wait=false"); mark("파드 삭제 요청 완료")
        wait_recovered("자가 복구 완료")
    elif MODE == "drain":
        mark(f"{target_name} drain 시작")
        kubectl("drain", target_name, "--ignore-daemonsets", "--delete-emptydir-data", "--timeout=120s")
        mark(f"{target_name} drain 완료"); wait_recovered("남은 노드에서 복구 완료")
        time.sleep(max(0, START_AT - (time.time() - t0)))
        mark(f"{target_name} uncordon"); kubectl("uncordon", target_name)

def probe():
    body = ["-X", "POST", "-H", "Content-Type: application/json",
            "-d", '{"email":"failover-probe@zippay.dev","password":"wrongpass1!"}'] if PROBE == "post" else []
    r = subprocess.run(["curl", "-sk", *body, "-o", "/dev/null", "-D", "-", "--max-time", "3",
                        "-w", "\n__CODE__ %{http_code} %{time_total}", URL],
                       capture_output=True, text=True)
    code, t = "000", "0"
    m = re.search(r"__CODE__ (\d+) ([\d.]+)", r.stdout)
    if m:
        code, t = m.group(1), m.group(2)
    up = re.search(r"(?im)^x-upstream:\s*(.+?)\s*$", r.stdout)
    return code, float(t), (up.group(1) if up else "")

out = ROOT / "evidence" / f"{datetime.now():%Y%m%d_%H%M%S}_failover_{MODE}_{PROBE}.csv"
out.parent.mkdir(exist_ok=True)
rows = []
threading.Thread(target=scheduler, daemon=True).start()
print(f"LB {LB_IP} · MODE={MODE} PROBE={PROBE} · 대상 {target_name}({TARGET_IP}) · {STOP_AT}s 장애 / {START_AT}s 복구 / {DURATION}s")
while (el := time.time() - t0) < DURATION:
    code, rt, up = probe()
    rows.append((round(el, 2), code, up, rt))
    time.sleep(max(0, INTERVAL - rt))

with out.open("w", newline="") as f:
    w = csv.writer(f); w.writerow(["elapsed_s", "http_code", "upstream", "time_total_s"]); w.writerows(rows)

ok = lambda c: c in ("200", "401")
fails = [r for r in rows if not ok(r[1])]
def phase(a, b):
    return Counter(r[2].split(",")[-1].strip() or "-" for r in rows if a <= r[0] < b and ok(r[1]))
stop_done = next((e[0] for e in events if re.search("중단 완료|삭제 요청 완료|drain 완료", e[1])), STOP_AT)
start_done = next((e[0] for e in events if re.search("재기동 완료|uncordon", e[1])), START_AT)
slow = max(rows, key=lambda r: r[3])
print("\n== 이벤트"); [print(f"  {t:6.2f}s  {e}") for t, e in events]
if MODE == "watch" and fails:  # 배포 중 실패 구간을 시각으로도 (배포 로그와 맞춰 보기)
    print(f"  첫 실패 {datetime.fromtimestamp(t0 + fails[0][0]):%H:%M:%S} · 마지막 실패 {datetime.fromtimestamp(t0 + fails[-1][0]):%H:%M:%S}")
print(f"\n== 요청 {len(rows)}건 · 성공 {len(rows)-len(fails)} · 실패 {len(fails)}")
if fails:
    print(f"  실패 구간: {fails[0][0]}s ~ {fails[-1][0]}s, 코드 {Counter(r[1] for r in fails)}")
print(f"  최장 응답: {slow[3]:.3f}s ({slow[0]}s 시점, {slow[2] or '-'})")
print(f"  응답한 upstream — 장애 전: {dict(phase(0, stop_done))}")
print(f"                    장애 중: {dict(phase(stop_done, start_done))}")
print(f"                    복구 후: {dict(phase(start_done, DURATION))}")
if MODE == "watch":
    pass
elif MODE == "vm":
    back = next((r[0] for r in rows if r[0] > start_done and TARGET_IP in r[2]), None)
    print(f"  재기동 후 {target_name}가 다시 응답하기까지: {round(back - start_done, 2) if back else '측정 구간 안에 없음'}s")
else:
    heal = next((e[0] for e in events if "복구 완료" in e[1]), None)
    print(f"  장애 시작부터 백엔드 Ready {WANT}/{WANT} 복구까지: {round(heal - STOP_AT, 2) if heal else '측정 구간 안에 없음'}s")
print(f"\n기록: {out}")
