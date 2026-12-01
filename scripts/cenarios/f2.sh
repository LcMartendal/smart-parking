#!/usr/bin/env bash
# F2 – Serviço morre no meio: docker kill numa réplica do Notification durante o processamento.
# Com NOTIFICATION_ATRASO_MS=5000 (A2), a transação fica aberta 5 s antes do commit.
source "$(dirname "$0")/lib.sh"
titulo "F2: docker kill numa réplica do notification no meio do lote"

info "recriando o notification (2 réplicas) com NOTIFICATION_ATRASO_MS=5000"
NOTIFICATION_ATRASO_MS=5000 docker compose up -d --no-deps notification > /dev/null 2>&1
aguardar_saudavel 120 notification

USU=$(uuid); CORR=$(uuid); N=10
info "publicando $N eventos AgendamentoConfirmado (usuário $USU, correlationId $CORR)"
for i in $(seq $N); do
  P=$(jq -cn --arg a "$(uuid)" --arg u "$USU" '{agendamentoId:$a, usuarioId:$u, inicio:"2030-01-01T10:00:00Z", fim:"2030-01-01T11:00:00Z", confirmadoEm:"2030-01-01T09:00:00Z"}')
  MID=$(uuid)
  publicar_raw agendamento.confirmado "$(envelope AgendamentoConfirmado "$MID" "$CORR" "$P")" "$MID" > /dev/null
done

sleep 2
ALVO=""
for c in $(docker compose ps -q notification); do
  if docker logs "$c" 2>&1 | grep "correlationId=$CORR" | grep -q 'msg="recebida"'; then ALVO=$c; break; fi
done
if [ -z "$ALVO" ]; then falhou "nenhuma réplica logou o recebimento"; resultado; fi
NOME=$(docker inspect -f '{{.Name}}' "$ALVO" | tr -d '/')
RECEBIDAS=$(docker logs "$ALVO" 2>&1 | grep "correlationId=$CORR" | grep -c 'msg="recebida"')
info "docker kill em $NOME, que recebeu $RECEBIDAS mensagens e ainda não fez commit"
docker kill "$ALVO" > /dev/null
info "linhas gravadas logo após o kill: $(sql notification "select count(*) from notificacao where usuario_id = '$USU'")"

confere "após a reentrega, exatamente $N notificações" \
  "$(aguardar_sql notification "select count(*) from notificacao where usuario_id = '$USU'" "$N" 60)" "$N"
sleep 6
confere "nenhuma duplicada (messageIds distintos)" \
  "$(sql notification "select count(*) - count(distinct message_id) from notificacao where usuario_id = '$USU'")" "0"
confere "total ainda $N depois de estabilizar" "$(sql notification "select count(*) from notificacao where usuario_id = '$USU'")" "$N"
info "por réplica: $(sql notification "select replica || '=' || count(*) from notificacao where usuario_id = '$USU' group by replica" | tr '\n' ' ')"

info "restaurando o notification (NOTIFICATION_ATRASO_MS do .env)"
docker compose up -d --no-deps notification > /dev/null 2>&1
aguardar_saudavel 120 notification
resultado
