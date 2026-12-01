variable "endpoint" {
  type    = string
  default = "http://ministack:4566"
}

variable "region" {
  type    = string
  default = "sa-east-1"
}

variable "access_key" {
  type    = string
  default = "test"
}

variable "secret_key" {
  type      = string
  default   = "test"
  sensitive = true
}

variable "bucket_comprovantes" {
  type    = string
  default = "estacionamento-comprovantes"
}

# Senhas dos bancos: vêm do .env (TF_VAR_*), o mesmo valor usado pelos contêineres Postgres.
variable "parking_db_password" {
  type      = string
  sensitive = true
}

variable "control_db_password" {
  type      = string
  sensitive = true
}


variable "notification_db_password" {
  type      = string
  sensitive = true
}

# RN-18: a Lambda apaga fotos mais antigas que isto
variable "retencao_fotos_dias" {
  type    = number
  default = 90
}
