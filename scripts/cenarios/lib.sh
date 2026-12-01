#!/usr/bin/env bash
# Funções comuns dos scripts de cenário e do e2e.
# Funciona no Linux, no macOS e no Git Bash do Windows. Requer: docker, curl, jq.

set -uo pipefail
export MSYS_NO_PATHCONV=1   # Git Bash: não converter "/x" em caminho do Windows

RAIZ="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$RAIZ" || exit 1

# jq instalado pelo winget fica aqui no Windows
if [ -n "${LOCALAPPDATA:-}" ] && command -v cygpath > /dev/null; then
  W="$(cygpath -u "$LOCALAPPDATA")/Microsoft/WinGet"
  for d in "$W/Links" "/c/Program Files/Docker/Docker/resources/bin" "$W"/Packages/jqlang.jq_*; do
    [ -d "$d" ] && PATH="$PATH:$d"
  done
fi
command -v jq > /dev/null || { echo "jq não encontrado (instale: winget install jqlang.jq / apt install jq)"; exit 1; }

if [ ! -f .env ]; then echo "crie o .env: cp .env.example .env"; exit 1; fi
# Lê o .env como texto (nunca como shell): senhas com ( ) & ; $ ' " não quebram mais.
# Aceita fim de linha Windows (CRLF), comentários com # no início e valores entre aspas.
carregar_env() {
  local linha chave valor
  while IFS= read -r linha || [ -n "$linha" ]; do
    linha="${linha%$'\r'}"
    case "$linha" in ''|'#'*) continue ;; esac
    chave="${linha%%=*}"; valor="${linha#*=}"
    [[ "$chave" =~ ^[A-Za-z_][A-Za-z0-9_]*$ ]] || continue
    if [[ ${#valor} -ge 2 && ( ( "${valor:0:1}" == '"' && "${valor: -1}" == '"' ) || ( "${valor:0:1}" == "'" && "${valor: -1}" == "'" ) ) ]]; then
      valor="${valor:1:${#valor}-2}"
    fi
    export "$chave=$valor"
  done < .env
}
carregar_env

GW="${GW:-http://localhost:8080}"
MQ="${MQ:-http://localhost:15672}"
MQ_AUTH="${RABBITMQ_USER}:${RABBITMQ_PASSWORD}"
FALHAS=0
TMP="$(mktemp -d)"
# Git Bash: com MSYS_NO_PATHCONV o curl.exe nativo não entende /tmp; usa o caminho do Windows (C:/...)
command -v cygpath > /dev/null && TMP="$(cygpath -m "$TMP")"
trap 'rm -rf "$TMP"' EXIT

# ------------------------------------------------------------------ saída
verde() { printf '\033[32m%s\033[0m\n' "$*"; }
vermelho() { printf '\033[31m%s\033[0m\n' "$*"; }
titulo() { printf '\n\033[1m== %s ==\033[0m\n' "$*"; }
info() { printf '   %s\n' "$*"; }
ok() { verde "OK      $*"; }
falhou() { vermelho "FALHOU  $*"; FALHAS=$((FALHAS + 1)); }
confere() { # confere "descrição" valor_obtido valor_esperado
  if [ "$2" = "$3" ]; then ok "$1 ($2)"; else falhou "$1 (obtido: $2, esperado: $3)"; fi
}
resultado() {
  if [ "$FALHAS" -eq 0 ]; then verde "RESULTADO: OK"; exit 0; else vermelho "RESULTADO: FALHOU ($FALHAS verificações)"; exit 1; fi
}

jqr() { jq -r "$@" | tr -d '\r'; }
uuid() { # UUID v4 só com bash + od (Linux, macOS e Git Bash)
  local h
  h=$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n')
  echo "${h:0:8}-${h:8:4}-4${h:13:3}-a${h:17:3}-${h:20:12}"
}
agora_iso() { date -u +%Y-%m-%dT%H:%M:%SZ; }

# ------------------------------------------------------------------ docker
dc() { docker compose "$@"; }

# sql <parking|control|notification> "consulta"
sql() {
  local banco=$1; shift
  docker compose exec -T "$banco-db" psql -U "$banco" -d "$banco" -tAq -c "$*" | tr -d '\r'
}

saude() { # saude <serviço> → healthy | starting | unhealthy | (vazio)
  local ids s
  ids=$(docker compose ps -q "$1" 2>/dev/null)
  [ -z "$ids" ] && return
  for id in $ids; do
    s=$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$id" 2>/dev/null)
    [ "$s" != "healthy" ] && { echo "$s"; return; }
  done
  echo healthy
}

aguardar_saudavel() { # aguardar_saudavel <timeout_s> serviço...
  local limite=$1; shift
  local fim=$((SECONDS + limite))
  for s in "$@"; do
    until [ "$(saude "$s")" = "healthy" ]; do
      if [ $SECONDS -ge $fim ]; then falhou "$s não ficou saudável em ${limite}s"; return 1; fi
      sleep 2
    done
  done
  info "saudáveis: $*"
}

# ------------------------------------------------------------------ API
api() { # api MÉTODO caminho [token] [json] → corpo em stdout, status em $TMP/status
  local m=$1 p=$2 t=${3:-} d=${4:-}
  local args=(-s -X "$m" -o "$TMP/corpo" -w '%{http_code}' -H 'Content-Type: application/json')
  [ -n "$t" ] && args+=(-H "Authorization: Bearer $t")
  [ -n "$d" ] && args+=(--data "$d")
  curl "${args[@]}" "$GW$p" > "$TMP/status"
  cat "$TMP/corpo"
}
status() { cat "$TMP/status"; }

login() { # login email senha → token
  api POST /api/auth/login "" "{\"email\":\"$1\",\"senha\":\"$2\"}" | jqr .token
}
login_admin() { login "$ADMIN_EMAIL" "$ADMIN_SENHA"; }
login_operador() { login "$OPERADOR_EMAIL" "$OPERADOR_SENHA"; }

novo_usuario() { # novo_usuario → token (e grava o id em $TMP/usuario_id)
  local email="teste-$(uuid)@exemplo.com"
  api POST /api/auth/cadastro "" "{\"nome\":\"Teste\",\"email\":\"$email\",\"senha\":\"senha123\"}" > /dev/null
  local r
  r=$(api POST /api/auth/login "" "{\"email\":\"$email\",\"senha\":\"senha123\"}")
  echo "$r" | jqr .usuarioId > "$TMP/usuario_id"
  echo "$r" | jqr .token
}
usuario_id() { cat "$TMP/usuario_id"; }

nova_janela() { # uma hora cheia aleatória no futuro, para não depender de estado anterior
  local h=$(( (RANDOM * 32768 + RANDOM) % 40000 + 48 ))
  date -u -d "+$h hours" +%Y-%m-%dT%H:00:00Z
}

agendar() { # agendar token inicio → id (vazio se não for 202)
  local r
  r=$(api POST /api/agendamentos "$1" "{\"inicio\":\"$2\"}")
  [ "$(status)" = "202" ] && echo "$r" | jqr .id
}

estado() { api GET "/api/agendamentos/$2" "$1" | jqr .status; }

aguardar_estado() { # aguardar_estado token id estado timeout_s
  local fim=$((SECONDS + $4)) s
  while [ $SECONDS -lt $fim ]; do
    s=$(estado "$1" "$2")
    [ "$s" = "$3" ] && { echo "$s"; return 0; }
    sleep 1
  done
  echo "$s"
  return 1
}

aguardar_sql() { # aguardar_sql banco "consulta" esperado timeout_s → último valor
  local fim=$((SECONDS + $4)) v
  while [ $SECONDS -lt $fim ]; do
    v=$(sql "$1" "$2")
    [ "$v" = "$3" ] && { echo "$v"; return 0; }
    sleep 1
  done
  echo "$v"
  return 1
}

ocupadas() { # ocupadas inicio → vagas ocupadas na janela
  sql parking "select coalesce((select ocupadas from janela where inicio = '$1'), 0)"
}

# ------------------------------------------------------------------ RabbitMQ (API HTTP de gerenciamento, A5)
publicar_raw() { # publicar_raw routing_key 'json' [message_id] → {"routed":true}
  local corpo props
  props='{"content_type":"application/json","delivery_mode":2}'
  [ -n "${3:-}" ] && props="{\"content_type\":\"application/json\",\"delivery_mode\":2,\"message_id\":\"$3\"}"
  corpo=$(jq -cn --arg rk "$1" --arg p "$2" --argjson props "$props" \
    '{properties:$props, routing_key:$rk, payload:$p, payload_encoding:"string"}')
  curl -s -u "$MQ_AUTH" -H 'Content-Type: application/json' -X POST \
    "$MQ/api/exchanges/%2F/estacionamento/publish" --data "$corpo" | tr -d '\r'
}

mensagens_na_fila() { curl -s -u "$MQ_AUTH" "$MQ/api/queues/%2F/$1" | jqr '.messages // 0'; }

envelope() { # envelope tipo messageId correlationId 'payload-json'
  jq -cn --arg t "$1" --arg m "$2" --arg c "$3" --arg o "$(agora_iso)" --argjson p "$4" \
    '{messageId:$m, correlationId:$c, type:$t, version:1, occurredAt:$o, payload:$p}'
}

# ------------------------------------------------------------------ AWS (MiniStack) só com curl
AWS_LOCAL="${AWS_LOCAL:-http://localhost:4566}"
aws_api() { # aws_api serviço [args do curl...]  (o MiniStack lê o serviço da credencial e não confere a assinatura)
  local s=$1; shift
  curl -s -H "Authorization: AWS4-HMAC-SHA256 Credential=test/$(date -u +%Y%m%d)/${AWS_DEFAULT_REGION}/$s/aws4_request, SignedHeaders=host, Signature=0" "$@" | tr -d '\r'
}
aws_json() { # aws_json serviço X-Amz-Target 'json'  (APIs JSON: Secrets Manager, EventBridge)
  aws_api "$1" -X POST "$AWS_LOCAL/" -H "X-Amz-Target: $2" -H 'Content-Type: application/x-amz-json-1.1' -d "$3"
}
segredo() { aws_json secretsmanager secretsmanager.GetSecretValue "{\"SecretId\":\"$1\"}" | jqr .SecretString; }
device_key() { segredo "${SECRET_DEVICE_KEY}"; }
invocar_lambda() { # invocar_lambda 'json' → resposta da função
  aws_api lambda -X POST "$AWS_LOCAL/2015-03-31/functions/estacionamento-limpeza-fotos/invocations" -d "$1"
}
