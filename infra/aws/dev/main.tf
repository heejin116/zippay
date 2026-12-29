module "network" {
  source = "../modules/network"

  name        = "zippay-dev"
  region      = var.region
  vpc_cidr    = "10.20.0.0/16"
  nat_enabled = var.nat_enabled

  # 아래 대역은 AZ 순서대로 하나씩 배치된다
  azs          = ["${var.region}a", "${var.region}b"]
  public_cidrs = ["10.20.0.0/24", "10.20.1.0/24"]
  app_cidrs    = ["10.20.16.0/20", "10.20.32.0/20"] # EKS는 파드도 VPC IP를 써서 크게 잡는다
  db_cidrs     = ["10.20.48.0/24", "10.20.49.0/24"]
}
