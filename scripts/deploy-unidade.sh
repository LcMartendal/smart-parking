#!/usr/bin/env bash
# Sobe uma unidade (= instância EC2 simulada, D-18). Faz o papel do user-data de uma instância real,
# que o MiniStack não executa:
#   1. confere a instância no MiniStack e os segredos no Secrets Manager;
#   2. constrói as imagens da unidade;
#   3. sobe os contêineres da unidade (docker compose, perfil da unidade);
#   4. espera o health check de cada contêiner.
# Uso: ./scripts/deploy-unidade.sh <edge|parking|control|notification|rabbitmq>
# RB-04 (recriação simulada de instância):
#   docker compose run --rm --entrypoint terraform infra -chdir=/infra apply -auto-approve \
#     -state=/state/terraform.tfstate -replace='aws_instance.unidade["parking"]'
#   ./scripts/deploy-unidade.sh parking
source "$(dirname "$0")/cenarios/lib.sh"

UNIDADE=${1:-}
case "$UNIDADE" in
  edge)         SERVICOS="gateway" ;;
  parking)      SERVICOS="parking-db parking" ;;
  control)      SERVICOS="control-db parking-control" ;;
  notification) SERVICOS="notification-db notification" ;;
  rabbitmq)     SERVICOS="rabbitmq" ;;
  *) echo "uso: $0 <edge|parking|control|notification|rabbitmq>"; exit 2 ;;
esac
titulo "deploy da unidade $UNIDADE (ec2-$UNIDADE): $SERVICOS"

X=$(aws_api ec2 -X POST "$AWS_LOCAL/" -d "Action=DescribeInstances&Version=2016-11-15&Filter.1.Name=tag:Name&Filter.1.Value.1=ec2-$UNIDADE&Filter.2.Name=instance-state-name&Filter.2.Value.1=running")
ID=$(echo "$X" | grep -o '<instanceId>[^<]*' | head -1 | cut -d'>' -f2)
[ -n "$ID" ] && ok "instância simulada ec2-$UNIDADE: $ID" || falhou "instância ec2-$UNIDADE não encontrada no MiniStack (rode o terraform)"
[ -n "$(segredo estacionamento/jwt-key)" ] && ok "segredos disponíveis no Secrets Manager" || falhou "segredos indisponíveis"

info "construindo imagens"
docker compose build $SERVICOS > "$TMP/build.log" 2>&1 || { tail -20 "$TMP/build.log"; falhou "build"; resultado; }
info "subindo $SERVICOS"
docker compose up -d --no-deps $SERVICOS > /dev/null 2>&1
for s in $SERVICOS; do
  [ "$s" = "rabbitmq" ] && limite=300 || limite=180
  aguardar_saudavel "$limite" "$s" > /dev/null && ok "$s saudável"
done
resultado
