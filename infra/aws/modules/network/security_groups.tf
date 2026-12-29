# 인터넷 → ALB(80) → 앱(8080) → DB(5432) 순서로만 연다.
# 출발지를 IP가 아니라 앞 단계의 보안 그룹으로 지정해, 파드·ALB의 IP가 바뀌어도 규칙이 그대로 맞는다.

# VPC를 만들면 생기는 기본 보안 그룹은 규칙을 모두 비워 실수로 써도 통신이 안 되게 한다
resource "aws_default_security_group" "this" {
  vpc_id = aws_vpc.this.id

  tags = { Name = "${var.name}-default-unused" }
}

resource "aws_security_group" "alb" {
  #checkov:skip=CKV2_AWS_5:ALB는 EKS 단계에서 붙인다
  name        = "${var.name}-alb"
  description = "Internet to ALB"
  vpc_id      = aws_vpc.this.id

  tags = { Name = "${var.name}-alb" }
}

resource "aws_security_group" "app" {
  #checkov:skip=CKV2_AWS_5:EKS 노드는 EKS 단계에서 붙인다
  name        = "${var.name}-app"
  description = "ALB to app"
  vpc_id      = aws_vpc.this.id

  tags = { Name = "${var.name}-app" }
}

resource "aws_security_group" "db" {
  #checkov:skip=CKV2_AWS_5:RDS는 다음 단계에서 붙인다
  name        = "${var.name}-db"
  description = "App to PostgreSQL"
  vpc_id      = aws_vpc.this.id

  tags = { Name = "${var.name}-db" }
}

# --- ALB ---

resource "aws_vpc_security_group_ingress_rule" "alb_http" {
  #checkov:skip=CKV_AWS_260:서비스 입구라 인터넷에 연다. 도메인·인증서가 생기면 443을 추가하고 80은 리다이렉트만 한다
  security_group_id = aws_security_group.alb.id
  description       = "HTTP from internet"
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 80
  to_port           = 80
}

resource "aws_vpc_security_group_egress_rule" "alb_to_app" {
  security_group_id            = aws_security_group.alb.id
  description                  = "To app"
  referenced_security_group_id = aws_security_group.app.id
  ip_protocol                  = "tcp"
  from_port                    = var.app_port
  to_port                      = var.app_port
}

# --- 앱 ---

resource "aws_vpc_security_group_ingress_rule" "app_from_alb" {
  security_group_id            = aws_security_group.app.id
  description                  = "From ALB"
  referenced_security_group_id = aws_security_group.alb.id
  ip_protocol                  = "tcp"
  from_port                    = var.app_port
  to_port                      = var.app_port
}

resource "aws_vpc_security_group_egress_rule" "app_to_db" {
  security_group_id            = aws_security_group.app.id
  description                  = "To PostgreSQL"
  referenced_security_group_id = aws_security_group.db.id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
}

# 이미지 다운로드·AWS API용. 상대 IP가 바뀌어 대역으로 좁힐 수 없고 443만 연다
#trivy:ignore:AWS-0104
resource "aws_vpc_security_group_egress_rule" "app_https" {
  security_group_id = aws_security_group.app.id
  description       = "Image pull and AWS APIs"
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
}

# --- DB: 나가는 규칙은 두지 않는다. 앱의 요청에 대한 응답은 자동으로 허용된다(stateful) ---

resource "aws_vpc_security_group_ingress_rule" "db_from_app" {
  security_group_id            = aws_security_group.db.id
  description                  = "From app"
  referenced_security_group_id = aws_security_group.app.id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
}
