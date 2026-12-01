variable "network_id" {
  description = "격리망 ID"
  type        = string
}

variable "zone" {
  description = "zone 이름"
  type        = string
}

variable "lb_id" {
  description = "lb VM ID (static NAT 대상)"
  type        = string
}

variable "db_ids" {
  description = "DB VM ID 목록(db01, db02 순). i번째 DB는 SSH db_ssh_port+i, PostgreSQL 5432+i로 포트포워딩"
  type        = list(string)
}

variable "admin_cidrs" {
  description = "관리 SSH 허용 출발지"
  type        = list(string)
}

variable "db_client_cidrs" {
  description = "DB 5432 허용 출발지 (앱 계층)"
  type        = list(string)
}

variable "db_ssh_port" {
  description = "DB SSH 포트포워딩 공개 포트"
  type        = number
}

variable "network_cidr" {
  description = "격리망 대역 (Egress 규칙 출발지)"
  type        = string
}

variable "egress_source_cidrs" {
  description = "격리망에서 인터넷(80·443)·앱 계층·모니터링 포트로 나갈 수 있는 출발지. lb만 (DB는 lb의 패키지 프록시를 쓴다)"
  type        = list(string)
}

variable "monitoring_ports" {
  description = "lb(Prometheus)가 격리망 밖으로 수집하러 나가는 TCP 포트 (web node_exporter 9100)"
  type        = list(string)
}

variable "app_ports" {
  description = "lb가 앱 계층으로 나가는 TCP 포트 (VM 단계: web 8080·8081 / K8s 단계: Ingress NodePort)"
  type        = list(string)
}
