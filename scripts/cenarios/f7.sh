#!/usr/bin/env bash
# F7 – Resposta tardia: prazo de pagamento 10 s (A1) e latência do banco simulado 15 s.
# Esperado: agendamento EXPIRADO e pré-autorização desfeita; quando a aprovação chega, estorno integral.
source "$(dirname "$0")/lib.sh"
titulo "F7: aprovação depois da expiração"

info "recriando o parking com PRAZO_PAGAMENTO_SEG=10 e banco simulado com latência de 15 s"
PRAZO_PAGAMENTO_SEG=10 BANCO_LATENCIA_MIN_MS=15000 BANCO_LATENCIA_MAX_MS=15000 BANCO_TAXA_FALHA=0 \
  docker compose up -d --no-deps parking > /dev/null 2>&1
aguardar_saudavel 180 parking

TOKEN=$(novo_usuario)
JANELA=$(nova_janela)
AG=$(agendar "$TOKEN" "$JANELA")
T0=$SECONDS
info "agendamento $AG criado; ocupadas: $(ocupadas "$JANELA")"

S=$(aguardar_estado "$TOKEN" "$AG" EXPIRADO 30)
confere "expirou em ~$((SECONDS - T0)) s" "$S" "EXPIRADO"
confere "vaga liberada na expiração" "$(ocupadas "$JANELA")" "0"
confere "pré-autorização desfeita no Parking Control (EXPIRADO)" \
  "$(aguardar_sql control "select status from agendamento_projetado where agendamento_id = '$AG'" EXPIRADO 30)" "EXPIRADO"
confere "cobrança aprovada tardiamente e depois estornada" \
  "$(aguardar_sql parking "select status from cobranca where agendamento_id = '$AG'" ESTORNADA 90)" "ESTORNADA"
info "tempo total: $((SECONDS - T0)) s"
confere "estorno integral" "$(sql parking "select valor_estorno = valor from cobranca where agendamento_id = '$AG'")" "t"
confere "motivo EXPIRACAO_TARDIA" "$(sql parking "select motivo_estorno from cobranca where agendamento_id = '$AG'")" "EXPIRACAO_TARDIA"
confere "banco simulado aprovou a cobrança uma única vez (chave = id da cobrança)" \
  "$(sql parking "select count(*) || ':' || bool_and(aprovada) from transacao_banco where chave in (select id from cobranca where agendamento_id = '$AG')")" "1:true"
confere "agendamento continua EXPIRADO (não confirmou)" "$(estado "$TOKEN" "$AG")" "EXPIRADO"
docker compose logs parking 2>&1 | grep "agendamentoId=$AG" | grep -E 'expirado|tardia' | sed 's/^/      /'

info "restaurando o parking com os valores do .env"
docker compose up -d --no-deps parking > /dev/null 2>&1
aguardar_saudavel 180 parking
resultado
