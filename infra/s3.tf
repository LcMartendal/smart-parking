# Fotos da frente do carro e notas. Sem regra de expiração (RN-09):
# a limpeza é feita pela aplicação (RF-14).
resource "aws_s3_bucket" "comprovantes" {
  bucket        = var.bucket_comprovantes
  force_destroy = true
}
