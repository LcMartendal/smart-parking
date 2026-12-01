#!/usr/bin/env bash
# Roda a verificação da infra, os testes, o e2e, F1..F8, limpeza, recuperação e os bônus em sequência e salva a saída de cada um em
# docs/evidencias/<nome>.txt (sem códigos de cor).
cd "$(dirname "$0")/../.." || exit 1
mkdir -p docs/evidencias
falhas=()
roda() { # roda nome script
  local arq="docs/evidencias/$1.txt"
  {
    echo "# $1 — $(date '+%Y-%m-%d %H:%M:%S %z')"
    "$2" 2>&1
  } | tee "$arq"
  [ "${PIPESTATUS[0]}" -eq 0 ] || falhas+=("$1")
  sed -i 's/\x1b\[[0-9;]*m//g' "$arq"
}
roda infra ./scripts/infra/verificar.sh
roda testes ./scripts/testes.sh
roda e2e ./scripts/e2e.sh
for n in 1 2 3 4 5 6 7 8; do
  roda "f$n" "./scripts/cenarios/f$n.sh"
done
roda lambda-limpeza ./scripts/cenarios/lambda-limpeza.sh
roda rb-recuperacao ./scripts/cenarios/rb-recuperacao.sh
roda bonus-versionamento ./scripts/cenarios/bonus-versionamento.sh
roda bonus-autoescala ./scripts/cenarios/bonus-autoescala.sh
echo
if [ ${#falhas[@]} -eq 0 ]; then echo "TODOS OS CENÁRIOS: OK"; else echo "FALHARAM: ${falhas[*]}"; exit 1; fi
