variable "name" {
  description = "리소스 이름 접두사"
  type        = string
}

variable "region" {
  type = string
}

variable "vpc_cidr" {
  type = string
}

variable "azs" {
  description = "사용할 AZ. 자동 조회하면 목록이 바뀔 때 서브넷이 다시 만들어질 수 있어 직접 적는다"
  type        = list(string)

  validation {
    condition     = length(var.azs) >= 2
    error_message = "ALB·EKS·RDS Multi-AZ에는 AZ가 2개 이상 필요하다."
  }
}

variable "public_cidrs" {
  type = list(string)

  validation {
    condition     = length(var.public_cidrs) == length(var.azs)
    error_message = "서브넷은 층마다 AZ 수만큼 있어야 한다."
  }
}

variable "app_cidrs" {
  type = list(string)

  validation {
    condition     = length(var.app_cidrs) == length(var.azs)
    error_message = "서브넷은 층마다 AZ 수만큼 있어야 한다."
  }
}

variable "db_cidrs" {
  type = list(string)

  validation {
    condition     = length(var.db_cidrs) == length(var.azs)
    error_message = "서브넷은 층마다 AZ 수만큼 있어야 한다."
  }
}

variable "app_port" {
  type    = number
  default = 8080
}

variable "nat_enabled" {
  type = bool
}
