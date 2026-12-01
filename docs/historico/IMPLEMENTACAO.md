# Plano de implementação — Estacionamento com agendamento e QR code

> **Para o Claude Code.** Este documento é o roteiro para terminar a implementação do projeto descrito nos PRDs 01, 02 e 03 do grupo. Leia este arquivo inteiro antes de começar. Ele diz **em que ordem** trabalhar, **o que mudou** em relação aos PRDs e **como verificar** cada etapa. Os PRDs continuam sendo a referência de requisitos, contratos, tabelas e rotas.

---

## 0. Contexto

- **Disciplina:** Sistemas Distribuídos (FURB). O trabalho vale pelo comportamento distribuído: requisitos R1–R6 e cenários de falha F1–F8.
- **Defesa:** quarta, 25/11/2026. O professor escolhe um cenário de falha na hora, e o grupo provoca a falha ao vivo.
- **Código no Git público:** até 02/12/2026 (repositório `LcMartendal/smart-parking`).
- **Situação descrita nos PRDs (em 17/11):**
  - Contratos validados.
  - Parking Control (Python) com 13 testes passando.
  - Parking e Payment (Java) só com a sintaxe validada, nunca compilados com Maven.
  - Notification (NestJS) só com `npm install`.
  - O `docker compose up` nunca foi executado.
- **Diferença deste ambiente:** aqui há Docker, então tudo deve ser **executado de verdade**, não só validado estaticamente.

## 1. Regras de trabalho

1. **Leia os PRDs primeiro.** Procure `01-visao-e-requisitos.md`, `02-arquitetura-e-tecnologia.md` e `03-infraestrutura-execucao-testes-e-status.md` na raiz ou em `docs/`. Se não estiverem no repositório, peça ao usuário antes de seguir.
2. **Uma etapa por vez, na ordem deste documento.** Uma etapa só termina quando o seu critério de pronto foi **executado** e passou. Validação estática não basta.
3. **Prioridade é R1–R6 e F1–F8.** Funcionalidade de produto que não sustenta nenhum dos dois (interface web, telas de admin) fica para o fim (seção 9).
4. **Não troque tecnologia por conta própria.** Java 25, Spring Boot 4.1, NestJS 12, RabbitMQ 4 e Terraform são decisões do grupo. Se uma delas impedir o build e não houver correção razoável em ~30 min, pare e apresente ao usuário a alternativa (por exemplo, Java 21 com Spring Boot 3.5) com o motivo.
5. **Siga o padrão já testado.** O Parking Control é o único serviço validado. Use-o como referência de leitura de segredos, idempotência, outbox e reconexão ao escrever ou corrigir os outros.
6. **Commits pequenos**, um por etapa ou subetapa, com mensagem em português. Não faça push nem reescreva histórico sem pedir.
7. **Pergunte antes de ações destrutivas:** `docker compose down -v`, apagar arquivos do grupo, mudar contratos já validados.
8. **Ao fim de cada etapa**, diga ao usuário em poucas linhas o que foi feito, o que foi verificado e o que ficou pendente.

## 2. Ajustes já decididos em relação aos PRDs

Estes ajustes têm prioridade sobre o texto dos PRDs.

| # | Ajuste | Motivo |
|---|---|---|
| A1 | Adicionar `PRAZO_PAGAMENTO_SEG` ao Parking. Se definida, substitui `PRAZO_PAGAMENTO_MIN`. | O F7 do PRD (prazo de 1 min e latência de 90 s) deixa a demonstração lenta. Com 10 s de prazo e 15 s de latência, o F7 cabe em ~25 s. |
| A2 | Adicionar `NOTIFICATION_ATRASO_MS` ao Notification: espera antes do commit, só para abrir a janela do F2. Padrão 0. | Sem a espera, a réplica termina antes do `docker kill`. |
| A3 | Todos os consumidores usam **ack manual depois do commit** e `prefetch` configurável. Mensagem inválida recebe `nack` com `requeue=true`, para o `x-delivery-limit=3` contar e mandá-la à DLQ. Erro transitório também recebe `nack` com `requeue=true`. | Sustenta R1, F2 e F4. Um `reject` com `requeue=false` mandaria a mensagem direto à DLQ, sem as 3 tentativas que o F4 mostra. |
| A4 | O Payment processa cobranças **sem bloquear a fila inteira** durante a latência simulada (prefetch > 1 com processamento concorrente, ou listener concorrente do Spring AMQP). | Com prefetch 1, uma cobrança lenta do F7 trava todas as outras. |
| A5 | Os cenários F3 e F4 publicam pela **API HTTP de gerenciamento do RabbitMQ** (`POST /api/exchanges/%2F/estacionamento/publish`), não pela interface gráfica. | Precisam ser scripts repetíveis. |
| A6 | Toda linha de log inclui `service`, `replica` (hostname do contêiner), `correlationId`, `messageId` e `type`. | Permite seguir uma reserva pelos serviços e mostrar a divisão de carga no F8. |
| A7 | Parking Control continua com `create_all`; a decisão é documentada no README. Alembic só se sobrar tempo. | Não afeta R1–R6 nem F1–F8. |

## 3. Etapa 0 — Auditoria (curta, antes de escrever código)

**Objetivo:** saber o estado real do repositório, que pode ter mudado depois de 17/11.

- [ ] `git log --oneline -20` e `git status`.
- [ ] Comparar a árvore do repositório com o PRD 03, seção 5: o que existe, o que falta.
- [ ] Conferir as ferramentas: sistema operacional, `docker --version`, `docker compose version`. Se for Windows, rodar os scripts `.sh` pelo Git Bash ou WSL e dizer qual será usado.
- [ ] Verificar se `.env` existe. Se não existir, criar a partir de `.env.example`, com senhas geradas, e nunca o commitar.
- [ ] Conferir se as tags de imagem existem (`docker pull` de cada uma): `postgres:17-alpine`, `rabbitmq:4-management`, `hashicorp/terraform:1.9`, `maven:3.9-eclipse-temurin-25`, `eclipse-temurin:25-jre-alpine`, `node:22-alpine`, `python:3.13-slim`, `ministackorg/ministack:latest`, `nginx:alpine`.

**Pronto quando:** o usuário recebeu um resumo de 5 a 10 linhas com o estado real e qualquer bloqueio encontrado.

## 4. Etapa 1 — Infra sobe sozinha (MiniStack, Terraform, RabbitMQ, bancos)

**Objetivo:** subir a base antes dos serviços, para isolar erros de infraestrutura.

- [ ] `docker compose up -d ministack infra rabbitmq parking-db control-db payment-db notification-db`.
- [ ] `docker compose logs infra` mostra `terraform apply` concluído. Se falhar, corrigir `infra/*.tf`.
- [ ] Confirmar que o RabbitMQ carregou `rabbitmq/definitions.json`: exchanges, filas quorum, DLQs e bindings visíveis em `rabbitmqctl list_queues` ou na API de gerenciamento. Se `load_definitions` não funcionar, criar a topologia por um script idempotente.
- [ ] Rodar `./scripts/infra/verificar.sh` (criar ou corrigir se necessário). Ele deve checar bucket, os 7 segredos, as filas com DLQ e os 4 bancos.

**Pronto quando:** `verificar.sh` passa, com `docker compose down -v` + `up` feito uma vez para provar que a base recria do zero.

## 5. Etapa 2 — Build e execução dos serviços existentes

Ordem: Parking Control → Payment → Parking. Para cada um:

- [ ] `docker compose build <serviço>` e corrigir erros de compilação. Para o Java, esta é a primeira compilação real com Maven, então espere ajustes de dependências e de configuração do Spring Boot 4.1.
- [ ] Adicionar o serviço ao compose se faltar. Parking Control falta, segundo o PRD 03.
- [ ] Subir, conferir `GET /health` e checar no log que conectou ao banco, ao RabbitMQ e ao Secrets Manager.
- [ ] Aplicar A3, A4 e A6 onde ainda não estiverem.
- [ ] Rodar os testes que existirem (os 13 do Parking Control devem continuar passando).

**Pronto quando:** os três serviços sobem com `/health` OK e reconectam se o RabbitMQ for reiniciado (`docker compose restart rabbitmq`, sem reiniciar o serviço).

## 6. Etapa 3 — Notification (NestJS 12)

O serviço mais atrasado e o que sustenta R4, F2 e F8. Especificação no PRD 02.

- [ ] **Configuração:** variáveis de ambiente, leitura da senha do banco e da `estacionamento/jwt-key` no Secrets Manager, com retry e backoff até o MiniStack responder.
- [ ] **Banco (TypeORM):** tabelas `notificacao(id, usuario_id, agendamento_id, tipo, mensagem, criada_em)` e `mensagem_processada(message_id PK, processada_em)`, criadas por **migration** (`synchronize: false`).
- [ ] **Consumidor (amqplib):**
  - Filas `notification.agendamentos` e `notification.acessos`.
  - Validação do envelope e do payload pelos schemas de `contracts/` (Ajv).
  - Numa transação: inserir `mensagem_processada`, inserir `notificacao`, commit e então `ack` (A3). Duplicada → log “duplicada, ignorada” e `ack`.
  - `NOTIFICATION_ATRASO_MS` antes do commit (A2).
  - Reconexão com backoff exponencial de 1 s a 30 s. O processo nunca encerra por queda do broker.
  - Log com hostname da réplica (A6).
- [ ] **API:** `GET /api/notificacoes` com JWT HS256 (perfil USUARIO, só as próprias); `GET /health` com `{db, broker, replica}`.
- [ ] **Dockerfile** multi-stage com `node:22-alpine`.
- [ ] **Compose:** `deploy.replicas: 2`, sem `container_name` e sem porta fixa no host.
- [ ] **Testes:** pelo menos idempotência (mesmo `messageId` duas vezes → uma notificação), com `node:test`.

**Pronto quando:** as duas réplicas sobem, um evento publicado pela API de gerenciamento vira exatamente uma linha em `notificacao`, e o teste de idempotência passa.

## 7. Etapa 4 — Gateway e fluxo ponta a ponta

- [ ] Completar o nginx com as rotas do PRD 03, seção 1.3, exceto `/` (a interface fica para a seção 9). Rotas internas continuam fora.
- [ ] Criar `scripts/e2e.sh`, que faz o fluxo do PRD 03, seção 6.3, só com `curl` e `jq`:
  1. cadastro e login;
  2. agendamento (202 + `Location`);
  3. polling até `CONFIRMADO`;
  4. QR;
  5. entrada na catraca com uma imagem de exemplo em base64 e `X-Device-Key`;
  6. saída;
  7. novo agendamento e cancelamento, conferindo o reembolso.
- [ ] O script imprime `OK` ou `FALHOU` em cada passo e o estado final dos bancos relevantes.

**Pronto quando:** `docker compose down -v && docker compose up -d --build && ./scripts/e2e.sh` passa do zero.

## 8. Etapa 5 — Cenários de falha F1–F8

Cada cenário é um script em `scripts/cenarios/fN.sh`, todos com a mesma estrutura:

- prepara o ambiente, usando uma **janela de horário nova** a cada execução, para não depender de estado anterior;
- provoca a falha;
- espera o efeito;
- confere por SQL ou pela API de gerenciamento;
- imprime `OK` ou `FALHOU` com os números;
- restaura qualquer variável alterada.

Funções comuns ficam em `scripts/cenarios/lib.sh`: `login`, `nova_janela`, `publicar_raw`, `sql <banco> <consulta>` e `aguardar_estado`.

| # | Como provocar (com os ajustes) | Verificação automática |
|---|---|---|
| F1 | Recriar o payment com `BANCO_TAXA_FALHA=1`; criar 1 agendamento | Agendamento `CANCELADO`; `janela.ocupadas` volta ao valor anterior; notificação de cancelamento existe |
| F2 | `NOTIFICATION_ATRASO_MS=5000`; publicar um lote de 10 eventos; `docker kill` na réplica que logou o recebimento | Após a reentrega, `notificacao` tem exatamente 10 linhas novas e nenhuma duplicada |
| F3 | Publicar o mesmo evento (mesmo `messageId`) 5 vezes pela API de gerenciamento (A5) | 1 efeito; 1 linha em `mensagem_processada`; 4 “duplicada, ignorada” no log |
| F4 | Publicar um payload inválido e um JSON malformado | Ambos em `<fila>.dlq` depois de 3 tentativas; um agendamento normal em seguida chega a `CONFIRMADO` |
| F5 | Janela com capacidade 10 (recriar o parking com `VAGAS_POR_JANELA=10`, ou criar a janela com essa capacidade); 100 `POST /api/agendamentos` simultâneos | 10 respostas 202 e 90 respostas 409; `janela.ocupadas = 10` |
| F6 | Laço de agendamentos; `docker compose stop rabbitmq`; 30 s; `start` | Logs de reconexão com backoff; `outbox` com pendentes durante a queda e zero depois; todos os agendamentos em estado final |
| F7 | `PRAZO_PAGAMENTO_SEG=10` (A1) e latência de 15 s no Payment; 1 agendamento | `EXPIRADO` por volta de 10–15 s; depois `pagamento.estornado`; cobrança estornada no `payment-db` |
| F8 | `docker compose up -d --scale notification=3`; rajada de 30 agendamentos | Os 3 hostnames aparecem nos logs; total de notificações = total de eventos, sem duplicidade |

Além dos oito, escreva `scripts/cenarios/surpresa.md` com o procedimento e o resultado esperado para a queda do Parking, do Payment e do RabbitMQ. A regra geral: as mensagens acumulam na fila e são processadas quando o serviço volta.

- [ ] Salvar a saída de cada execução em `docs/evidencias/fN.txt`.

**Pronto quando:** com o ambiente recém-subido, os oito scripts rodam em sequência e todos imprimem `OK`.

## 9. Etapa 6 — Só depois de F1–F8 passarem

Em ordem de prioridade; pare onde o tempo acabar.

1. **Interface web mínima** (HTML + JS puro, servida pelo gateway em `/`): login, criar agendamento, ver o status, mostrar o QR e listar notificações. As telas de operador e admin só se sobrar tempo.
2. **Terraform demonstrável:** o `infra` aplica no `up` e `docker compose logs infra` mostra o sucesso (bônus de IaC).
3. **Versionamento de eventos** (bônus): `AgendamentoConfirmado` v2 com um campo novo; o Notification lê v1 e v2, e o Parking Control continua lendo a v1.
4. Alembic no Parking Control (A7).

## 10. Etapa 7 — Entrega

- [ ] README:
  - como subir e recriar do zero;
  - como rodar `e2e.sh` e cada cenário;
  - diagrama da arquitetura (o mermaid do PRD 02);
  - justificativas do broker e dos serviços de nuvem;
  - decisões (D-05, A1–A7).
- [ ] Tabela “R1–R6: onde está no código”, com caminho de arquivo e função, para os slides.
- [ ] `git log -p` sem `.env`, sem `terraform.tfstate` e sem segredos.
- [ ] Checklist do PRD 03, seção 9, todo marcado.

## 11. Se o tempo apertar

**Ordem de corte**, do primeiro ao último:

1. telas de operador e admin;
2. versionamento de eventos;
3. Alembic;
4. interface web inteira (a demonstração vira `curl` + scripts);
5. catraca com foto (a entrada continua, com foto opcional).

**Nunca cortar:** R1–R6, F1–F8, `docker compose up` do zero e o README de execução.

**Calendário de referência:**

| Data | Meta |
|---|---|
| sex 20 | Etapas 0–2 |
| sáb 21 | Etapas 3–4 |
| dom 22 – seg 23 | Etapa 5 completa |
| ter 24 | Etapa 6 no que couber, ensaio, congelamento às 18h |
| qua 25 | Defesa |
