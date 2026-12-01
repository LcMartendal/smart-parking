resource "random_password" "chave" {
  for_each = toset(["jwt-key", "qr-key", "device-key"])
  length   = 48
  special  = false
}

locals {
  segredos = {
    "estacionamento/jwt-key"                  = random_password.chave["jwt-key"].result
    "estacionamento/qr-key"                   = random_password.chave["qr-key"].result
    "estacionamento/device-key"               = random_password.chave["device-key"].result
    "estacionamento/parking-db-password"      = var.parking_db_password
    "estacionamento/control-db-password"      = var.control_db_password
    "estacionamento/notification-db-password" = var.notification_db_password
  }
}

resource "aws_secretsmanager_secret" "segredo" {
  for_each                = nonsensitive(toset(keys(local.segredos)))
  name                    = each.value
  recovery_window_in_days = 0
}

resource "aws_secretsmanager_secret_version" "valor" {
  for_each      = nonsensitive(toset(keys(local.segredos)))
  secret_id     = aws_secretsmanager_secret.segredo[each.value].id
  secret_string = local.segredos[each.value]
}
