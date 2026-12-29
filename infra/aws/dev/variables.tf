variable "region" {
  type    = string
  default = "ap-southeast-2"
}

variable "nat_enabled" {
  description = "NAT 게이트웨이 생성 여부. 시간당 요금이 나가므로 앱(EKS)을 띄울 때만 켠다"
  type        = bool
  default     = false
}
