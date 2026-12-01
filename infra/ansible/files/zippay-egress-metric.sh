#!/usr/bin/env bash
# Ansible 관리 파일. DB에서 외부(80·443)로 나가려다 ufw에 막힌 패킷 수를 node_exporter textfile 지표로 낸다.
# S4 2차(12/1): 막기만 하면 침해 시도를 아무도 모른다 → 지표 → Prometheus 알림(DbEgressBlocked) → Slack.
# ufw의 "deny out 80,443/tcp" 규칙(ufw-user-output 체인의 DROP)에 걸린 누적 패킷 수
set -euo pipefail
DIR=/var/lib/prometheus/node-exporter
n=$(iptables -w -nvxL ufw-user-output 2>/dev/null | awk '$3=="DROP" && /dports 80,443/ {s+=$1} END {print s+0}')
tmp=$(mktemp "$DIR/.zippay_egress.XXXXXX")
printf '# HELP zippay_egress_blocked_packets_total 외부 80·443으로 나가려다 ufw에 막힌 패킷 수(누적)\n# TYPE zippay_egress_blocked_packets_total counter\nzippay_egress_blocked_packets_total %s\n' "$n" > "$tmp"
chmod 0644 "$tmp"; mv "$tmp" "$DIR/zippay_egress.prom"
