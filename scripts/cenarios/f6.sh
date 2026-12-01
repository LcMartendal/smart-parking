#!/usr/bin/env bash
# F6 – Broker fora do ar por 30 s, com agendamentos durante a parada.
# Esperado: serviços reconectam sozinhos, outbox drena, nenhuma mensagem perdida.
source "$(dirname "$0")/lib.sh"
titulo "F6: RabbitMQ parado por 30 s"

INICIO=$(date -u +%Y-%m-%dT%H:%M:%SZ)
TOKEN=$(novo_usuario); UID_=$(usuario_id)
JANELA=$(nova_janela)

( for i in $(seq 40); do agendar "$TOKEN" "$JANELA" >> "$TMP/ids"; sleep 1; done ) &
LACO=$!

sleep 5
info "docker compose stop rabbitmq"
docker compose stop rabbitmq > /dev/null 2>&1
sleep 12
PEND=$(sql parking "select count(*) from outbox where publicado_em is null")
info "outbox do parking com pendentes durante a queda: $PEND"
[ "$PEND" -gt 0 ] && ok "eventos acumulados na outbox durante a queda ($PEND)" || falhou "outbox não acumulou"
info "health do parking durante a queda: $(curl -s "$GW/health/parking")"
sleep 18
info "docker compose start rabbitmq (após ~30 s)"
docker compose start rabbitmq > /dev/null 2>&1
aguardar_saudavel 90 rabbitmq
wait $LACO

TOTAL=$(grep -c . "$TMP/ids")
info "agendamentos aceitos (202) durante o teste: $TOTAL"
confere "outbox do parking drenada" "$(aguardar_sql parking "select count(*) from outbox where publicado_em is null" 0 90)" "0"
confere "todos os agendamentos confirmados" \
  "$(aguardar_sql parking "select count(*) from agendamento where usuario_id = '$UID_' and status = 'CONFIRMADO'" "$TOTAL" 120)" "$TOTAL"
confere "uma notificação por confirmação (nenhuma perdida)" \
  "$(aguardar_sql notification "select count(*) from notificacao where usuario_id = '$UID_' and tipo = 'AgendamentoConfirmado'" "$TOTAL" 60)" "$TOTAL"
confere "projeção do parking-control recebeu todas as confirmações" \
  "$(aguardar_sql control "select count(*) from agendamento_projetado where usuario_id = '$UID_' and status = 'CONFIRMADO'" "$TOTAL" 60)" "$TOTAL"

titulo "consumidores de volta em todas as filas"
for f in control.agendamentos notification.agendamentos notification.acessos; do
  # as estatísticas da API de gerenciamento atualizam a cada ~5 s: espera até 30 s
  fim=$((SECONDS + 30))
  until C=$(curl -s -u "$MQ_AUTH" "$MQ/api/queues/%2F/$f" | jqr '.consumers // 0'); [ "$C" -gt 0 ] || [ $SECONDS -ge $fim ]; do sleep 2; done
  [ "$C" -gt 0 ] && ok "$f: $C consumidor(es)" || falhou "$f sem consumidor"
done

titulo "reconexão nos logs (sem reinício manual)"
for s in parking parking-control notification; do
  L=$(docker compose logs --since "$INICIO" "$s" 2>&1 | grep -ciE 'reconect|conectado ao RabbitMQ|broker de volta')
  [ "$L" -gt 0 ] && ok "$s reconectou ($L linhas)" || falhou "$s sem log de reconexão"
  docker compose logs --since "$INICIO" "$s" 2>&1 | grep -iE 'reconect|conectado ao RabbitMQ|broker de volta|perdida' | tail -2 | sed 's/^/      /'
done
resultado
