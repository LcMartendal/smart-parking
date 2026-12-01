#!/usr/bin/env bash

source "$(dirname "$0")/lib.sh"

titulo "Bônus CQRS: escrita e leitura em modelos separados"
TOKEN=$(novo_usuario)
ADMIN=$(login_admin)
JANELA=$(nova_janela)
DIA=$(TZ=America/Sao_Paulo date -d "$JANELA" +%Y-%m-%d)
ID=$(agendar "$TOKEN" "$JANELA")
confere "agendamento criado (escrita no parking)" "${ID:+sim}" "sim"
aguardar_estado "$TOKEN" "$ID" CONFIRMADO 60 > /dev/null
info "escrita: parking → parking-db (agendamento) | leitura: parking-control → control-db (agendamento_projetado)"
confere "projeção no control-db já tem o agendamento" \
  "$(sql control "select count(*) from agendamento_projetado where agendamento_id='$ID'")" "1"

api GET "/api/operador/agendamentos?dia=$DIA" "$ADMIN" > /dev/null
confere "consulta do operador responde 200 (com o parking no ar)" "$(status)" "200"
confere "consulta do operador traz o agendamento" \
  "$(api GET "/api/operador/agendamentos?dia=$DIA" "$ADMIN" | grep -c "$ID")" "1"

docker compose stop parking > /dev/null 2>&1
info "parking parado: só o lado de escrita está fora do ar"
api POST /api/agendamentos "$TOKEN" "{\"inicio\":\"$(nova_janela)\"}" > /dev/null
confere "escrita recusada com o parking parado" "$([ "$(status)" = "202" ] && echo aceita || echo recusada)" "recusada"
api GET "/api/operador/agendamentos?dia=$DIA" "$ADMIN" > /dev/null
confere "leitura continua respondendo com o parking parado" "$(status)" "200"
confere "leitura continua trazendo o agendamento" \
  "$(api GET "/api/operador/agendamentos?dia=$DIA" "$ADMIN" | grep -c "$ID")" "1"

docker compose up -d --no-deps parking > /dev/null 2>&1
aguardar_saudavel 180 parking > /dev/null 2>&1
ID2=$(agendar "$TOKEN" "$(nova_janela)")
confere "escrita volta a funcionar depois do parking religado" "${ID2:+sim}" "sim"
resultado
