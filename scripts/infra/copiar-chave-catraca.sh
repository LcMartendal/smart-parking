#!/usr/bin/env bash
set -euo pipefail

RAIZ="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
# Lê o .env como texto (nunca como shell): senhas com símbolos não quebram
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
  done < "$RAIZ/.env"
}
if [[ -f "$RAIZ/.env" ]]; then carregar_env; fi

ENDPOINT="${AWS_ENDPOINT_URL:-http://localhost:4566}"
ENDPOINT="${ENDPOINT/ministack/localhost}"
REGIAO="${AWS_DEFAULT_REGION:-sa-east-1}"
SEGREDO="${SECRET_DEVICE_KEY:-estacionamento/device-key}"

if ! command -v aws >/dev/null 2>&1; then
  echo "AWS CLI não encontrado. Instale o AWS CLI para consultar o Secrets Manager." >&2
  exit 1
fi

if ! command -v clip.exe >/dev/null 2>&1; then
  echo "Este script foi preparado para Git Bash no Windows (clip.exe não encontrado)." >&2
  exit 1
fi

aws --endpoint-url "$ENDPOINT" --region "$REGIAO" secretsmanager get-secret-value \
  --secret-id "$SEGREDO" --query SecretString --output text | clip.exe

echo "Chave da catraca copiada para a área de transferência. Cole no campo da tela da catraca (Ctrl+V)."
