resource "aws_db_subnet_group" "this" {
  name       = "zippay-dev"
  subnet_ids = module.network.db_subnet_ids
}