#!/usr/bin/env python3
"""시나리오(S1 장애 등) 대응 기록기 — 분 단위 타임라인을 사람 기억이 아니라 기록으로 남긴다.

켜 두면 끝낼 때까지(q + Enter) 다음을 동시에 기록한다.
  · 사용자 요청: lb 경유 POST /api/auth/login (DB까지 타는 경로, 없는 계정 → 401이 정상) 0.5초마다
  · 알림: lb Prometheus의 알림이 pending/firing/해제될 때마다 (시스템이 장애를 '안' 시각)
  · K8s: 노드 Ready 상태, 백엔드 파드 수·위치가 바뀔 때마다 (3초마다 확인)
  · 사람의 행동: 터미널에 메모를 치고 Enter → 그 시각으로 기록 (예: "콘솔에서 w2 정지", "Slack 알림 확인")
  · 절차서 스크립트(db_failover.sh)의 단계: evidence/.incident_marks에 쓴 줄을 그대로 가져온다

끝나면 evidence/<시각>_incident_<이름>/ 에
  timeline.csv(모든 이벤트, 시각 순) · probes.csv(요청 전부) · summary.txt(실패 구간·첫 알림·복구 시각)

사용 (zippay 루트, VPN, KUBECONFIG):
    NAME=s1_before python3 infra/scripts/incident_recorder.py
"""
import csv, json, os, re, subprocess, sys, threading, time, urllib.request
from collections import Counter
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
INV = ROOT / "ansible" / "inventory.ini"
LB_IP = re.search(r"^\[lb\]\s*\n(\S+)\s+ansible_host=(\S+)", INV.read_text(), re.M).group(2)
NAME = os.environ.get("NAME", "incident")
INTERVAL = 0.5
URL = f"https://{LB_IP}/api/auth/login"
NS, SEL = "zippay", "app.kubernetes.io/name=zippay-backend"
OUT = ROOT / "evidence" / f"{datetime.now():%Y%m%d_%H%M%S}_incident_{NAME}"
OUT.mkdir(parents=True, exist_ok=True)

t0 = time.time()
stop = threading.Event()
lock = threading.Lock()
events, probes = [], []

def now():
    return datetime.now().strftime("%H:%M:%S")

def mark(kind, text):
    el = round(time.time() - t0, 1)
    with lock:
        events.append((now(), el, kind, text))
    print(f"[{now()} +{el:7.1f}s] {kind:6} {text}", flush=True)

def probe_loop():
    body = '{"email":"incident-probe@zippay.dev","password":"wrongpass1!"}'
    prev_ok = True
    while not stop.is_set():
        s = time.time()
        r = subprocess.run(["curl", "-sk", "-X", "POST", "-H", "Content-Type: application/json", "-d", body,
                            "-o", "/dev/null", "--max-time", "3", "-w", "%{http_code} %{time_total}", URL],
                           capture_output=True, text=True)
        code, t = (r.stdout.split() + ["000", "0"])[:2]
        ok = code in ("200", "401")
        with lock:
            probes.append((now(), round(s - t0, 2), code, float(t)))
        if ok != prev_ok:
            mark("요청", ("실패 시작 (" + code + ")") if not ok else "다시 성공")
            prev_ok = ok
        stop.wait(max(0, INTERVAL - (time.time() - s)))

def alert_loop():
    state = {}
    while not stop.is_set():
        try:
            with urllib.request.urlopen(f"http://{LB_IP}:9090/api/v1/alerts", timeout=2) as r:
                cur = {}
                for a in json.load(r)["data"]["alerts"]:
                    key = f'{a["labels"].get("alertname")} {a["labels"].get("host", a["labels"].get("instance", ""))}'.strip()
                    cur[key] = a["state"]
            for k, v in cur.items():
                if state.get(k) != v:
                    mark("알림", f"{k} → {v.upper()}")
            for k in set(state) - set(cur):
                mark("알림", f"{k} → 해제")
            state = cur
        except Exception:
            pass
        stop.wait(1)

MARKS = ROOT / "evidence" / ".incident_marks"
def marks_loop():  # 다른 터미널의 스크립트가 남긴 단계 (db_failover.sh)
    MARKS.write_text("")
    pos = 0
    while not stop.is_set():
        try:
            with MARKS.open() as f:
                f.seek(pos)
                for ln in f.read().splitlines():
                    if ln.strip():
                        mark("절차", ln.split(" ", 2)[-1] if ln.count(" ") >= 2 else ln)
                pos = f.tell()
        except FileNotFoundError:
            pass
        stop.wait(0.5)

def k8s_loop():
    prev_nodes, prev_pods = None, None
    while not stop.is_set():
        try:
            n = json.loads(subprocess.run(["kubectl", "get", "nodes", "-o", "json"], capture_output=True, text=True, timeout=10).stdout)
            nodes = {}
            for i in n["items"]:
                ready = next((c["status"] for c in i["status"]["conditions"] if c["type"] == "Ready"), "?")
                nodes[i["metadata"]["name"][-5:]] = "Ready" if ready == "True" else "NotReady"
            p = json.loads(subprocess.run(["kubectl", "get", "pods", "-n", NS, "-l", SEL, "-o", "json"],
                                          capture_output=True, text=True, timeout=10).stdout)
            pods = []
            for i in p["items"]:
                if i["metadata"].get("deletionTimestamp"):
                    st = "Terminating"
                elif any(c["type"] == "Ready" and c["status"] == "True" for c in i["status"].get("conditions", [])):
                    st = "Ready"
                else:
                    st = i["status"].get("phase", "?")
                pods.append(f'{(i["spec"].get("nodeName") or "미배치")[-5:]}:{st}')
            pods = sorted(pods)
            if nodes != prev_nodes:
                mark("노드", " ".join(f"{k}={v}" for k, v in sorted(nodes.items())))
                prev_nodes = nodes
            if pods != prev_pods:
                mark("파드", f"backend Ready {sum(x.endswith(':Ready') for x in pods)} · " + " ".join(pods))
                prev_pods = pods
        except Exception as e:
            mark("K8s", f"조회 실패: {type(e).__name__}")
        stop.wait(3)

print(f"기록 시작 {now()} · lb {LB_IP} · 결과 {OUT}")
print("행동을 할 때마다 메모를 치고 Enter (예: 콘솔에서 w2 정지). 끝낼 때는 q + Enter\n")
for f in (probe_loop, alert_loop, k8s_loop, marks_loop):
    threading.Thread(target=f, daemon=True).start()
try:
    for line in sys.stdin:
        line = line.strip()
        if line == "q":
            break
        if line:
            mark("사람", line)
except KeyboardInterrupt:
    pass
stop.set(); time.sleep(1)

with (OUT / "timeline.csv").open("w", newline="") as f:
    w = csv.writer(f); w.writerow(["time", "elapsed_s", "kind", "event"]); w.writerows(sorted(events, key=lambda e: e[1]))
with (OUT / "probes.csv").open("w", newline="") as f:
    w = csv.writer(f); w.writerow(["time", "elapsed_s", "http_code", "time_total_s"]); w.writerows(probes)

ok = lambda c: c in ("200", "401")
runs, cur = [], None   # 연속 실패 구간
for t, el, code, rt in probes:
    if not ok(code):
        cur = cur or [t, el, t, el, Counter()]
        cur[2], cur[3] = t, el; cur[4][code] += 1
    elif cur:
        runs.append(cur); cur = None
if cur:
    runs.append(cur)
fails = sum(1 for p in probes if not ok(p[2]))
slow = max(probes, key=lambda p: p[3]) if probes else None
lines = [f"기록 {events[0][0] if events else '-'} ~ {now()} ({round(time.time() - t0)}s)",
         f"요청 {len(probes)}건 · 실패 {fails}건 ({fails / max(1, len(probes)) * 100:.2f}%)"]
if slow:
    lines.append(f"최장 응답 {slow[3]:.2f}s ({slow[0]})")
lines.append("연속 실패 구간:" if runs else "연속 실패 구간: 없음")
for a, ael, b, bel, c in runs:
    lines.append(f"  {a} ~ {b} ({bel - ael + INTERVAL:.1f}s, {sum(c.values())}건, {dict(c)})")
lines.append("\n타임라인:")
lines += [f"  {t} +{el:7.1f}s  {k:4}  {e}" for t, el, k, e in sorted(events, key=lambda e: e[1])]
(OUT / "summary.txt").write_text("\n".join(lines) + "\n")
print("\n" + "\n".join(lines[:4 + len(runs)]))
print(f"\n결과: {OUT}")
