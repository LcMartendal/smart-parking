#!/usr/bin/env bash
set -Eeuo pipefail

cd "$(dirname "$0")"

if ! command -v docker >/dev/null 2>&1; then
  echo "ERRO: Docker não foi encontrado. Instale/inicie o Docker Desktop e tente novamente."
  exit 1
fi
if ! docker info >/dev/null 2>&1; then
  echo "ERRO: o Docker Engine não está em execução. Abra o Docker Desktop e tente novamente."
  exit 1
fi
if [ ! -f .env ]; then
  echo "ERRO: arquivo .env ausente. Copie .env.example para .env antes de continuar."
  exit 1
fi
if grep -q "troque-esta-senha" .env; then
  echo "ERRO: o .env ainda tem senhas de modelo (troque-esta-senha). Troque TODAS as senhas antes de continuar."
  exit 1
fi

echo "[1/4] Validando docker-compose.yml..."
docker compose config -q

echo "[2/4] Construindo e iniciando os serviços..."
docker compose up -d --build

echo "[3/4] Aguardando o Terraform terminar..."
infra_id=""
for _ in $(seq 1 180); do
  infra_id="$(docker compose ps -aq infra | head -n 1)"
  if [ -n "$infra_id" ]; then
    estado="$(docker inspect -f '{{.State.Status}}' "$infra_id" 2>/dev/null || true)"
    if [ "$estado" = "exited" ]; then
      codigo="$(docker inspect -f '{{.State.ExitCode}}' "$infra_id")"
      if [ "$codigo" != "0" ]; then
        docker compose logs --tail=100 infra
        echo "ERRO: Terraform terminou com código $codigo."
        exit 1
      fi
      break
    fi
  fi
  sleep 2
done
if [ -z "$infra_id" ] || [ "$(docker inspect -f '{{.State.Status}}' "$infra_id" 2>/dev/null || true)" != "exited" ]; then
  docker compose logs --tail=100 infra
  echo "ERRO: tempo esgotado aguardando o Terraform."
  exit 1
fi

echo "[4/4] Aguardando os serviços ficarem saudáveis..."
servicos=(rabbitmq parking-db parking control-db parking-control notification-db notification gateway)
prontos=0
for _ in $(seq 1 180); do
  prontos=1
  for servico in "${servicos[@]}"; do
    ids="$(docker compose ps -q "$servico")"
    if [ -z "$ids" ]; then
      prontos=0
      break
    fi
    while IFS= read -r id; do
      [ -z "$id" ] && continue
      status="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$id" 2>/dev/null || true)"
      if [ "$status" != "healthy" ]; then
        prontos=0
        break
      fi
    done <<< "$ids"
    [ "$prontos" -eq 1 ] || break
  done
  [ "$prontos" -eq 1 ] && break
  sleep 2
done

if [ "$prontos" -ne 1 ]; then
  docker compose ps -a
  echo "ERRO: nem todos os serviços ficaram saudáveis dentro do tempo limite. Consulte: docker compose logs."
  exit 1
fi

echo
echo "SMART PARKING INICIADO COM SUCESSO"
echo "Interface:       http://localhost:8080"
echo "RabbitMQ:        http://localhost:15672"
echo "Admin:           admin@estacionamento.local (senha: ADMIN_SENHA do .env)"
echo "Operador:        operador@estacionamento.local (senha: OPERADOR_SENHA do .env)"
echo
docker compose ps
