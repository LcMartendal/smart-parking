output "bucket" {
  value = aws_s3_bucket.comprovantes.bucket
}

# Só os nomes. Os valores nunca são exibidos.
output "segredos" {
  value = sort([for s in aws_secretsmanager_secret.segredo : s.name])
}

output "lambda" {
  value = aws_lambda_function.limpeza.function_name
}

output "regra_eventbridge" {
  value = aws_cloudwatch_event_rule.limpeza_diaria.name
}

output "instancias_ec2_simuladas" {
  value = { for k, i in aws_instance.unidade : k => i.id }
}
