resource "aws_db_subnet_group" "this" {
  name       = "zippay-dev"
  subnet_ids = module.network.db_subnet_ids
}

# 백업 1일: 시험용 DB. IAM 인증·삭제 방지를 끈 이유는 아래 checkov 주석 참고
#trivy:ignore:AWS-0077
#trivy:ignore:AWS-0176
#trivy:ignore:AWS-0177
resource "aws_db_instance" "this" {
  #checkov:skip=CKV_AWS_293:작업이 끝날 때마다 destroy하는 환경이라 삭제 방지를 끈다. 운영이면 켠다
  #checkov:skip=CKV_AWS_161:앱은 Secrets Manager의 비밀번호로 접속한다. IAM 인증은 쓰지 않는다
  #checkov:skip=CKV_AWS_118:기본 CloudWatch 지표로 시작한다. OS 상세 지표는 필요할 때 추가한다
  #checkov:skip=CKV_AWS_353:쿼리 성능 분석은 락 장애 분석 단계(1/20~)에서 검토한다
  #checkov:skip=CKV2_AWS_30:쿼리 로그는 락 장애 분석 단계(1/20~)에서 락 대기 로그와 함께 설정한다
  identifier                      = "zippay-dev"
  engine                          = "postgres"
  engine_version                  = "16"
  instance_class                  = "db.t4g.micro"
  allocated_storage               = 20
  storage_type                    = "gp3"
  storage_encrypted               = true
  multi_az                        = true
  db_name                         = "zippay"
  username                        = "zippay"
  manage_master_user_password     = true
  db_subnet_group_name            = aws_db_subnet_group.this.name
  vpc_security_group_ids          = [module.network.security_group_ids.db]
  backup_retention_period         = 1
  skip_final_snapshot             = true
  enabled_cloudwatch_logs_exports = ["postgresql"]
  auto_minor_version_upgrade      = true
  copy_tags_to_snapshot           = true
}