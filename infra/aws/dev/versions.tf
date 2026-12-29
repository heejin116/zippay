terraform {
  required_version = ">= 1.15"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.75"
    }
  }

  # 버킷 이름은 코드에 적지 않고 init할 때 넘긴다:
  #   terraform init -backend-config="bucket=$(terraform -chdir=../bootstrap output -raw state_bucket)"
  backend "s3" {
    key          = "dev/terraform.tfstate"
    region       = "ap-southeast-2" # backend 블록에는 변수를 쓸 수 없다
    encrypt      = true
    use_lockfile = true # 두 곳에서 동시에 apply하지 못하게 S3에 잠금 파일을 만든다
  }
}

provider "aws" {
  region = var.region

  default_tags {
    tags = {
      Project     = "zippay"
      ManagedBy   = "terraform"
      Environment = "dev"
    }
  }
}
