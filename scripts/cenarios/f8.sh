#!/usr/bin/env bash
# F8 – Escala horizontal: 3 réplicas do Notification, rajada de 30 agendamentos.
source "$(dirname "$0")/lib.sh"
titulo "F8: notification com 3 réplicas"

docker compose up -d --no-deps --scale notification=3 notification > /dev/null 2>&1
aguardar_saudavel 120 notification
info "réplicas: $(docker compose ps -q notification | wc -l | tr -d ' ')"

TOKEN=$(novo_usuario); UID_=$(usuario_id)
JANELA=$(nova_janela)
seq 30 | xargs -P 30 -I{} curl -s -o /dev/null -w '%{http_code}\n' \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -X POST "$GW/api/agendamentos" --data "{\"inicio\":\"$JANELA\"}" > "$TMP/codigos"
confere "30 agendamentos aceitos" "$(grep -c '^202$' "$TMP/codigos")" "30"

confere "30 notificações de confirmação" \
  "$(aguardar_sql notification "select count(*) from notificacao where usuario_id = '$UID_' and tipo = 'AgendamentoConfirmado'" 30 90)" "30"
confere "sem duplicidade" "$(sql notification "select count(*) - count(distinct message_id) from notificacao where usuario_id = '$UID_'")" "0"
DIST=$(sql notification "select replica || '=' || count(*) from notificacao where usuario_id = '$UID_' group by replica order by 1")
info "carga por réplica: $(echo "$DIST" | tr '\n' ' ')"
confere "réplicas que processaram" "$(echo "$DIST" | grep -c .)" "3"

titulo "logs por réplica"
for c in $(docker compose ps -q notification); do
  n=$(docker logs "$c" 2>&1 | grep -c "AVISO enviado ao usuário $UID_")
  info "$(docker inspect -f '{{.Config.Hostname}}' "$c"): $n avisos"
done

info "voltando para 2 réplicas"
docker compose up -d --no-deps --scale notification=2 notification > /dev/null 2>&1
resultado
