#!/usr/bin/env bash
# F3 – Mensagem duplicada: o mesmo evento (mesmo messageId) publicado 5 vezes pela API do RabbitMQ (A5).
source "$(dirname "$0")/lib.sh"
titulo "F3: mesma mensagem publicada 5 vezes"

MID=$(uuid); CORR=$(uuid); USU=$(uuid); AG=$(uuid)
P=$(jq -cn --arg a "$AG" --arg u "$USU" '{agendamentoId:$a, usuarioId:$u, inicio:"2030-01-01T10:00:00Z", fim:"2030-01-01T11:00:00Z", confirmadoEm:"2030-01-01T09:00:00Z"}')
MSG=$(envelope AgendamentoConfirmado "$MID" "$CORR" "$P")
info "messageId $MID → agendamento.confirmado (consumido pelo notification e pelo parking-control)"
for i in 1 2 3 4 5; do info "publicação $i: $(publicar_raw agendamento.confirmado "$MSG" "$MID")"; done

sleep 5
confere "notification: 1 notificação" "$(sql notification "select count(*) from notificacao where message_id = '$MID'")" "1"
confere "notification: 1 linha em mensagem_processada" "$(sql notification "select count(*) from mensagem_processada where message_id = '$MID'")" "1"
confere "parking-control: 1 linha em mensagem_processada" "$(sql control "select count(*) from mensagem_processada where message_id = '$MID'")" "1"
confere "parking-control: 1 agendamento projetado" "$(sql control "select count(*) from agendamento_projetado where agendamento_id = '$AG'")" "1"
confere "notification: 4 'duplicada, ignorada' no log" \
  "$(docker compose logs notification 2>&1 | grep "messageId=$MID" | grep -c 'duplicada, ignorada')" "4"
confere "parking-control: 4 'duplicada, ignorada' no log" \
  "$(docker compose logs parking-control 2>&1 | grep "messageId=$MID" | grep -c 'duplicada, ignorada')" "4"
resultado
