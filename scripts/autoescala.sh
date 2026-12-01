#!/usr/bin/env bash
# Bônus: autoescala do consumidor Notification conforme o tamanho da fila.
#
# A cada INTERVALO_S segundos lê quantas mensagens estão na fila (API de gerenciamento do RabbitMQ)
# e calcula: réplicas = arredonda_para_cima(mensagens / MENSAGENS_POR_REPLICA), entre MIN e MAX.
#   - Subir: vai direto para o número calculado (a fila está crescendo, precisa de ajuda já).
#   - Descer: uma réplica por vez (evita sobe-e-desce quando a fila oscila).
# Uma réplica removida no meio do trabalho devolve as mensagens sem ack para a fila; outra réplica
# processa e a idempotência (R1) impede efeito duplicado.
#
# Uso: ./scripts/autoescala.sh            (Ctrl+C para parar)
#      MAX_REPLICAS=6 MENSAGENS_POR_REPLICA=10 ./scripts/autoescala.sh
source "$(dirname "$0")/cenarios/lib.sh"

FILA=${FILA:-notification.agendamentos}
MIN=${MIN_REPLICAS:-2}
MAX=${MAX_REPLICAS:-5}
POR=${MENSAGENS_POR_REPLICA:-20}
INTERVALO=${INTERVALO_S:-3}

replicas() { docker compose ps -q notification | grep -c .; }

# Mantém nas réplicas novas a mesma configuração das que já rodam; com outro valor o compose
# recriaria todas (o .env carregado pelo lib.sh traz NOTIFICATION_ATRASO_MS=0).
PRIMEIRA=$(docker compose ps -q notification | head -1)
if [ -n "$PRIMEIRA" ]; then
  NOTIFICATION_ATRASO_MS=$(docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$PRIMEIRA" \
    | grep '^NOTIFICATION_ATRASO_MS=' | cut -d= -f2 | tr -d '\r')
  export NOTIFICATION_ATRASO_MS
fi

titulo "autoescala do notification: fila $FILA, $POR mensagens por réplica, entre $MIN e $MAX réplicas"
ATUAL=$(replicas)
while true; do
  N=$(mensagens_na_fila "$FILA")
  N=${N:-0}
  DESEJADO=$(( (N + POR - 1) / POR ))
  [ "$DESEJADO" -lt "$MIN" ] && DESEJADO=$MIN
  [ "$DESEJADO" -gt "$MAX" ] && DESEJADO=$MAX
  [ "$DESEJADO" -lt "$ATUAL" ] && DESEJADO=$((ATUAL - 1))   # desce devagar
  printf '%s  fila=%-4s réplicas=%s' "$(date +%H:%M:%S)" "$N" "$ATUAL"
  if [ "$DESEJADO" -ne "$ATUAL" ]; then
    printf '  → escalando para %s\n' "$DESEJADO"
    docker compose up -d --no-deps --scale notification="$DESEJADO" notification > /dev/null 2>&1
    ATUAL=$(replicas)
  else
    printf '\n'
  fi
  sleep "$INTERVALO"
done
