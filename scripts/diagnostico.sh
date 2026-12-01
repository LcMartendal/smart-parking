#!/usr/bin/env bash
# Diagnóstico somente leitura: diz o que falta para os scripts funcionarem. Não altera nada.
# Uso: bash scripts/diagnostico.sh     (rode no Git Bash, na raiz do projeto)
cd "$(dirname "$0")/.." || exit 1
RUIM=0
linha() { printf '%-9s %s\n' "$1" "$2"; }
ok()    { linha OK "$1"; }
aviso() { linha AVISO "$1"; }
falha() { linha FALHOU "$1"; RUIM=1; }

echo "== Ferramentas =="
for p in docker curl jq base64 seq od mktemp; do
  if command -v "$p" >/dev/null 2>&1; then ok "$p encontrado"; else falha "$p não encontrado ($([ "$p" = jq ] && echo 'winget install jqlang.jq' || echo 'instale no Git Bash'))"; fi
done
if command -v docker >/dev/null 2>&1; then
  docker compose version >/dev/null 2>&1 && ok "docker compose disponível" || falha "docker compose (v2) não disponível"
  docker info >/dev/null 2>&1 && ok "Docker Desktop em execução" || falha "Docker Desktop NÃO está em execução: abra o Docker Desktop e espere o ícone ficar estável"
fi

echo "== Arquivo .env =="
if [ ! -f .env ]; then
  falha ".env ausente: rode  cp .env.example .env  e troque as senhas"
else
  ok ".env encontrado"
  grep -q $'\r' .env && aviso ".env com fim de linha do Windows (CRLF): tratado pelos scripts, mas prefira salvar com LF"
  grep -q "troque-esta-senha" .env && falha ".env ainda tem senhas de modelo (troque-esta-senha): troque TODAS"
  python_ok=1
  while IFS= read -r l; do
    l="${l%$'\r'}"; case "$l" in ''|'#'*) continue;; esac
    chave="${l%%=*}"; valor="${l#*=}"
    case "$chave" in *PASSWORD*|*SENHA*)
      case "$valor" in *'$'*|*' '*|*'#'*) aviso "$chave tem caractere que o Docker Compose interpreta ($ espaço ou #): use só letras e números";; esac;;
    esac
  done < .env
  for v in RABBITMQ_USER RABBITMQ_PASSWORD PARKING_DB_PASSWORD CONTROL_DB_PASSWORD NOTIFICATION_DB_PASSWORD; do
    grep -q "^$v=." .env || falha "$v vazio ou ausente no .env"
  done
fi

echo "== Scripts =="
naoexec=$(find scripts iniciar.sh rabbitmq infra -name '*.sh' ! -perm -u+x 2>/dev/null | wc -l)
[ "$naoexec" -eq 0 ] && ok "todos os .sh têm permissão de execução" || aviso "$naoexec script(s) sem permissão de execução: rode  bash <caminho>  ou  chmod +x scripts/*.sh scripts/*/*.sh"

if command -v docker >/dev/null 2>&1 && docker info >/dev/null 2>&1; then
  echo "== Serviços (docker compose) =="
  for s in ministack rabbitmq parking-db control-db notification-db parking parking-control notification gateway web; do
    st=$(docker compose ps -a --format '{{.Service}} {{.State}} {{.Health}}' 2>/dev/null | awk -v s="$s" '$1==s{print $2" "$3}' | head -1)
    case "$st" in
      "running healthy"|"running ") ok "$s: $st" ;;
      "") falha "$s: não existe (o sistema foi subido? rode  bash iniciar.sh)" ;;
      *) falha "$s: $st  (veja:  docker compose logs $s --tail 40)" ;;
    esac
  done
  inf=$(docker compose ps -a infra --format '{{.State}} {{.ExitCode}}' 2>/dev/null | head -1)
  case "$inf" in "exited 0") ok "infra (Terraform): concluiu com sucesso";; "") falha "infra: não executou";; *) falha "infra (Terraform): $inf  (veja:  docker compose logs infra)";; esac
fi

echo "== Endpoints =="
c() { curl -s -o /dev/null -w '%{http_code}' --max-time 5 "$1" 2>/dev/null; }
[ "$(c http://localhost:8080/health)" = "200" ] && ok "gateway http://localhost:8080 responde" || falha "gateway http://localhost:8080 não responde"
[ "$(c http://localhost:4566/_ministack/health)" = "200" ] && ok "MiniStack http://localhost:4566 responde" || falha "MiniStack http://localhost:4566 não responde"
rc=$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 -u "${RABBITMQ_USER:-x}:${RABBITMQ_PASSWORD:-x}" http://localhost:15672/api/overview 2>/dev/null)
[ "$rc" = "200" ] && ok "RabbitMQ (painel) aceita o usuário do .env" || falha "RabbitMQ recusou o usuário do .env (HTTP $rc): confira RABBITMQ_USER/RABBITMQ_PASSWORD"

echo
[ "$RUIM" -eq 0 ] && echo "Tudo certo. Pode rodar os scripts." || echo "Corrija os itens FALHOU e rode de novo. Se persistir, envie esta saída."
exit "$RUIM"
