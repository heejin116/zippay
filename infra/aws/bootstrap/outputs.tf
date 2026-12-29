output "state_bucket" {
  description = "dev 환경의 terraform init -backend-config에 넘길 버킷 이름"
  value       = aws_s3_bucket.state.id
}
