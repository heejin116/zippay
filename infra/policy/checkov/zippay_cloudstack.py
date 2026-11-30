"""zippay Policy as Code — Solid Cloud(CloudStack) Terraform 보안 규칙 (Checkov 사용자 정의 검사)

Checkov·Trivy의 기본 Terraform 규칙은 AWS·Azure·GCP 리소스용이라 cloudstack_* 리소스에는 적용되는 규칙이 없다
(11/30 확인: 리소스 16개를 읽고도 기본 검사 0건). 그래서 이 과제의 보안 요구사항(노션 2장·DESIGN.md)을 규칙으로 옮긴다.
실행: checkov -d infra/terraform --external-checks-dir infra/policy/checkov --framework terraform
"""
import ipaddress

from checkov.common.models.enums import CheckCategories, CheckResult
from checkov.terraform.checks.resource.base_resource_check import BaseResourceCheck

PUBLIC_OK_PORTS = {"80", "443"}          # 서비스 입구만 인터넷(0.0.0.0/0)에 연다
DB_PORTS = {"5432", "5433"}              # DB(VR 포트포워딩) — 앱 계층의 단일 IP만


def _flat(v):
    """Checkov가 넘기는 값([[...]] 중첩)을 평평한 문자열 목록으로"""
    out = []
    for x in v if isinstance(v, list) else [v]:
        out.extend(_flat(x) if isinstance(x, list) else [str(x)])
    return out


def _rules(conf):
    return [r for r in conf.get("rule", []) if isinstance(r, dict)]


def _ports(rule):
    ps = set()
    for p in _flat(rule.get("ports", [])):
        if "-" in p:  # 범위 "8000-8100"
            a, b = p.split("-", 1)
            if a.isdigit() and b.isdigit():
                ps.update(str(i) for i in range(int(a), int(b) + 1))
        else:
            ps.add(p)
    return ps


def _cidrs(rule):
    return _flat(rule.get("cidr_list", []))


def _is_any(c):
    return c.strip() in ("0.0.0.0/0", "::/0")


class PublicIngressOnlyWeb(BaseResourceCheck):
    def __init__(self):
        super().__init__(
            name="ZIPPAY: 인터넷(0.0.0.0/0)에는 80·443만 연다 (관리·DB·관측 포트 노출 금지)",
            id="CKV_ZIPPAY_1",
            categories=[CheckCategories.NETWORKING],
            supported_resources=["cloudstack_firewall"],
        )

    def scan_resource_conf(self, conf):
        for r in _rules(conf):
            if any(_is_any(c) for c in _cidrs(r)) and not _ports(r) <= PUBLIC_OK_PORTS:
                self.details.append(f"0.0.0.0/0에 열린 포트: {sorted(_ports(r) - PUBLIC_OK_PORTS)}")
                return CheckResult.FAILED
        return CheckResult.PASSED


class DbPortSingleHosts(BaseResourceCheck):
    def __init__(self):
        super().__init__(
            name="ZIPPAY: DB 포트(5432·5433)는 앱 계층 단일 IP(/32)만 허용",
            id="CKV_ZIPPAY_2",
            categories=[CheckCategories.NETWORKING],
            supported_resources=["cloudstack_firewall"],
        )

    def scan_resource_conf(self, conf):
        for r in _rules(conf):
            if not (_ports(r) & DB_PORTS):
                continue
            for c in _cidrs(r):
                if c.startswith("var.") or "${" in c:   # 값이 정해지지 않은 변수 — 판단 불가는 통과로 두지 않고 실패
                    self.details.append(f"DB 포트 출발지를 정적으로 확인할 수 없음: {c}")
                    return CheckResult.FAILED
                try:
                    if ipaddress.ip_network(c, strict=False).prefixlen != 32:
                        self.details.append(f"DB 포트 출발지가 대역: {c}")
                        return CheckResult.FAILED
                except ValueError:
                    return CheckResult.FAILED
        return CheckResult.PASSED


class EgressExplicitPorts(BaseResourceCheck):
    def __init__(self):
        super().__init__(
            name="ZIPPAY: 아웃바운드(Egress)는 프로토콜·포트를 명시 (전체 허용 금지)",
            id="CKV_ZIPPAY_3",
            categories=[CheckCategories.NETWORKING],
            supported_resources=["cloudstack_egress_firewall"],
        )

    def scan_resource_conf(self, conf):
        for r in _rules(conf):
            proto = (_flat(r.get("protocol", [""])) or [""])[0].lower()
            if proto in ("all", "") or (proto in ("tcp", "udp") and not _ports(r)):
                self.details.append(f"전체 허용 규칙: protocol={proto or '-'} ports={sorted(_ports(r))}")
                return CheckResult.FAILED
        return CheckResult.PASSED


class InstanceKeypair(BaseResourceCheck):
    def __init__(self):
        super().__init__(
            name="ZIPPAY: VM은 SSH 키페어로만 접속 (비밀번호 로그인 금지)",
            id="CKV_ZIPPAY_4",
            categories=[CheckCategories.IAM],
            supported_resources=["cloudstack_instance"],
        )

    def scan_resource_conf(self, conf):
        kp = _flat(conf.get("keypair", []))
        return CheckResult.PASSED if kp and kp[0] not in ("", "None") else CheckResult.FAILED


class K8sSharedNetwork(BaseResourceCheck):
    def __init__(self):
        super().__init__(
            name="ZIPPAY: CKS 클러스터는 네트워크를 명시 (빈 값이면 격리망이 생겨 MTU 불일치로 Starting에서 멈춤)",
            id="CKV_ZIPPAY_5",
            categories=[CheckCategories.GENERAL_SECURITY],
            supported_resources=["cloudstack_kubernetes_cluster"],
        )

    def scan_resource_conf(self, conf):
        n = _flat(conf.get("network_id", []))
        return CheckResult.PASSED if n and n[0] not in ("", "None") else CheckResult.FAILED


check1, check2, check3, check4, check5 = (
    PublicIngressOnlyWeb(), DbPortSingleHosts(), EgressExplicitPorts(), InstanceKeypair(), K8sSharedNetwork())
