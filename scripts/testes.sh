#!/usr/bin/env bash
# Roda todos os testes automatizados (precisa da stack no ar: MiniStack, notification-db).
#   1. Java (Parking e Parking Control): JUnit 5, unitários e de integração com PostgreSQL real e S3
#   2. Notification: node:test contra o notification-db
#   3. Lambda de limpeza: pytest contra o S3 do MiniStack
# Uso: ./scripts/testes.sh
source "$(dirname "$0")/cenarios/lib.sh"

titulo "Java: Parking e Parking Control (JUnit 5)"
rm -rf backend/parking/target/surefire-reports backend/parking-control/target/surefire-reports
if docker compose --profile testes run --rm testes-java 2>&1 | tee "$TMP/java.log" | grep -E "Tests run:|ERROR|FAIL" ; then :; fi
for d in backend/parking backend/parking-control; do
  n=$(cat "$d"/target/surefire-reports/*.txt 2>/dev/null | grep -E "^Tests run" | awk -F'[ ,]+' '{t+=$3; f+=$5; e+=$7; s+=$9} END {print t" testes, "f" falhas, "e" erros, "s" pulados"}')
  info "${d#backend/}: $n"
  case "$n" in "0 testes"*|"") falhou "${d#backend/}: nenhum teste rodou" ;; *" 0 falhas, 0 erros, 0 pulados") ok "${d#backend/}: todos passaram" ;; *) falhou "${d#backend/}: $n" ;; esac
done
docker compose --profile testes stop testes-db > /dev/null 2>&1
docker compose --profile testes rm -f testes-db > /dev/null 2>&1

titulo "Notification (node:test)"
docker compose run --rm --no-deps notification npm test 2>&1 | tr -d '\r' > "$TMP/node.log"
grep -E "^# (pass|fail)" "$TMP/node.log" | sed 's/^/   /'
confere "notification: falhas" "$(grep -E '^# fail' "$TMP/node.log" | awk '{print $3}')" "0"

titulo "Lambda de limpeza (pytest)"
docker compose --profile testes run --rm testes-lambda 2>&1 | tr -d '\r' | tail -3 | tee "$TMP/lambda.log" | sed 's/^/   /'
grep -qE "[0-9]+ passed" "$TMP/lambda.log" && ! grep -qE "failed|error" "$TMP/lambda.log" \
  && ok "lambda: todos passaram" || falhou "lambda"

resultado
