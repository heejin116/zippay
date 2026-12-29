# Terraform 상태 저장소. dev 환경은 작업이 끝날 때마다 destroy하지만 이 버킷은 계속 남긴다.
resource "aws_s3_bucket" "state" {
  #checkov:skip=CKV_AWS_18:버킷 접근 로그는 감사 로그 단계(CloudTrail)에서 함께 다룬다
  #checkov:skip=CKV_AWS_144:계정이 단일 리전만 허용해 리전 간 복제를 쓸 수 없다
  #checkov:skip=CKV_AWS_145:SSE-S3로 암호화한다. 혼자 쓰는 상태 파일에 KMS 키 비용을 더하지 않는다
  #checkov:skip=CKV2_AWS_62:상태 파일 변경 알림은 필요 없다
  bucket_prefix = "zippay-tfstate-" # 뒤에 임의 문자열이 붙는다. 계정 번호를 이름에 넣지 않기 위해

  lifecycle {
    prevent_destroy = true
  }
}

# 상태가 깨지거나 잘못 덮어써도 이전 버전으로 되돌린다
resource "aws_s3_bucket_versioning" "state" {
  bucket = aws_s3_bucket.state.id

  versioning_configuration {
    status = "Enabled"
  }
}

# S3 관리 키(AES256)로 이미 암호화됨. 혼자 쓰는 상태 버킷이라 KMS 키 비용은 추가하지 않음
#trivy:ignore:AWS-0132
resource "aws_s3_bucket_server_side_encryption_configuration" "state" {
  bucket = aws_s3_bucket.state.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

# 상태 파일에는 DB 비밀번호 같은 값이 평문으로 들어갈 수 있어 공개 경로를 모두 막는다
resource "aws_s3_bucket_public_access_block" "state" {
  bucket = aws_s3_bucket.state.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

data "aws_iam_policy_document" "tls_only" {
  statement {
    sid       = "DenyInsecureTransport"
    effect    = "Deny"
    actions   = ["s3:*"]
    resources = [aws_s3_bucket.state.arn, "${aws_s3_bucket.state.arn}/*"]

    principals {
      type        = "*"
      identifiers = ["*"]
    }

    condition {
      test     = "Bool"
      variable = "aws:SecureTransport"
      values   = ["false"]
    }
  }
}

resource "aws_s3_bucket_policy" "tls_only" {
  bucket = aws_s3_bucket.state.id
  policy = data.aws_iam_policy_document.tls_only.json

  depends_on = [aws_s3_bucket_public_access_block.state]
}

resource "aws_s3_bucket_lifecycle_configuration" "state" {
  bucket = aws_s3_bucket.state.id

  rule {
    id     = "expire-old-versions"
    status = "Enabled"

    filter {}

    noncurrent_version_expiration {
      noncurrent_days = 90
    }

    abort_incomplete_multipart_upload {
      days_after_initiation = 7
    }
  }

  depends_on = [aws_s3_bucket_versioning.state]
}
