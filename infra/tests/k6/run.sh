#!/usr/bin/env bash
# k6 부하 테스트 실행 + 서버 상태 기록 → infra/evidence/<시각>_k6_<STAGE>_<RPS|stress>.*
# 사용 (zippay 루트, VPN 연결, k6 설치: brew install k6):
#   RATE=50  STAGE=vm ./infra/tests/k6/run.sh               # 목표 판정 (도착률 고정)
#   RATE=100 STAGE=vm ./infra/tests/k6/run.sh
#   SCENARIO=stress STAGE=vm ./infra/tests/k6/run.sh        # 계단식 부하 → 병목 지점 찾기
#   (K8s 단계에서는 STAGE=k8s — 같은 스크립트, 같은 PC에서 실행해 조건을 맞춘다)
#   STAGE=k8s: web VM 대신 worker 노드(ssh cloud@)의 vmstat, 백엔드 파드 CPU(kubectl top, KUBECONFIG 필요)를 기록한다.
#   시작 전에 lb upstream이 STAGE와 같은지 확인한다(다르면 중단: ansible-playbook site.yml --limit lb -e app_stage=<STAGE>)
# 선택: DURATION=3m USERS=50 STEPS=50,100,200,300,400,500 LOGIN_RATIO=0.05 MAX_LOAD=0.5 MAX_WAIT=300
#
# 실행 순서
#   1) 사전 점검: 모든 서버의 1분 평균 부하가 MAX_LOAD 아래로 내려올 때까지 기다린다
#      → 앞 측정의 부하가 남은 채로 다음 측정을 시작하지 않는다(측정 사이 누적 방지)
#   2) DB 상태 기록(거래 수·DB 크기·연결 수) — 전/후 비교
#   3) 측정 중 서버 상태 기록: 전 서버 vmstat(CPU·메모리·대기), web 컨테이너 CPU, DB 연결 수 (5초 간격)
#   4) k6 실행 → 끝나면 기록 중단, lb nginx 요청별 시간 로그 수집, 요약 출력(summarize.py)
#   (같은 시간대 그래프는 Grafana: http://<lb_ip>:3000 — Node Exporter Full 대시보드)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
SCENARIO="${SCENARIO:-steady}"
STAGE="${STAGE:-vm}"
if [ "$SCENARIO" = "steady" ]; then
  : "${RATE:?RATE(초당 요청 수)를 지정하세요. 예: RATE=50}"
  LABEL="${RATE}rps"
else
  LABEL="$SCENARIO"
fi
# 로그인을 섞으면 결과 파일 이름에 비율을 붙인다 (예: stress_login5)
if [ -n "${LOGIN_RATIO:-}" ] && [ "${LOGIN_RATIO}" != "0" ]; then
  LABEL="${LABEL}_login$(awk -v r="$LOGIN_RATIO" 'BEGIN { printf "%d", r * 100 }')"
fi
INV="$ROOT/ansible/inventory.ini"
LB_IP="$(terraform -chdir="$ROOT/terraform" output -raw lb_ip)"
OUT="$ROOT/evidence/$(date +%Y%m%d_%H%M%S)_k6_${STAGE}_${LABEL}"
SSH_OPTS=(-o BatchMode=yes -o StrictHostKeyChecking=accept-new -o ConnectTimeout=5 -o LogLevel=ERROR)

# K8s worker IP: 인벤토리 [all:vars]의 k8s_node_ips=["a","b"] (terraform k8s_node_ips)
k8s_ips() { grep -m1 '^k8s_node_ips=' "$INV" | grep -oE '[0-9]+(\.[0-9]+){3}'; }
# 인벤토리 → "이름 주소 포트 계정 DB역할" (격리망 DB는 VR 포트포워딩 포트, DB 역할은 primary·standby, 그 외 -)
# STAGE=k8s면 web VM은 빼고 worker 노드를 넣는다(CKS 노드 계정은 cloud)
hosts() {
  awk -v stage="$STAGE" '/ansible_host=/{ h=""; p=22; r="-"
         if (stage == "k8s" && $1 ~ /^web/) next
         for (i = 2; i <= NF; i++) { split($i, kv, "="); if (kv[1] == "ansible_host") h = kv[2]; if (kv[1] == "ansible_port") p = kv[2]; if (kv[1] == "db_role") r = kv[2] }
         print $1, h, p, "ubuntu", r }' "$INV"
  if [ "$STAGE" = "k8s" ]; then k8s_ips | awk '{ print "k8s-w" NR, $1, 22, "cloud", "-" }'; fi
}
# 기록 파일 이름: lb-<학번> → lb, web01-<학번> → web01, k8s-w1 → k8s-w1
label() { echo "${1%-[0-9]*}"; }
rssh() { local h=$1 p=$2 u=$3; shift 3; LC_ALL=C ssh "${SSH_OPTS[@]}" -p "$p" "$u@$h" "$@"; }
# 백그라운드용: exec로 서브셸을 ssh로 바꿔 $!가 ssh 자신을 가리키게 한다
# (함수를 그냥 &로 돌리면 $!는 서브셸이라, kill해도 ssh가 남아 기록이 계속됐다 — 11/19 확인)
rssh_bg() { local h=$1 p=$2 u=$3; shift 3; LC_ALL=C exec ssh "${SSH_OPTS[@]}" -p "$p" "$u@$h" "$@"; }

# K8s 백엔드 파드 CPU (kubectl top, metrics-server). VM의 docker stats와 같은 형식(100% = 코어 1개)으로
# 파드가 있는 worker별 파일(.docker_k8s-wN.log)에 쓴다 → summarize.py가 그대로 읽는다
k8s_pod_cpu() {
  local ips; ips="$(k8s_ips | paste -sd, -)"
  while true; do
    local ts; ts="$(date -u +%T)"
    # HPA로 파드가 늘고 줄어도 따라가도록 매번 파드 → 노드를 다시 읽는다
    kubectl get pods -n zippay -l app.kubernetes.io/name=zippay-backend \
      -o jsonpath='{range .items[*]}{.metadata.name} {.status.hostIP}{"\n"}{end}' > "$OUT.k8s_pods.txt" 2>/dev/null
    # 백엔드 Ready 파드 수(HPA 확장 시점·개수) — summarize.py가 단계별로 집계
    echo "$ts $(kubectl get deploy -n zippay zippay-backend -o jsonpath='{.status.readyReplicas}' 2>/dev/null)" >> "$OUT.replicas.log"
    kubectl top pods -n zippay -l app.kubernetes.io/name=zippay-backend --no-headers 2>/dev/null \
      | awk -v ts="$ts" -v out="$OUT" -v ips="$ips" -v podf="$OUT.k8s_pods.txt" '
          BEGIN { n = split(ips, I, ","); for (i = 1; i <= n; i++) w[I[i]] = "k8s-w" i
                  while ((getline line < podf) > 0) { split(line, b, " "); pw[b[1]] = w[b[2]] } }
          { cpu = $2; sub(/m$/, "", cpu); node = (pw[$1] != "") ? pw[$1] : "other"; sum[node] += cpu / 10 }
          # 노드별 백엔드 파드 CPU 합(파드가 2개 이상 같은 노드에 뜨면 합친다, 100% = 코어 1개)
          END { for (nd in sum) printf "# %s\nzippay-backend-1 %.1f%%\n", ts, sum[nd] >> (out ".docker_" nd ".log") }'
    sleep 5
  done
}

db_snapshot() {
  local name h p
  read -r name h p u r < <(hosts | awk '$5 == "primary"')   # 거래 수·DB 크기는 primary에서
  rssh "$h" "$p" "$u" "sudo -u postgres psql -d zippay -tAF ' | ' -c \"select now()::timestamp(0), 'tx=' || (select count(*) from ledger_transactions), 'size=' || pg_size_pretty(pg_database_size('zippay')), 'conns=' || (select count(*) from pg_stat_activity where datname = 'zippay')\"" 2>/dev/null
}

# lb upstream이 STAGE와 같은지 (VM: web:8080 / K8s: worker:30080) — 다른 단계를 재는 실수 방지
UP="$(curl -sk -o /dev/null -D - --max-time 5 "https://$LB_IP/api/users/me" | awk -F': ' 'tolower($1) == "x-upstream" { print $2 }' | tr -d '\r')"
case "$STAGE:$UP" in
  k8s:*:30080*|vm:*:8080*) echo "== lb upstream 확인: STAGE=$STAGE → $UP" ;;
  *) echo "lb upstream($UP)이 STAGE=$STAGE와 다르다: ansible-playbook site.yml --limit lb -e app_stage=$STAGE" >&2; exit 1 ;;
esac

echo "== [1/4] 사전 점검: 서버 부하가 ${MAX_LOAD:-0.5} 아래가 될 때까지 대기 (최대 ${MAX_WAIT:-300}초)"
deadline=$(( $(date +%s) + ${MAX_WAIT:-300} ))
while :; do
  busy=""; status=""
  while read -r name h p u r; do
    load=$(rssh "$h" "$p" "$u" "cut -d' ' -f1 /proc/loadavg" </dev/null)
    status+="$name=$load "
    awk -v l="$load" -v m="${MAX_LOAD:-0.5}" 'BEGIN { exit !(l >= m) }' && busy+="$name "
  done < <(hosts)
  echo "   $(date +%T) 1분 평균 부하: $status"
  [ -z "$busy" ] && break
  if [ "$(date +%s)" -ge "$deadline" ]; then echo "   대기 시간 초과 — 부하가 남은 서버: $busy (그대로 진행, 결과에 주의)"; break; fi
  sleep 15
done
{ echo "# 측정 전 상태 $(date -Iseconds)"; echo "load: $status"; echo "db: $(db_snapshot)"; } | tee "$OUT.server.txt"

echo "== [2/4] 서버 상태 기록 시작 (5초 간격)"
pids=()
cleanup() { for pid in "${pids[@]:-}"; do kill "$pid" 2>/dev/null || true; done; }
trap cleanup EXIT
while read -r name h p u r; do
  rssh_bg "$h" "$p" "$u" "vmstat -n -t 5" </dev/null > "$OUT.vmstat_$(label "$name").log" 2>&1 & pids+=($!)
  case "$name" in
    web*) # JVM이 도는 백엔드 컨테이너 CPU·메모리
      rssh_bg "$h" "$p" "$u" "while true; do echo \"# \$(date +%T)\"; sudo docker stats --no-stream --format '{{.Name}} {{.CPUPerc}} {{.MemUsage}}'; sleep 5; done" \
        </dev/null > "$OUT.docker_$(label "$name").log" 2>&1 & pids+=($!) ;;
    db*) # DB 연결 수 (커넥션 풀이 가득 차는지) — 앱이 붙는 primary에서만
      [ "$r" = "primary" ] || continue
      rssh_bg "$h" "$p" "$u" "while true; do echo \"\$(date +%T) \$(sudo -u postgres psql -tAc \"select count(*) filter (where state = 'active') || ' active / ' || count(*) || ' total' from pg_stat_activity where datname = 'zippay'\" 2>/dev/null)\"; sleep 5; done" \
        </dev/null > "$OUT.dbconn.log" 2>&1 & pids+=($!) ;;
  esac
done < <(hosts)
if [ "$STAGE" = "k8s" ]; then k8s_pod_cpu </dev/null 2>/dev/null & pids+=($!); fi

NGINX_FROM="$(date -u +%Y-%m-%dT%H:%M:%S)"   # lb 요청 시간 로그를 이 시각부터 가져온다(서버 시간 UTC)
echo "== [3/4] k6 실행: https://$LB_IP · ${SCENARIO} ${RATE:+${RATE} RPS} → $OUT.{log,json}"
set +e
k6 run \
  -e BASE_URL="https://$LB_IP" -e SCENARIO="$SCENARIO" -e RATE="${RATE:-50}" -e DURATION="${DURATION:-3m}" \
  -e USERS="${USERS:-50}" ${STEPS:+-e STEPS="$STEPS"} -e LOGIN_RATIO="${LOGIN_RATIO:-0}" \
  --summary-export "$OUT.json" \
  "$ROOT/tests/k6/load.js" 2>&1 | tee "$OUT.log"
k6_rc=${PIPESTATUS[0]}
set -e

echo "== [4/4] 기록 중단, 요약"
cleanup; trap - EXIT
# lb nginx 요청별 시간(rt·urt) — k6 시간과 비교해 지연이 어느 구간에서 생기는지 본다
read -r _ lbh lbp lbu _ < <(hosts | grep -E '^lb')
rssh "$lbh" "$lbp" "$lbu" "sudo awk -v s=$NGINX_FROM 'substr(\$1, 1, 19) >= s' /var/log/nginx/zippay_timing.log 2>/dev/null" > "$OUT.nginx.log" || true
{ echo "# 측정 후 상태 $(date -Iseconds)"; echo "db: $(db_snapshot)"; } | tee -a "$OUT.server.txt"
python3 "$ROOT/tests/k6/summarize.py" "$OUT" | tee "$OUT.summary.txt"
# k6 종료 코드: 0 통과, 99 기준 미달(측정은 유효), 그 외는 실행 오류
exit "$k6_rc"
