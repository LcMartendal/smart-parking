#!/usr/bin/env bash

source "$(dirname "$0")/lib.sh"

titulo "Bônus OpenTelemetry: uma operação atravessa os serviços"
TOKEN=$(novo_usuario)
JANELA=$(nova_janela)
HDR="$TMP/cabecalhos"
curl -s -D "$HDR" -o /dev/null -X POST "$GW/api/agendamentos" \
     -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' --data "{\"inicio\":\"$JANELA\"}"
CODIGO=$(head -1 "$HDR" | awk '{print $2}')
TID=$(tr -d '\r' < "$HDR" | awk -F': ' 'tolower($1)=="x-trace-id"{print $2}')
confere "agendamento aceito (202)" "$CODIGO" "202"
confere "resposta traz o trace_id (X-Trace-Id)" "$([ -n "$TID" ] && echo sim || echo nao)" "sim"
info "trace_id: ${TID:-nenhum}"

aguardar_sql parking "select status from cobranca where traceparent like '%$TID%'" APROVADA 60 > /dev/null
confere "cobrança do trace foi aprovada pelo worker" \
  "$(sql parking "select status from cobranca where traceparent like '%$TID%'")" "APROVADA"

JAEGER="http://localhost:16686"
SERVICOS=""
fim=$((SECONDS + 90))
while [ "$SECONDS" -lt "$fim" ]; do
  SERVICOS=$(curl -s "$JAEGER/api/traces/$TID" | jq -r '[.data[0].processes[]?.serviceName] | unique | join(",")' 2>/dev/null)
  echo "$SERVICOS" | tr ',' '\n' | grep -qx notification && break
  sleep 3
done
for s in parking parking-control notification; do
  confere "trace tem spans de $s" "$(echo "$SERVICOS" | tr ',' '\n' | grep -cx "$s")" "1"
done
SPANS=$(curl -s "$JAEGER/api/traces/$TID" | jq '.data[0].spans | length' 2>/dev/null)
info "spans no trace: ${SPANS:-0} | serviços: ${SERVICOS:-nenhum}"
info "veja a operação inteira em: $JAEGER/trace/$TID"
resultado
