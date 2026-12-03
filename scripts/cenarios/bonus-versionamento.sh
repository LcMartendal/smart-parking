#!/usr/bin/env bash

source "$(dirname "$0")/lib.sh"
titulo "Bônus: AgendamentoConfirmado v1 e v2 convivendo"

DLQ_N=$(mensagens_na_fila notification.agendamentos.dlq); DLQ_C=$(mensagens_na_fila control.agendamentos.dlq)

TOKEN=$(novo_usuario); USU=$(usuario_id)
AG=$(agendar "$TOKEN" "$(nova_janela)")
confere "agendamento real confirmado" "$(aguardar_estado "$TOKEN" "$AG" CONFIRMADO 60)" "CONFIRMADO"
confere "Parking publicou a versão 2" \
  "$(sql parking "select envelope->>'version' || ':' || (envelope->'payload' ? 'valor') from outbox where tipo = 'AgendamentoConfirmado' and envelope->'payload'->>'agendamentoId' = '$AG'")" "2:true"

AG1=$(uuid); M1=$(uuid)
info "publicando v1 para $AG1: $(publicar_raw agendamento.confirmado "$(envelope AgendamentoConfirmado "$M1" "$(uuid)" \
  "{\"agendamentoId\":\"$AG1\",\"usuarioId\":\"$USU\",\"inicio\":\"2030-01-01T10:00:00Z\",\"fim\":\"2030-01-01T11:00:00Z\",\"confirmadoEm\":\"2030-01-01T09:00:00Z\"}")" "$M1")"

confere "Parking Control (só conhece v1) projetou o v2" \
  "$(aguardar_sql control "select status from agendamento_projetado where agendamento_id = '$AG'" CONFIRMADO 30)" "CONFIRMADO"
confere "Parking Control projetou o v1" \
  "$(aguardar_sql control "select status from agendamento_projetado where agendamento_id = '$AG1'" CONFIRMADO 30)" "CONFIRMADO"
confere "Notification tratou o v2 (mostra o valor)" \
  "$(aguardar_sql notification "select (mensagem like '%R\$ 10,00%')::text from notificacao where agendamento_id = '$AG'" true 30)" "true"
confere "Notification tratou o v1 (sem valor)" \
  "$(aguardar_sql notification "select (mensagem not like '%R\$%')::text from notificacao where agendamento_id = '$AG1'" true 30)" "true"
info "texto v2: $(sql notification "select mensagem from notificacao where agendamento_id = '$AG'")"
info "texto v1: $(sql notification "select mensagem from notificacao where agendamento_id = '$AG1'")"

sleep 6
confere "nada foi para a DLQ do notification" "$(mensagens_na_fila notification.agendamentos.dlq)" "$DLQ_N"
confere "nada foi para a DLQ do parking-control" "$(mensagens_na_fila control.agendamentos.dlq)" "$DLQ_C"
resultado
