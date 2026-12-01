terraform {
  required_version = ">= 1.9"
  required_providers {
    aws     = { source = "hashicorp/aws", version = "~> 5.0" }
    random  = { source = "hashicorp/random", version = "~> 3.6" }
    archive = { source = "hashicorp/archive", version = "~> 2.4" }
  }
}

# Todos os endpoints apontam para o MiniStack. O mesmo código roda na AWS real
# trocando apenas endpoint e credenciais (variáveis).
provider "aws" {
  region                      = var.region
  access_key                  = var.access_key
  secret_key                  = var.secret_key
  s3_use_path_style           = true
  skip_credentials_validation = true
  skip_metadata_api_check     = true
  skip_requesting_account_id  = true

  endpoints {
    s3             = var.endpoint
    lambda         = var.endpoint
    iam            = var.endpoint
    events         = var.endpoint
    ec2            = var.endpoint
    secretsmanager = var.endpoint
    sts            = var.endpoint
  }
}
