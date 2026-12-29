terraform {
  required_version = ">= 1.15" # S3 backend가 aws login 임시 자격 증명을 지원하는 버전
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.75"
    }
  }
  # 상태 저장소를 만드는 코드라 자기 상태는 로컬에 둔다(*.tfstate는 .gitignore 대상)
}

# 자격 증명은 코드에 없다. `aws login`이 발급한 임시 자격 증명을 쓴다.
provider "aws" {
  region = var.region

  default_tags {
    tags = {
      Project   = "zippay"
      ManagedBy = "terraform"
      Stack     = "bootstrap"
    }
  }
}
