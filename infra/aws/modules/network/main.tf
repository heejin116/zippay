# 3계층 네트워크: 퍼블릭(ALB·NAT) → 앱(EKS) → DB(RDS)
# "길이 있는가"는 이 파일(라우팅), "누가 지나갈 수 있는가"는 security_groups.tf가 정한다.

# VPC 흐름 로그는 감사 로그 단계에서 추가 예정
#trivy:ignore:AWS-0178
resource "aws_vpc" "this" {
  #checkov:skip=CKV2_AWS_11:VPC Flow Logs는 감사 로그 단계(1/9~1/12)에서 추가한다
  cidr_block           = var.vpc_cidr
  enable_dns_support   = true
  enable_dns_hostnames = true # RDS·EKS 엔드포인트를 이름으로 찾으려면 필요하다

  tags = { Name = var.name }
}

resource "aws_internet_gateway" "this" {
  vpc_id = aws_vpc.this.id

  tags = { Name = var.name }
}

# --- 서브넷 ---

resource "aws_subnet" "public" {
  count = length(var.azs)

  vpc_id                  = aws_vpc.this.id
  availability_zone       = var.azs[count.index]
  cidr_block              = var.public_cidrs[count.index]
  map_public_ip_on_launch = false # ALB·NAT는 공인 IP를 따로 받는다. 실수로 띄운 서버가 노출되지 않게 끈다

  tags = {
    Name                     = "${var.name}-public-${var.azs[count.index]}"
    "kubernetes.io/role/elb" = "1" # AWS Load Balancer Controller가 ALB를 놓을 서브넷을 찾는 표시
  }
}

resource "aws_subnet" "app" {
  count = length(var.azs)

  vpc_id            = aws_vpc.this.id
  availability_zone = var.azs[count.index]
  cidr_block        = var.app_cidrs[count.index]

  tags = {
    Name                              = "${var.name}-app-${var.azs[count.index]}"
    "kubernetes.io/role/internal-elb" = "1"
  }
}

resource "aws_subnet" "db" {
  count = length(var.azs)

  vpc_id            = aws_vpc.this.id
  availability_zone = var.azs[count.index]
  cidr_block        = var.db_cidrs[count.index]

  tags = { Name = "${var.name}-db-${var.azs[count.index]}" }
}

# --- NAT: 비용 때문에 1개. 첫 번째 AZ가 멈추면 다른 AZ의 앱도 밖으로 나가지 못한다 ---

resource "aws_eip" "nat" {
  #checkov:skip=CKV2_AWS_19:EC2가 아니라 NAT 게이트웨이에 붙이는 주소다
  count = var.nat_enabled ? 1 : 0

  domain = "vpc"

  tags = { Name = "${var.name}-nat" }
}

resource "aws_nat_gateway" "this" {
  count = var.nat_enabled ? 1 : 0

  allocation_id = aws_eip.nat[0].id
  subnet_id     = aws_subnet.public[0].id

  tags = { Name = var.name }

  depends_on = [aws_internet_gateway.this]
}

# --- 라우팅: 층마다 길이 다르다. VPC 안쪽(local) 경로는 자동으로 들어간다 ---

# 퍼블릭: 인터넷과 양방향
resource "aws_route_table" "public" {
  vpc_id = aws_vpc.this.id

  tags = { Name = "${var.name}-public" }
}

resource "aws_route" "public_internet" {
  route_table_id         = aws_route_table.public.id
  destination_cidr_block = "0.0.0.0/0"
  gateway_id             = aws_internet_gateway.this.id
}

resource "aws_route_table_association" "public" {
  count = length(var.azs)

  subnet_id      = aws_subnet.public[count.index].id
  route_table_id = aws_route_table.public.id
}

# 앱: NAT를 거쳐 나가기만
resource "aws_route_table" "app" {
  vpc_id = aws_vpc.this.id

  tags = { Name = "${var.name}-app" }
}

resource "aws_route" "app_nat" {
  count = var.nat_enabled ? 1 : 0

  route_table_id         = aws_route_table.app.id
  destination_cidr_block = "0.0.0.0/0"
  nat_gateway_id         = aws_nat_gateway.this[0].id
}

resource "aws_route_table_association" "app" {
  count = length(var.azs)

  subnet_id      = aws_subnet.app[count.index].id
  route_table_id = aws_route_table.app.id
}

# DB: 경로를 추가하지 않는다. 보안 그룹을 잘못 열어도 인터넷으로 나갈 길이 없다
resource "aws_route_table" "db" {
  vpc_id = aws_vpc.this.id

  tags = { Name = "${var.name}-db" }
}

resource "aws_route_table_association" "db" {
  count = length(var.azs)

  subnet_id      = aws_subnet.db[count.index].id
  route_table_id = aws_route_table.db.id
}

# ECR 이미지 레이어는 S3에서 받는다. 무료인 게이트웨이 엔드포인트로 보내 NAT 처리 요금을 줄인다
resource "aws_vpc_endpoint" "s3" {
  vpc_id            = aws_vpc.this.id
  service_name      = "com.amazonaws.${var.region}.s3"
  vpc_endpoint_type = "Gateway"
  route_table_ids   = [aws_route_table.app.id]

  tags = { Name = "${var.name}-s3" }
}
