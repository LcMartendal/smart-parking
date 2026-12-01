# D-18: cada unidade é declarada como uma instância EC2 SIMULADA. O MiniStack guarda a instância só
# como registro (não há máquina virtual nem execução do user-data); o contêiner da unidade é executado
# pelo Docker Compose, no perfil da unidade (scripts/deploy-unidade.sh faz o papel do user-data).
# RB-04 (simulado): terraform apply -replace=aws_instance.unidade["parking"] recria o registro.

locals {
  unidades = {
    edge         = { perfil = "edge", portas = [80] }
    parking      = { perfil = "parking", portas = [8080] }
    control      = { perfil = "control", portas = [8080] }
    notification = { perfil = "notification", portas = [3000] }
    rabbitmq     = { perfil = "broker", portas = [5672, 15672] }
  }
}

resource "aws_vpc" "principal" {
  cidr_block = "10.20.0.0/16"
  tags       = { Name = "estacionamento" }
}

resource "aws_subnet" "servicos" {
  vpc_id     = aws_vpc.principal.id
  cidr_block = "10.20.1.0/24"
  tags       = { Name = "estacionamento-servicos" }
}

resource "aws_security_group" "unidade" {
  for_each    = local.unidades
  name        = "estacionamento-${each.key}"
  description = "Unidade ${each.key}"
  vpc_id      = aws_vpc.principal.id

  dynamic "ingress" {
    for_each = each.value.portas
    content {
      from_port   = ingress.value
      to_port     = ingress.value
      protocol    = "tcp"
      cidr_blocks = each.key == "edge" ? ["0.0.0.0/0"] : [aws_vpc.principal.cidr_block]
    }
  }

  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

# Papel das instâncias: ler só os segredos do projeto e escrever só no bucket de fotos
resource "aws_iam_role" "instancia" {
  name = "estacionamento-instancia"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "ec2.amazonaws.com" }
      Action    = "sts:AssumeRole"
    }]
  })
}

resource "aws_iam_role_policy" "instancia" {
  name = "segredos-e-fotos"
  role = aws_iam_role.instancia.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect   = "Allow"
        Action   = ["secretsmanager:GetSecretValue"]
        Resource = [for s in aws_secretsmanager_secret.segredo : s.arn]
      },
      {
        Effect   = "Allow"
        Action   = ["s3:PutObject", "s3:GetObject", "s3:DeleteObject", "s3:ListBucket"]
        Resource = [aws_s3_bucket.comprovantes.arn, "${aws_s3_bucket.comprovantes.arn}/*"]
      }
    ]
  })
}

resource "aws_iam_instance_profile" "instancia" {
  name = "estacionamento-instancia"
  role = aws_iam_role.instancia.name
}

resource "aws_instance" "unidade" {
  for_each               = local.unidades
  ami                    = "ami-0estacionamento" # simulado: o MiniStack não inicia a imagem
  instance_type          = "t3.small"
  subnet_id              = aws_subnet.servicos.id
  vpc_security_group_ids = [aws_security_group.unidade[each.key].id]
  iam_instance_profile   = aws_iam_instance_profile.instancia.name
  # na AWS real, o user-data rodaria o deploy da unidade; no MiniStack ele não é executado
  user_data = "#!/bin/sh\n./scripts/deploy-unidade.sh ${each.key}\n"

  tags = {
    Name    = "ec2-${each.key}"
    unidade = each.key
    perfil  = each.value.perfil
  }
}
