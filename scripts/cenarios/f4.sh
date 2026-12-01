#!/usr/bin/env bash
# F4 – Mensagem venenosa: payload inválido e JSON malformado → 3 tentativas, depois DLQ.
# As demais mensagens seguem normalmente. Alvo: control.agendamentos (agendamento.criado só tem um
# consumidor, o Parking Control, então a contagem de tentativas é exata).
source "$(dirname "$0")/lib.sh"
titulo "F4: mensagem venenosa em control.agendamentos"

FILA=control.agendamentos
DLQ=$FILA.dlq
ANTES=$(mensagens_na_fila $DLQ)
info "mensagens na $DLQ antes: $ANTES"

M1=$(uuid); M2=$(uuid)
INVALIDA=$(envelope AgendamentoCriado "$M1" "$(uuid)" '{"agendamentoId":"nao-e-uuid","usuarioId":"tambem-nao","inicio":"amanha"}')
info "payload inválido ($M1): $(publicar_raw agendamento.criado "$INVALIDA" "$M1")"
info "JSON malformado  ($M2): $(publicar_raw agendamento.criado '{"messageId": "quebrado' "$M2")"

# um agendamento normal logo em seguida precisa seguir pela mesma fila
TOKEN=$(novo_usuario)
AG=$(agendar "$TOKEN" "$(nova_janela)")
info "agendamento normal $AG criado logo depois"

ESPERADO=$((ANTES + 2))
fim=$((SECONDS + 60))
while [ "$(mensagens_na_fila $DLQ)" != "$ESPERADO" ] && [ $SECONDS -lt $fim ]; do sleep 1; done
confere "as duas mensagens foram para a $DLQ" "$(mensagens_na_fila $DLQ)" "$ESPERADO"
for m in "$M1" "$M2"; do
  T=$(docker compose logs parking-control 2>&1 | grep "messageId=$m" | grep -c 'mensagem inválida.*tentativa=')
  info "tentativas registradas no log para $m: $T"
  confere "$m: tentativas antes da DLQ" "$T" "3"
done
docker compose logs parking-control 2>&1 | grep "messageId=$M1" | sed 's/^/      /' | cut -c1-200
confere "agendamento normal confirmado" "$(aguardar_estado "$TOKEN" "$AG" CONFIRMADO 60)" "CONFIRMADO"
confere "projeção do agendamento normal no Parking Control" \
  "$(aguardar_sql control "select status from agendamento_projetado where agendamento_id = '$AG'" CONFIRMADO 30)" "CONFIRMADO"
# as estatísticas da API de gerenciamento atualizam a cada ~5 s: espera até 30 s
fim=$((SECONDS + 30))
until [ "$(mensagens_na_fila $FILA)" = "0" ] || [ $SECONDS -ge $fim ]; do sleep 2; done
confere "fila principal vazia" "$(mensagens_na_fila $FILA)" "0"
resultado
