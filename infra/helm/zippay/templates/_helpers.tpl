{{- define "zippay.labels" -}}
app.kubernetes.io/part-of: zippay
app.kubernetes.io/managed-by: {{ .Release.Service }}
helm.sh/chart: {{ .Chart.Name }}-{{ .Chart.Version }}
{{- end }}

{{- define "zippay.image" -}}
{{- $repo := required "image.repository가 필요하다 (--set image.repository=<Docker Hub 계정>)" .root.Values.image.repository -}}
{{- $tag := required "image.tag가 필요하다 (--set image.tag=<커밋 SHA>)" .root.Values.image.tag -}}
{{- if eq $tag "latest" }}{{ fail "image.tag에 latest를 쓰지 않는다 (커밋 SHA)" }}{{ end -}}
{{ $repo }}/zippay-{{ .app }}:{{ $tag }}
{{- end }}

{{/* 두 worker에 나눠 배치.
     - nodeTaintsPolicy: Honor — 기본값(Ignore)이면 drain·장애로 taint가 붙은 노드도 개수에 넣어 남은 노드에 다시 뜨지 못한다
     - matchLabelKeys: pod-template-hash — 같은 버전(ReplicaSet)의 파드끼리만 센다. 없으면 롤링 중 옛 파드가 계산에 끼어
       새 파드가 한 노드에 몰린다(11/28 rollout restart 후 6개 전부 w1에 몰린 것을 확인) */}}
{{- define "zippay.spread" -}}
topologySpreadConstraints:
  - maxSkew: 1
    topologyKey: kubernetes.io/hostname
    whenUnsatisfiable: DoNotSchedule
    nodeTaintsPolicy: Honor
    matchLabelKeys: ["pod-template-hash"]
    labelSelector:
      matchLabels:
        app.kubernetes.io/name: {{ . }}
{{- end }}

{{- define "zippay.containerSecurity" -}}
securityContext:
  allowPrivilegeEscalation: false
  readOnlyRootFilesystem: true
  capabilities:
    drop: ["ALL"]
{{- end }}

{{/* 노드 장애 시 파드를 다른 노드로 옮기기까지의 대기 시간.
     K8s 기본은 노드가 NotReady/Unreachable이 된 뒤 300초를 기다린다 → S1 1차(12/1)에서 백엔드 1개로 5분 26초를 버텼다.
     짧게 하면 빨리 옮기지만, 잠깐의 네트워크 끊김에도 파드를 옮겨 불필요한 재시작이 생길 수 있다(트레이드오프). */}}
{{- define "zippay.nodeFailureTolerations" -}}
{{- with .Values.nodeFailure.tolerationSeconds -}}
tolerations:
  - key: node.kubernetes.io/not-ready
    operator: Exists
    effect: NoExecute
    tolerationSeconds: {{ . }}
  - key: node.kubernetes.io/unreachable
    operator: Exists
    effect: NoExecute
    tolerationSeconds: {{ . }}
{{- end }}
{{- end }}
