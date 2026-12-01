#!/bin/sh
# Executado pelo serviço "infra" do compose. Cria bucket e segredos no MiniStack e encerra.
# O estado fica no volume "tfstate" (recriado do zero com "docker compose down -v").
set -e
cd /infra

echo "aguardando o MiniStack em ${TF_VAR_endpoint}..."
i=0
until wget -q -T 2 -O /dev/null "${TF_VAR_endpoint}/" 2>/dev/null || [ $? -eq 8 ]; do
  i=$((i + 1))
  [ $i -ge 60 ] && { echo "MiniStack não respondeu"; exit 1; }
  sleep 2
done

mkdir -p /plugins
terraform init -input=false -no-color
terraform apply -input=false -auto-approve -no-color -state=/state/terraform.tfstate
terraform output -no-color -state=/state/terraform.tfstate
echo "TERRAFORM APLICADO COM SUCESSO"
