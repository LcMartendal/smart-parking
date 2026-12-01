#!/usr/bin/env bash
# F5 – Corrida pelo recurso: 100 requisições simultâneas para uma janela de 10 vagas.
source "$(dirname "$0")/lib.sh"
titulo "F5: 100 requisições simultâneas para 10 vagas"

ADMIN=$(login_admin)
JANELA=$(nova_janela)
R=$(api PUT /api/admin/janelas "$ADMIN" "{\"inicio\":\"$JANELA\",\"capacidade\":10}")
info "janela $JANELA: $R"

TOKEN=$(novo_usuario)
info "disparando 100 POST /api/agendamentos em paralelo"
seq 100 | xargs -P 100 -I{} curl -s -o /dev/null -w '%{http_code}\n' \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -X POST "$GW/api/agendamentos" --data "{\"inicio\":\"$JANELA\"}" > "$TMP/codigos"
info "respostas: $(sort "$TMP/codigos" | uniq -c | tr '\n' ' ')"

confere "respostas 202" "$(grep -c '^202$' "$TMP/codigos")" "10"
confere "respostas 409" "$(grep -c '^409$' "$TMP/codigos")" "90"
confere "janela.ocupadas" "$(ocupadas "$JANELA")" "10"
confere "agendamentos gravados para a janela" "$(sql parking "select count(*) from agendamento where inicio = '$JANELA'")" "10"
sleep 5
confere "ocupadas continua 10 depois dos pagamentos" "$(ocupadas "$JANELA")" "10"
info "estados: $(sql parking "select status || '=' || count(*) from agendamento where inicio = '$JANELA' group by status" | tr '\n' ' ')"
resultado
