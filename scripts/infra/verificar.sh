#!/usr/bin/env bash
# Verifica a infraestrutura do PRD v5: Terraform, S3, 6 segredos, Lambda, EventBridge, IAM, EC2 simuladas,
# filas com DLQ, bancos (um por serviço), serviços saudáveis, rótulos ec2 e autoheal.
# Uso: ./scripts/infra/verificar.sh
source "$(dirname "$0")/../cenarios/lib.sh"

titulo "Terraform (serviço infra)"
if docker compose logs infra 2>/dev/null | grep -q "TERRAFORM APLICADO COM SUCESSO"; then
  ok "terraform apply concluído"
else
  falhou "terraform apply não encontrado nos logs do infra"
fi

titulo "MiniStack: S3 e Secrets Manager"
confere "bucket $BUCKET_COMPROVANTES existe" \
  "$(aws_api s3 -o /dev/null -w '%{http_code}' -I "$AWS_LOCAL/$BUCKET_COMPROVANTES")" "200"
NOMES=$(aws_json secretsmanager secretsmanager.ListSecrets '{"MaxResults":100}' \
  | jqr '.SecretList[].Name | select(startswith("estacionamento/"))' | sort)
COM_VALOR=0
for n in $NOMES; do [ -n "$(segredo "$n")" ] && COM_VALOR=$((COM_VALOR + 1)); info "segredo $n"; done
confere "segredos com valor (jwt, qr, dispositivo e 3 senhas de banco)" "$COM_VALOR" "6"

titulo "MiniStack: Lambda, EventBridge e IAM"
L=$(aws_api lambda "$AWS_LOCAL/2015-03-31/functions/estacionamento-limpeza-fotos")
confere "Lambda estacionamento-limpeza-fotos (runtime)" "$(echo "$L" | jqr '.Configuration.Runtime')" "python3.13"
R=$(aws_json events AWSEvents.DescribeRule '{"Name":"estacionamento-limpeza-diaria"}')
confere "regra do EventBridge (agenda)" "$(echo "$R" | jqr '.ScheduleExpression')" "cron(0 6 * * ? *)"
T=$(aws_json events AWSEvents.ListTargetsByRule '{"Rule":"estacionamento-limpeza-diaria"}')
confere "alvo da regra é a Lambda" "$(echo "$T" | jqr '.Targets[0].Arn | endswith(":function:estacionamento-limpeza-fotos")')" "true"
for papel in estacionamento-limpeza-fotos estacionamento-instancia; do
  C=$(aws_api iam -X POST "$AWS_LOCAL/" -d "Action=GetRole&RoleName=$papel&Version=2010-05-08" | grep -c "<RoleName>$papel</RoleName>")
  confere "papel IAM $papel" "$C" "1"
done

titulo "MiniStack: EC2 simuladas (uma instância por unidade, D-18)"
X=$(aws_api ec2 -X POST "$AWS_LOCAL/" -d "Action=DescribeInstances&Version=2016-11-15&Filter.1.Name=tag:Name&Filter.1.Value.1=ec2-*&Filter.2.Name=instance-state-name&Filter.2.Value.1=running")
for u in edge parking control notification rabbitmq; do
  confere "instância ec2-$u" "$(echo "$X" | grep -c "<value>ec2-$u</value>")" "1"
done

titulo "RabbitMQ: topologia carregada de definitions.json"
for f in control.agendamentos notification.agendamentos notification.acessos; do
  J=$(curl -s -u "$MQ_AUTH" "$MQ/api/queues/%2F/$f")
  T=$(echo "$J" | jqr '.arguments["x-queue-type"] + "/" + (.arguments["x-delivery-limit"]|tostring) + "/" + .arguments["x-dead-letter-exchange"]')
  confere "fila $f (tipo/limite/dlx)" "$T" "quorum/3/estacionamento.dlx"
  D=$(curl -s -u "$MQ_AUTH" "$MQ/api/queues/%2F/$f.dlq" | jqr '.arguments["x-queue-type"]')
  confere "dlq $f.dlq" "$D" "quorum"
done
B=$(curl -s -u "$MQ_AUTH" "$MQ/api/exchanges/%2F/estacionamento/bindings/source" | jqr '[.[] | .destination + " " + .routing_key] | sort | join(", ")')
info "bindings: $B"
confere "agendamento.* tem dois interessados (control e notification)" \
  "$(curl -s -u "$MQ_AUTH" "$MQ/api/exchanges/%2F/estacionamento/bindings/source" | jqr '[.[] | select(.routing_key | startswith("agendamento.")) | .destination] | unique | length')" "2"

titulo "Bancos (um por serviço)"
for b in parking control notification; do
  confere "$b-db responde" "$(sql "$b" 'select 1')" "1"
done

titulo "Serviços, unidades e reinício automático"
# Espera os healthchecks: logo após a subida (ou depois de um restart) o Java leva alguns segundos
# no estado "starting". O verificar só conta como falha se não ficar "healthy" dentro do prazo.
ESPERA_S=${VERIFICAR_ESPERA_S:-180}
for s in parking parking-control notification gateway; do
  fim=$((SECONDS + ESPERA_S))
  until [ "$(saude "$s")" = "healthy" ] || [ "$SECONDS" -ge "$fim" ]; do sleep 2; done
  confere "$s saudável" "$(saude "$s")" "healthy"
  [ "$(saude "$s")" = "healthy" ] || info "veja o motivo com: docker compose logs --tail 40 $s"
done
info "notification: $(docker compose ps -q notification | wc -l | tr -d ' ') réplicas"
for s in rabbitmq parking parking-control notification gateway; do
  id=$(docker compose ps -q "$s" | head -1)
  info "$s → ec2=$(docker inspect -f '{{index .Config.Labels "ec2"}}' "$id") restart=$(docker inspect -f '{{.HostConfig.RestartPolicy.Name}}' "$id")"
done
confere "autoheal rodando (RB-02)" "$(docker inspect -f '{{.State.Status}}' "$(docker compose ps -q autoheal)" 2>/dev/null)" "running"

resultado
