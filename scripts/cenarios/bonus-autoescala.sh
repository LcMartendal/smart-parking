#!/usr/bin/env bash
# Bônus – Autoescala: com o consumidor lento, uma rajada de eventos enche a fila; o autoescalador
# sobe réplicas do Notification, a fila esvazia, e ele volta para 2. Nenhuma notificação duplicada.
source "$(dirname "$0")/lib.sh"
titulo "Bônus: autoescala do notification pelo tamanho da fila"

TOTAL=${TOTAL:-200}
info "consumidor lento: recriando o notification (2 réplicas) com NOTIFICATION_ATRASO_MS=3000"
NOTIFICATION_ATRASO_MS=3000 docker compose up -d --no-deps --scale notification=2 notification > /dev/null 2>&1
aguardar_saudavel 120 notification

info "autoescalador ligado (log em $TMP/autoescala.log)"
MAX_REPLICAS=5 MENSAGENS_POR_REPLICA=20 INTERVALO_S=3 ./scripts/autoescala.sh > "$TMP/autoescala.log" 2>&1 &
AUTO=$!

USU=$(uuid)
info "publicando $TOTAL eventos AgendamentoConfirmado de uma vez (usuário $USU)"
# rajada rápida: publica de dentro do contêiner do notification, que já tem o cliente AMQP (amqplib)
docker compose exec -T notification node - "$TOTAL" "$USU" <<'EOF'
const amqp = require('amqplib');
const { randomUUID } = require('node:crypto');
(async () => {
  const [n, usuario] = [Number(process.argv[2]), process.argv[3]];
  const con = await amqp.connect(process.env.RABBITMQ_URL);
  const canal = await con.createConfirmChannel();
  const cor = randomUUID();
  for (let i = 0; i < n; i++) {
    const messageId = randomUUID();
    const env = { messageId, correlationId: cor, type: 'AgendamentoConfirmado', version: 1,
      occurredAt: new Date().toISOString(),
      payload: { agendamentoId: randomUUID(), usuarioId: usuario, inicio: '2030-01-01T10:00:00Z',
        fim: '2030-01-01T11:00:00Z', confirmadoEm: '2030-01-01T09:00:00Z' } };
    canal.publish('estacionamento', 'agendamento.confirmado', Buffer.from(JSON.stringify(env)),
      { messageId, contentType: 'application/json', persistent: true });
  }
  await canal.waitForConfirms();
  await con.close();
})();
EOF

PICO=2
fim=$((SECONDS + 240))
while [ $SECONDS -lt $fim ]; do
  R=$(docker compose ps -q notification | grep -c .)
  [ "$R" -gt "$PICO" ] && PICO=$R
  F=$(sql notification "select count(*) from notificacao where usuario_id = '$USU'")
  [ "$F" = "$TOTAL" ] && [ "$R" = "2" ] && break
  sleep 2
done
kill $AUTO 2>/dev/null; wait $AUTO 2>/dev/null

info "log do autoescalador:"
grep -E 'escalando' "$TMP/autoescala.log" | sed 's/^/      /'
[ "$PICO" -gt 2 ] && ok "subiu réplicas com a fila cheia (pico: $PICO)" || falhou "não escalou (pico: $PICO)"
confere "voltou para 2 réplicas com a fila vazia" "$(docker compose ps -q notification | grep -c .)" "2"
confere "todas as notificações gravadas" "$(sql notification "select count(*) from notificacao where usuario_id = '$USU'")" "$TOTAL"
confere "nenhuma duplicada" "$(sql notification "select count(*) - count(distinct message_id) from notificacao where usuario_id = '$USU'")" "0"
info "carga por réplica: $(sql notification "select replica || '=' || count(*) from notificacao where usuario_id = '$USU' group by replica" | tr '\n' ' ')"
P=$(sql notification "select count(distinct replica) from notificacao where usuario_id = '$USU'")
[ "$P" -gt 2 ] && ok "réplicas criadas pelo autoescalador também trabalharam ($P réplicas)" || falhou "só $P réplicas trabalharam"

info "restaurando o notification (NOTIFICATION_ATRASO_MS do .env, 2 réplicas)"
docker compose up -d --no-deps --scale notification=2 notification > /dev/null 2>&1
aguardar_saudavel 120 notification
resultado
