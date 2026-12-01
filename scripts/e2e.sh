#!/usr/bin/env bash
# Fluxo de ponta a ponta (doc 03, seção 6.3), só com curl e jq, pelo gateway.
# Uso: ./scripts/e2e.sh
source "$(dirname "$0")/cenarios/lib.sh"

titulo "E2E: fluxo completo pelo gateway ($GW)"

# 1. cadastro e login
TOKEN=$(novo_usuario)
[ -n "$TOKEN" ] && [ "$TOKEN" != "null" ] && ok "1. cadastro e login" || { falhou "1. cadastro e login"; resultado; }
UID_=$(usuario_id)

# 2. agendamento: 202 + Location
JANELA=$(nova_janela)
curl -s -D "$TMP/cab" -o "$TMP/ag" -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -X POST "$GW/api/agendamentos" --data "{\"inicio\":\"$JANELA\"}" > /dev/null
COD=$(head -1 "$TMP/cab" | awk '{print $2}')
LOC=$(grep -i '^location:' "$TMP/cab" | awk '{print $2}' | tr -d '\r')
AG=$(jqr .id < "$TMP/ag")
confere "2. POST /api/agendamentos responde 202" "$COD" "202"
confere "2. Location aponta para o agendamento" "$LOC" "/api/agendamentos/$AG"

# 3. polling até CONFIRMADO
S=$(aguardar_estado "$TOKEN" "$AG" CONFIRMADO 60)
confere "3. agendamento confirmado" "$S" "CONFIRMADO"

# 4. QR
QR=$(api GET "/api/agendamentos/$AG/qr" "$TOKEN" | jqr .qr)
[ -n "$QR" ] && [ "$QR" != "null" ] && ok "4. QR emitido" || falhou "4. QR emitido (HTTP $(status))"

# a projeção do Parking Control recebe agendamento.confirmado de forma assíncrona
aguardar_sql control "select status from agendamento_projetado where agendamento_id = '$AG'" CONFIRMADO 30 > /dev/null

# 5. entrada na catraca com foto
DK=$(device_key)
FOTO=$(base64 -w0 scripts/exemplo-carro.jpg 2>/dev/null || base64 scripts/exemplo-carro.jpg | tr -d '\n')
jq -cn --arg qr "$QR" --arg foto "$FOTO" '{qr:$qr, foto:$foto}' > "$TMP/entrada.json"
R0=$(curl -s -o /dev/null -w '%{http_code}' -H "X-Device-Key: $DK" -H 'Content-Type: application/json' -X POST "$GW/api/catraca/entrada" --data @"$TMP/entrada.json")
confere "5. QR recusado antes do início da janela (RN-07)" "$R0" "403"

# simula a chegada do horário: move o agendamento para a janela da hora atual e emite o QR de novo
sql parking "insert into janela(inicio, capacidade, ocupadas) values (date_trunc('hour', now()), 50, 0) on conflict do nothing;
  update agendamento set inicio = date_trunc('hour', now()), fim = date_trunc('hour', now()) + interval '1 hour' where id = '$AG'" > /dev/null
QR=$(api GET "/api/agendamentos/$AG/qr" "$TOKEN" | jqr .qr)
jq -cn --arg qr "$QR" --arg foto "$FOTO" '{qr:$qr, foto:$foto}' > "$TMP/entrada.json"
R=$(curl -s -H "X-Device-Key: $DK" -H 'Content-Type: application/json' -X POST "$GW/api/catraca/entrada" --data @"$TMP/entrada.json")
confere "5. catraca abre na entrada" "$(echo "$R" | jqr .abrir)" "true"
confere "5. nota com foto" "$(echo "$R" | jqr .fotoStatus)" "OK"
NOTA=$(echo "$R" | jqr .notaId)
COD=$(curl -s -o "$TMP/foto.jpg" -w '%{http_code}' -H "Authorization: Bearer $TOKEN" "$GW/api/notas/$NOTA/foto")
confere "5. foto da nota baixada do S3" "$COD/$(wc -c < "$TMP/foto.jpg" | tr -d ' ')" "200/$(wc -c < scripts/exemplo-carro.jpg | tr -d ' ')"

R2=$(curl -s -o /dev/null -w '%{http_code}' -H "X-Device-Key: $DK" -H 'Content-Type: application/json' -X POST "$GW/api/catraca/entrada" --data @"$TMP/entrada.json")
confere "5. segunda entrada com o mesmo QR é recusada (sessão aberta)" "$R2" "409"
R3=$(curl -s -o /dev/null -w '%{http_code}' -H "X-Device-Key: errada" -H 'Content-Type: application/json' -X POST "$GW/api/catraca/entrada" --data @"$TMP/entrada.json")
confere "5. chave de dispositivo errada é recusada" "$R3" "401"

# 6. saída
R=$(curl -s -H "X-Device-Key: $DK" -H 'Content-Type: application/json' -X POST "$GW/api/catraca/saida" --data "{\"qr\":\"$QR\"}")
confere "6. catraca abre na saída" "$(echo "$R" | jqr .abrir)" "true"

# CQRS: o operador consulta o modelo de leitura (Parking Control), que junta agendamento + catraca.
# A projeção guarda o horário do evento de confirmação (a janela original).
DIA=$(sql parking "select to_char(('$JANELA'::timestamptz) at time zone 'America/Sao_Paulo', 'YYYY-MM-DD')")
OP=$(login_operador)
L=$(api GET "/api/operador/agendamentos?dia=$DIA" "$OP" | jq -c --arg id "$AG" '.[] | select(.id == $id)')
confere "CQRS: agendamento no modelo de leitura do operador" "$(echo "$L" | jqr .status)" "CONFIRMADO"
confere "CQRS: leitura já traz entrada e saída da catraca" \
  "$(echo "$L" | jqr '(.entradaEm != null) and (.saidaEm != null)')" "true"

# 7. novo agendamento e cancelamento com reembolso (dentro de 30 min → 100%)
AG2=$(agendar "$TOKEN" "$(nova_janela)")
aguardar_estado "$TOKEN" "$AG2" CONFIRMADO 60 > /dev/null
R=$(api POST "/api/agendamentos/$AG2/cancelamento" "$TOKEN")
confere "7. cancelamento aceito (202)" "$(status)" "202"
confere "7. reembolso de 100% dentro da janela de cancelamento" "$(echo "$R" | jqr .percentualReembolso)" "1"
S=$(aguardar_estado "$TOKEN" "$AG2" CANCELADO 60)
confere "7. agendamento cancelado após o estorno" "$S" "CANCELADO"
confere "7. cobrança estornada pelo banco simulado (parking-db)" \
  "$(aguardar_sql parking "select status || ':' || valor_estorno from cobranca where agendamento_id = '$AG2'" "ESTORNADA:10.00" 30)" "ESTORNADA:10.00"
confere "7. pré-autorização desfeita no Parking Control" \
  "$(aguardar_sql control "select status from agendamento_projetado where agendamento_id = '$AG2'" CANCELADO 30)" "CANCELADO"

# 8. cancelamento tardio (mais de 30 min após a confirmação → 50%)
AG3=$(agendar "$TOKEN" "$(nova_janela)")
aguardar_estado "$TOKEN" "$AG3" CONFIRMADO 60 > /dev/null
sql parking "update agendamento set confirmado_em = now() - interval '31 minutes' where id = '$AG3'" > /dev/null
R=$(api POST "/api/agendamentos/$AG3/cancelamento" "$TOKEN")
confere "8. cancelamento tardio aceito (202)" "$(status)" "202"
confere "8. reembolso de 50% fora da janela de cancelamento" "$(echo "$R" | jqr .percentualReembolso)" "0.5"
confere "8. agendamento cancelado após o estorno" "$(aguardar_estado "$TOKEN" "$AG3" CANCELADO 60)" "CANCELADO"
confere "8. metade estornada (parking-db)" \
  "$(aguardar_sql parking "select status || ':' || valor_estorno from cobranca where agendamento_id = '$AG3'" "ESTORNADA:5.00" 30)" "ESTORNADA:5.00"

# notificações
sleep 2
N=$(api GET /api/notificacoes "$TOKEN" | jqr 'length')
info "notificações do usuário: $N"
[ "${N:-0}" -ge 7 ] && ok "notificações recebidas (confirmado x3, entrada, saída, cancelado x2)" || falhou "notificações ($N)"

titulo "estado final nos bancos"
info "parking:      $(sql parking "select status, count(*) from agendamento where usuario_id = '$UID_' group by status" | tr '\n' ' ')"
info "control:      $(sql control "select status, origem from sessao where agendamento_id = '$AG'" | tr '\n' ' ')"
info "cobranças:    $(sql parking "select status, count(*) from cobranca where agendamento_id in ('$AG','$AG2','$AG3') group by status" | tr '\n' ' ')"
info "notification: $(sql notification "select tipo, count(*) from notificacao where usuario_id = '$UID_' group by tipo" | tr '\n' ' ')"

resultado
