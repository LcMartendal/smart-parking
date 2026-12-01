#!/usr/bin/env bash
# F1 – Compensação entre dois serviços: o banco simulado recusa 100%.
#   Parking: agendamento CANCELADO, vaga liberada, cobrança RECUSADA, sem estorno.
#   Parking Control: a pré-autorização PENDENTE (criada por agendamento.criado) vira CANCELADO.
#   Notification: usuário avisado.
source "$(dirname "$0")/lib.sh"
titulo "F1: compensação com BANCO_TAXA_FALHA=1"

info "recriando o parking com BANCO_TAXA_FALHA=1 (o banco simulado fica dentro dele)"
BANCO_TAXA_FALHA=1 docker compose up -d --no-deps parking > /dev/null 2>&1
aguardar_saudavel 180 parking

TOKEN=$(novo_usuario); UID_=$(usuario_id)
JANELA=$(nova_janela)
ANTES=$(ocupadas "$JANELA")
AG=$(agendar "$TOKEN" "$JANELA")
info "agendamento $AG na janela $JANELA (ocupadas antes: $ANTES, durante: $(ocupadas "$JANELA"))"

titulo "Parking (primeiro serviço)"
confere "agendamento cancelado pela recusa" "$(aguardar_estado "$TOKEN" "$AG" CANCELADO 60)" "CANCELADO"
confere "motivo" "$(sql parking "select motivo from agendamento where id = '$AG'")" "PAGAMENTO_RECUSADO"
confere "vaga liberada (janela.ocupadas)" "$(ocupadas "$JANELA")" "$ANTES"
confere "cobrança recusada pelo banco simulado" "$(sql parking "select status from cobranca where agendamento_id = '$AG'")" "RECUSADA"
confere "nenhum estorno (nada foi cobrado)" "$(sql parking "select count(*) from transacao_banco where tipo = 'ESTORNO' and chave in (select id from cobranca where agendamento_id = '$AG')")" "0"

titulo "Parking Control (segundo serviço: compensação da pré-autorização)"
confere "pré-autorização criada como PENDENTE (agendamento.criado)" \
  "$(docker compose logs parking-control 2>&1 | grep "type=AgendamentoCriado" | grep -c "agendamentoId=$AG")" "1"
confere "pré-autorização desfeita: projeção CANCELADO" \
  "$(aguardar_sql control "select status from agendamento_projetado where agendamento_id = '$AG'" CANCELADO 30)" "CANCELADO"

titulo "Notification"
confere "usuário notificado do cancelamento" \
  "$(aguardar_sql notification "select count(*) from notificacao where agendamento_id = '$AG' and tipo = 'AgendamentoCancelado'" 1 20)" "1"

info "restaurando o parking com os valores do .env"
docker compose up -d --no-deps parking > /dev/null 2>&1
aguardar_saudavel 180 parking
resultado
