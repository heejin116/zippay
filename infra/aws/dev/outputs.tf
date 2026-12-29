output "vpc_id" {
  value = module.network.vpc_id
}

output "azs" {
  value = module.network.azs
}

output "subnet_ids" {
  value = {
    public = module.network.public_subnet_ids
    app    = module.network.app_subnet_ids
    db     = module.network.db_subnet_ids
  }
}

output "security_group_ids" {
  value = module.network.security_group_ids
}
