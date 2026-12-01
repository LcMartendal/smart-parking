#!/usr/bin/env bash
# Limpeza de fotos (RF-18, RF-20, RN-19) e disparo pelo EventBridge.
#   1. Uma entrada real gera nota + foto no S3.
#   2. A Lambda é invocada (como o EventBridge faria) e apaga a foto; a nota fica e a foto responde 404.
#   3. EventBridge: uma regra temporária "rate(1 minute)" dispara a Lambda sozinha (a regra diária roda às
#      06:00 UTC); a prova é um objeto de teste em fotos/ que some do bucket sem ninguém chamar a Lambda.
source "$(dirname "$0")/lib.sh"
titulo "Lambda de limpeza de fotos e EventBridge"

# ---------------------------------------------------------------- 1. nota com foto
TOKEN=$(novo_usuario)
AG=$(agendar "$TOKEN" "$(nova_janela)")
aguardar_estado "$TOKEN" "$AG" CONFIRMADO 60 > /dev/null
# a catraca só abre dentro da janela: move o agendamento para a hora atual (como no e2e)
sql parking "insert into janela(inicio, capacidade, ocupadas) values (date_trunc('hour', now()), 50, 0) on conflict do nothing;
  update agendamento set inicio = date_trunc('hour', now()), fim = date_trunc('hour', now()) + interval '1 hour' where id = '$AG'" > /dev/null
aguardar_sql control "select status from agendamento_projetado where agendamento_id = '$AG'" CONFIRMADO 30 > /dev/null
QR=$(api GET "/api/agendamentos/$AG/qr" "$TOKEN" | jqr .qr)
FOTO=$(base64 -w0 scripts/exemplo-carro.jpg 2>/dev/null || base64 scripts/exemplo-carro.jpg | tr -d '\n')
jq -cn --arg qr "$QR" --arg foto "$FOTO" '{qr:$qr, foto:$foto}' > "$TMP/entrada.json"
NOTA=$(curl -s -H "X-Device-Key: $(device_key)" -H 'Content-Type: application/json' -X POST "$GW/api/catraca/entrada" \
  --data @"$TMP/entrada.json" | jqr .notaId)
CHAVE=$(sql control "select foto_key from nota where id = '$NOTA'")
info "nota $NOTA, foto s3://$BUCKET_COMPROVANTES/$CHAVE"
confere "foto acessível antes da limpeza" "$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $TOKEN" "$GW/api/notas/$NOTA/foto")" "200"

# ---------------------------------------------------------------- 2. Lambda
titulo "Lambda invocada (retencao_dias=-1: tudo em fotos/ é antigo)"
R=$(invocar_lambda '{"retencao_dias": -1}')
info "resposta da Lambda: $R"
[ "$(echo "$R" | jqr '.removidas')" -ge 1 ] && ok "Lambda apagou fotos ($(echo "$R" | jqr '.removidas'))" || falhou "Lambda não apagou nada"
confere "objeto sumiu do S3" "$(aws_api s3 -o /dev/null -w '%{http_code}' -I "$AWS_LOCAL/$BUCKET_COMPROVANTES/$CHAVE")" "404"
confere "RF-20: foto da nota responde 404 (e não 500)" \
  "$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $TOKEN" "$GW/api/notas/$NOTA/foto")" "404"
confere "RN-19: a nota continua até o job do serviço" "$(sql control "select count(*) from nota where id = '$NOTA'")" "1"

# ---------------------------------------------------------------- 3. EventBridge
titulo "EventBridge dispara a Lambda sozinho"
R=$(aws_json events AWSEvents.DescribeRule '{"Name":"estacionamento-limpeza-diaria"}')
info "regra diária: $(echo "$R" | jqr '.Name + " " + .ScheduleExpression + " " + .State')"
TESTE="fotos/eventbridge-$(uuid).jpg"
aws_api s3 -X PUT --data-binary @scripts/exemplo-carro.jpg "$AWS_LOCAL/$BUCKET_COMPROVANTES/$TESTE" > /dev/null
confere "objeto de teste no bucket" "$(aws_api s3 -o /dev/null -w '%{http_code}' -I "$AWS_LOCAL/$BUCKET_COMPROVANTES/$TESTE")" "200"
ARN=$(aws_api lambda "$AWS_LOCAL/2015-03-31/functions/estacionamento-limpeza-fotos" | jqr '.Configuration.FunctionArn')
aws_json events AWSEvents.PutRule '{"Name":"estacionamento-limpeza-teste","ScheduleExpression":"rate(1 minute)","State":"ENABLED"}' > /dev/null
aws_json events AWSEvents.PutTargets "$(jq -cn --arg arn "$ARN" '{Rule:"estacionamento-limpeza-teste", Targets:[{Id:"limpeza", Arn:$arn, Input:"{\"retencao_dias\": -1}"}]}')" > /dev/null
info "regra temporária rate(1 minute) criada; esperando o disparo (até 3 min)"
fim=$((SECONDS + 180))
until [ "$(aws_api s3 -o /dev/null -w '%{http_code}' -I "$AWS_LOCAL/$BUCKET_COMPROVANTES/$TESTE")" = "404" ] || [ $SECONDS -ge $fim ]; do sleep 5; done
confere "EventBridge disparou a Lambda (objeto de teste apagado sem chamada manual)" \
  "$(aws_api s3 -o /dev/null -w '%{http_code}' -I "$AWS_LOCAL/$BUCKET_COMPROVANTES/$TESTE")" "404"
aws_json events AWSEvents.RemoveTargets '{"Rule":"estacionamento-limpeza-teste","Ids":["limpeza"]}' > /dev/null
aws_json events AWSEvents.DeleteRule '{"Name":"estacionamento-limpeza-teste"}' > /dev/null
info "regra temporária removida"
resultado
