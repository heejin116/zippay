output "lb_public_ip" {
  value = cloudstack_ipaddress.lb.ip_address
}

output "db_public_ip" {
  value = cloudstack_ipaddress.db.ip_address
}

output "db_ssh_port" {
  value = var.db_ssh_port
}

output "db_ssh_ports" {
  description = "DB별 SSH 포트포워딩 공개 포트(db01, db02 순)"
  value       = local.db_ssh_ports
}

output "db_ports" {
  description = "DB별 PostgreSQL 포트포워딩 공개 포트(db01, db02 순)"
  value       = local.db_ports
}
