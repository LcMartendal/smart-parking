resource "aws_s3_bucket" "comprovantes" {
  bucket        = var.bucket_comprovantes
  force_destroy = true
}
