#!/usr/bin/env bash
# RB-01 a RB-05 (PRD v5 1/3, seção 8): o que cai volta sozinho.
#   RB-01 (real)     processo morre (SIGKILL)            → restart: unless-stopped
#   RB-02 (real)     processo trava (SIGSTOP), sem morrer → health check falha → autoheal reinicia
#   RB-03 (simulado) reboot do host                       → procedimento manual (ver o fim da saída)
#   RB-04 (simulado) instância EC2 substituída            → terraform -replace + deploy-unidade.sh
#   RB-05 (real)     broker morre                          → volta sozinho e os consumidores reconectam
# Por que não "docker kill": o Docker trata como parada manual e NÃO aplica a política de restart.
# O sinal é mandado de fora do contêiner (--pid=host), como um crash de verdade.
source "$(dirname "$0")/lib.sh"

sinal() { # sinal <serviço> <KILL|STOP>
  local pid
  pid=$(docker inspect -f '{{.State.Pid}}' "$(docker compose ps -q "$1" | head -1)")
  docker run --rm --pid=host alpine:3.20 kill -"$2" "$pid"
}
# início do contêiner: muda tanto no restart da política (RB-01) quanto no restart do autoheal (RB-02),
# que não incrementa o RestartCount
inicio() { docker inspect -f '{{.State.StartedAt}}' "$(docker compose ps -q "$1" | head -1)"; }

titulo "RB-01: processo do parking morre (SIGKILL)"
ANTES=$(inicio parking); T0=$SECONDS
sinal parking KILL
until [ "$(inicio parking)" != "$ANTES" ] || [ $((SECONDS - T0)) -ge 30 ]; do sleep 1; done
confere "Docker religou o contêiner sozinho" "$([ "$(inicio parking)" != "$ANTES" ] && echo sim)" "sim"
info "voltou a rodar em $((SECONDS - T0)) s"
aguardar_saudavel 120 parking && info "saudável em $((SECONDS - T0)) s"

titulo "RB-02: processo do parking-control trava (SIGSTOP), mas não morre"
ANTES=$(inicio parking-control); T0=$SECONDS
sinal parking-control STOP
info "processo congelado; health check falha a cada 10 s; autoheal reinicia quando ficar unhealthy"
until [ "$(inicio parking-control)" != "$ANTES" ] || [ $((SECONDS - T0)) -ge 180 ]; do sleep 2; done
confere "autoheal reiniciou o contêiner travado" "$([ "$(inicio parking-control)" != "$ANTES" ] && echo sim)" "sim"
info "reiniciado em $((SECONDS - T0)) s"
docker compose logs --since 5m autoheal 2>&1 | grep -i "unhealthy\|restart" | tail -2 | sed 's/^/      /'
aguardar_saudavel 180 parking-control && info "saudável em $((SECONDS - T0)) s"

titulo "RB-05: broker morre (SIGKILL) e volta sozinho"
ANTES=$(inicio rabbitmq); T0=$SECONDS
sinal rabbitmq KILL
until [ "$(inicio rabbitmq)" != "$ANTES" ] || [ $((SECONDS - T0)) -ge 30 ]; do sleep 1; done
confere "Docker religou o RabbitMQ" "$([ "$(inicio rabbitmq)" != "$ANTES" ] && echo sim)" "sim"
aguardar_saudavel 300 rabbitmq && info "RabbitMQ saudável em $((SECONDS - T0)) s"
for f in control.agendamentos notification.agendamentos notification.acessos; do
  fim=$((SECONDS + 60))
  until C=$(curl -s -u "$MQ_AUTH" "$MQ/api/queues/%2F/$f" | jqr '.consumers // 0'); [ "${C:-0}" -gt 0 ] || [ $SECONDS -ge $fim ]; do sleep 2; done
  [ "${C:-0}" -gt 0 ] && ok "$f: consumidores reconectaram ($C)" || falhou "$f sem consumidor"
done
TOKEN=$(novo_usuario)
AG=$(agendar "$TOKEN" "$(nova_janela)")
confere "fluxo completo depois da volta (agendamento confirmado)" "$(aguardar_estado "$TOKEN" "$AG" CONFIRMADO 60)" "CONFIRMADO"
confere "nada se perdeu: aviso entregue" \
  "$(aguardar_sql notification "select count(*) from notificacao where agendamento_id = '$AG'" 1 60)" "1"

titulo "RB-04 (simulado): a instância ec2-parking é substituída e a unidade reimplantada"
id_ec2() {
  aws_api ec2 -X POST "$AWS_LOCAL/" -d "Action=DescribeInstances&Version=2016-11-15&Filter.1.Name=tag:Name&Filter.1.Value.1=ec2-parking&Filter.2.Name=instance-state-name&Filter.2.Value.1=running" \
    | grep -o '<instanceId>[^<]*' | head -1 | cut -d'>' -f2
}
ID_ANTES=$(id_ec2)
docker compose run --rm --entrypoint sh infra -c \
  'cd /infra && terraform apply -input=false -auto-approve -no-color -state=/state/terraform.tfstate -replace="aws_instance.unidade[\"parking\"]"' \
  2>&1 | grep -E "replaced|Apply complete" | sed 's/^/      /'
ID_DEPOIS=$(id_ec2)
info "ec2-parking: $ID_ANTES → $ID_DEPOIS"
[ -n "$ID_DEPOIS" ] && [ "$ID_ANTES" != "$ID_DEPOIS" ] && ok "registro da instância recriado" || falhou "instância não foi substituída"
./scripts/deploy-unidade.sh parking 2>&1 | grep -E "OK|FALHOU" | sed 's/^/      /'
confere "parking de volta depois do deploy" "$(saude parking)" "healthy"

titulo "RB-03 (simulado, manual): reboot do host"
info "Docker Desktop: botão Restart (ou feche e abra). Linux: sudo systemctl restart docker."
info "Todos os serviços têm restart: unless-stopped e voltam sozinhos; confira com ./scripts/infra/verificar.sh"
resultado
