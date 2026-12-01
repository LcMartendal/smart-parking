# Guia do grupo: entender o sistema e apresentar sem susto

Este guia é para quem **nunca estudou sistemas distribuídos**. Leia na ordem. A parte 1 explica as ideias com
exemplos do nosso estacionamento; a parte 2 mostra o código; da parte 3 em diante é o roteiro do dia da
apresentação, com os comandos prontos para copiar. A especificação oficial é o PRD v5 (`docs/prd/`).

> Regra de ouro da apresentação: **o professor avalia o comportamento quando algo falha**, não a regra de
> negócio. Saber explicar *por que* nada se perde e nada se duplica vale mais do que saber Java ou TypeScript.

---

## Sumário

- [Parte 1 — As ideias](#parte-1--as-ideias)
- [Parte 2 — O código](#parte-2--o-código)
- [Parte 3 — Preparar o computador](#parte-3--preparar-o-computador)
- [Parte 4 — Roteiro do dia](#parte-4--roteiro-do-dia)
- [Parte 5 — Cada cenário de falha (F1–F8)](#parte-5--cada-cenário-de-falha-f1f8)
- [Parte 6 — Recuperação, limpeza e nuvem](#parte-6--recuperação-limpeza-e-nuvem)
- [Parte 7 — Bônus](#parte-7--bônus)
- [Parte 8 — Falha surpresa](#parte-8--falha-surpresa)
- [Parte 9 — Perguntas que o professor pode fazer](#parte-9--perguntas-que-o-professor-pode-fazer)
- [Parte 10 — Quando algo dá errado](#parte-10--quando-algo-dá-errado)
- [Glossário](#glossário)

---

## Parte 1 — As ideias

### 1.1 O que o sistema faz (a história)

1. A Ana abre o site no celular, cria uma conta e **reserva uma vaga** para amanhã às 15h.
2. O sistema responde na hora "recebido", mas o pagamento ainda vai ser processado (o "banco" é lento).
3. Alguns segundos depois o pagamento é aprovado: a reserva fica **CONFIRMADA** e a Ana recebe um aviso.
4. A Ana gera um **QR code**. Amanhã, entre 15h e 16h, ela mostra o QR na **catraca**, que tira uma foto do
   carro, abre a cancela e registra a entrada. Na saída, mostra o QR de novo. (O QR só vale dentro da janela.)
5. Se ela desistir antes, pode **cancelar**: recebe 100% de volta se cancelar até 30 min depois da
   confirmação, 50% depois disso.
6. Se o banco **recusar** o pagamento, a reserva é cancelada e a vaga volta a ficar livre.
7. Se o banco **demorar demais** (passa do prazo), a reserva **expira**; se a aprovação chegar depois, o
   dinheiro é devolvido.
8. Todo dia de madrugada, uma função na nuvem (**Lambda**) apaga as fotos com mais de 90 dias.

### 1.2 Por que "distribuído"?

Em vez de um programa só, o sistema é dividido em **3 programas independentes** (os *microsserviços*), cada um
com o **seu próprio banco de dados**. O professor autorizou 3 serviços em 2 linguagens.

| Serviço | O que faz | Linguagem |
|---|---|---|
| **Parking** | Cadastro, login, reservas, **cobrança** (fala com o "banco" simulado), cancelamento, QR code | Java (Spring Boot) |
| **Parking Control** | A catraca: guarda a **pré-autorização** de cada reserva, valida o QR, registra entrada/saída, guarda a foto | Java (Spring Boot) |
| **Notification** | Gera os avisos para o usuário. Roda com **2 cópias** ao mesmo tempo | TypeScript (NestJS) |

Ninguém lê o banco de dados do outro. Eles conversam **mandando mensagens** por um "correio" chamado
**RabbitMQ**. A limpeza de fotos é uma **Lambda** em Python, que é um serviço da nuvem, não um microsserviço nosso.

### 1.3 O correio: RabbitMQ, eventos e filas

Pense no RabbitMQ como uma agência dos Correios:

- Um serviço **publica um evento** ("o agendamento X foi confirmado"). Evento é um fato que já aconteceu.
- O RabbitMQ entrega uma cópia para **cada fila interessada**. Cada serviço tem a sua fila (caixa postal).
- O serviço lê a mensagem **quando puder**. Se estiver desligado, a mensagem **espera na fila** (gravada em disco).

```mermaid
flowchart LR
  P[Parking] -- "agendamento.confirmado" --> X{{RabbitMQ}}
  X --> F1[fila control.agendamentos] --> PC[Parking Control]
  X --> F2[fila notification.agendamentos] --> N[Notification x2]
```

Esse é o **"evento com vários interessados"** que o enunciado pede: o Parking publica *uma vez* e dois serviços
recebem.

**Por que não chamar o outro serviço direto (HTTP)?** Porque, se o outro estiver fora do ar, a chamada falha e o
usuário vê erro. Com o correio, a mensagem espera e é entregue quando ele voltar.

### 1.4 O fluxo principal

```mermaid
sequenceDiagram
  actor Ana
  participant PK as Parking
  participant B as Banco simulado (dentro do Parking)
  participant MQ as RabbitMQ
  participant PC as Parking Control
  participant NT as Notification
  Ana->>PK: POST /api/agendamentos (reservar 15h)
  PK->>PK: reserva a vaga + cobrança PENDENTE + evento na outbox
  PK-->>Ana: 202 Accepted + id (ainda não pago)
  PK->>MQ: agendamento.criado
  MQ->>PC: cria a pré-autorização PENDENTE (catraca ainda não abre)
  PK->>B: worker cobra (fora de transação, pode demorar)
  B-->>PK: aprovado
  PK->>MQ: agendamento.confirmado
  MQ->>PC: pré-autorização vira CONFIRMADO
  MQ->>NT: gera o aviso
  Ana->>PK: GET /api/agendamentos/{id} → CONFIRMADO
```

### 1.5 Os problemas que o professor quer ver resolvidos

Num sistema distribuído, **tudo pode falhar a qualquer momento**: a rede, o correio, um serviço no meio do
trabalho. As soluções abaixo são o coração do trabalho (requisitos R1–R6).

#### Mensagem repetida → idempotência (R1)

O RabbitMQ garante entregar **pelo menos uma vez** (*at-least-once*), mas às vezes entrega **duas** (o serviço
processou, mas caiu antes de avisar "recebi"; o correio entrega de novo).

**Solução:** toda mensagem tem um `messageId` único. Cada consumidor tem uma tabela `mensagem_processada`. Ao
receber uma mensagem, ele grava o `messageId` **e** faz o trabalho **na mesma transação** do banco (as duas
coisas acontecem juntas ou nenhuma acontece). Se o `messageId` já está lá, a mensagem é repetida: o serviço
ignora e escreve no log `duplicada, ignorada`.

O **banco simulado** também é idempotente: cada cobrança vai com uma **chave** (o id da cobrança). Se a mesma
cobrança for enviada duas vezes, o banco devolve o mesmo resultado sem cobrar de novo (tabela `transacao_banco`).

> *Transação* = um pacote de operações no banco que é tudo-ou-nada. Se o programa morrer no meio, o banco desfaz
> o pacote inteiro.

#### Confirmar só depois de gravar → ack manual

O serviço só diz ao RabbitMQ "pode apagar, já tratei" (**ack**) **depois** de gravar no banco. Se morrer antes,
o RabbitMQ entrega a mensagem para outra cópia do serviço. Nada se perde (F2).

#### Gravar e publicar sem perder nada → outbox

O Parking precisa (1) gravar "confirmado" no banco e (2) publicar o evento. Se gravar e cair antes de publicar, o
evento se perde. **Solução (outbox):** o evento é gravado numa tabela `outbox` **na mesma transação** da
mudança. Um processo separado (o *relay*) publica e só marca "publicado" quando o RabbitMQ confirma o
recebimento (*publisher confirm*). Se o RabbitMQ estiver fora, os eventos esperam na outbox (F6).

#### Banco lento → worker fora de transação (R5)

O banco simulado pode demorar segundos. Se a espera ficasse dentro de uma transação, o banco de dados ficaria
travado. Então o Parking divide em passos:

1. **Criação:** uma transação reserva a vaga e cria a cobrança `PENDENTE`.
2. **Worker** (a cada 1 s): pega até 20 cobranças com `SELECT ... FOR UPDATE SKIP LOCKED` (duas threads nunca
   pegam a mesma) e marca como `ENVIADA_AO_BANCO`.
3. **Banco:** cada cobrança é enviada numa *thread virtual*, sem transação aberta.
4. **Resultado:** outra transação aplica o resultado (confirma, ou cancela e libera a vaga).
5. **Recuperação:** se o Parking cair no meio, a cobrança volta ao lote depois de 120 s; como o banco é
   idempotente, ninguém é cobrado duas vezes.

Latência e taxa de recusa vêm do `.env`: `BANCO_LATENCIA_MIN_MS`, `BANCO_LATENCIA_MAX_MS`, `BANCO_TAXA_FALHA`
(0.0 = nunca recusa, 1 = sempre).

#### Desfazer quando um passo falha → compensação entre dois serviços

A reserva atravessa **dois serviços**: o Parking (vaga + cobrança) e o Parking Control (pré-autorização). Não
existe "transação" que cubra dois bancos de dados. Então, quando um passo falha, cada serviço **desfaz o seu
pedaço** (a **compensação**):

| O que deu errado | No Parking | No Parking Control |
|---|---|---|
| Banco recusou o pagamento (F1) | cancela e **libera a vaga** | pré-autorização `PENDENTE` → `CANCELADO` |
| Pagamento não chegou no prazo | **expira** e libera a vaga | pré-autorização → `EXPIRADO` |
| Pagamento chegou **depois** da expiração (F7) | pede **estorno integral** | continua `EXPIRADO` |
| Usuário cancelou | pede estorno de 100% ou 50% | pré-autorização → `CANCELADO` |

#### Duas pessoas pegando a última vaga → concorrência (R2)

Se 100 pessoas tentam reservar ao mesmo tempo uma janela com 10 vagas, o sistema **não pode** vender 11. O jeito
ingênuo ("leio quantas vagas tem; se tiver, reservo") falha: dois leem "1 vaga" ao mesmo tempo. **Solução:** uma
única instrução que confere e reserva ao mesmo tempo:

```sql
update janela set ocupadas = ocupadas + 1 where inicio = ? and ocupadas < capacidade
```

O banco executa uma de cada vez; quando chega a 10, as próximas recebem **409 (lotado)**. Há ainda uma regra no
banco (`check ocupadas <= capacidade`) e, na catraca, um índice que impede duas sessões abertas da mesma reserva.

#### Responder rápido → API assíncrona (R3)

O Parking responde na hora **202 Accepted** com o `id`; o site consulta `GET /api/agendamentos/{id}` a cada 3 s.

#### Várias cópias → consumidores concorrentes (R4)

O Notification roda com **2 réplicas** lendo a **mesma fila**; o RabbitMQ divide as mensagens. A idempotência
garante um único aviso mesmo se as duas pegarem a mesma mensagem.

**Ordenação:** a mensagem 2 pode terminar antes da 1. Nosso sistema **não depende da ordem**: as mudanças de
status só acontecem a partir do status certo (`where status = ...`); a pré-autorização nunca volta de
"cancelado" para "confirmado"; se o "confirmado" chegar antes do "criado", ela nasce direto confirmada.

#### Correio fora do ar → reconexão (R6)

Se o RabbitMQ cair, os serviços **não morrem**: continuam atendendo, guardam os eventos na outbox e tentam
reconectar (esperando 1 s, 2 s, 4 s… até 30 s — o *backoff*).

#### Mensagem estragada → DLQ (F4) e erro passageiro → repete (RN-16)

- Mensagem **inválida** (conteúdo errado): o consumidor tenta **3 vezes** e manda para a fila de mensagens
  mortas (**DLQ**). As outras seguem normalmente.
- **Erro passageiro** (o banco de dados caiu): o consumidor **repete ali mesmo**, esperando 0,5 s, 1 s, 2 s… até
  30 s, até dar certo. Uma mensagem boa nunca vai para a DLQ por causa disso.

> Detalhe que vale citar: no RabbitMQ 4, devolver a mensagem para a fila **não conta** como tentativa (medimos:
> 10 mil reentregas sem chegar à DLQ). Por isso **cada serviço conta as tentativas** e, na terceira, rejeita.

#### Processo que morre ou trava → reinício automático (RB-01 a RB-05)

- Processo **morreu**: o Docker religa o contêiner sozinho (`restart: unless-stopped`).
- Processo **travou** (vivo, mas não responde): o *health check* falha e o contêiner **autoheal** o reinicia.
- O RabbitMQ também volta sozinho, e os consumidores reconectam.

### 1.6 A nuvem (MiniStack) e o Terraform

O **MiniStack** imita a AWS no computador. O **Terraform** é um arquivo que descreve a infraestrutura; ao subir o
sistema, um contêiner roda o Terraform e cria tudo sozinho (pasta `infra/`).

| Serviço de nuvem | Para quê |
|---|---|
| **S3** | Fotos dos carros |
| **Secrets Manager** | Senhas dos bancos e chaves do JWT, do QR e da catraca (nada fica no código) |
| **Lambda** | Função em Python que apaga fotos antigas do S3 |
| **EventBridge** | "Despertador" que dispara a Lambda todo dia às 06:00 UTC |
| **IAM** | Permissões mínimas: a Lambda só lista e apaga fotos; as instâncias só leem os segredos e usam o bucket |
| **EC2 (simulada)** | Cada unidade (edge, parking, control, notification, rabbitmq) é declarada como uma instância |
| **RabbitMQ** (contêiner) | O correio |

> **Seja honesto na apresentação:** o MiniStack guarda as EC2 **só como registro** — não existe máquina virtual.
> Quem executa cada unidade é o Docker Compose (um *perfil* por unidade). Isso está declarado no PRD v5.

### 1.7 Outras peças

- **Docker / docker compose:** cada serviço roda numa "caixinha" (contêiner); `docker compose up` liga tudo.
- **Gateway (nginx):** a porta de entrada única (`http://localhost:8080`).
- **JWT:** o "crachá" do login. **QR code:** outro crachá assinado (com outra chave) que diz "agendamento X, vale
  das 15h às 16h".
- **Health check (`/health`):** cada serviço diz se está bem (banco ok? correio ok?).
- **Contratos (`contracts/`):** o formato de cada mensagem (JSON Schema), com o envelope `messageId`,
  `correlationId`, `type`, `version`, `occurredAt`, `payload`.
- **correlationId:** acompanha a reserva por todos os serviços; procurar esse número nos logs mostra a história toda.

---

## Parte 2 — O código

### 2.1 As pastas

```
contracts/        formato das mensagens (JSON Schema)
infra/            Terraform: S3, segredos, Lambda, EventBridge, IAM, VPC, EC2 simuladas
lambda/limpeza/   a Lambda de limpeza de fotos (+ teste)
rabbitmq/         filas, DLQs e ligações (definitions.json) + criação do usuário (iniciar.sh)
gateway/          nginx: qual endereço vai para qual serviço
web/              o site (HTML + JavaScript puro)
parking/          serviço Java (+ src/test)
parking-control/  serviço Java (+ src/test)
notification/     serviço TypeScript (+ test/)
scripts/          e2e, testes, verificação, deploy por unidade, autoescala, cenários
docs/             PRD v5, este guia e as evidências (docs/evidencias/)
```

### 2.2 Onde está cada coisa (para apontar na apresentação)

`backend/parking/...` = `backend/parking/src/main/java/br/furb/estacionamento/parking`;
`control/...` = `backend/parking-control/src/main/java/br/furb/estacionamento/control`.

| Requisito | Arquivo | O que mostrar |
|---|---|---|
| **R1** idempotência | `control/.../dominio/Projecao.java` (`aplicar`) + `infra/Outbox.java` (`registrarProcessada`) | `insert into mensagem_processada ... on conflict do nothing` na mesma transação do efeito |
| R1 no TypeScript | `backend/notification/src/processamento.ts` (`processar`) | mesmo padrão |
| R1 no banco simulado | `backend/parking/.../banco/BancoSimulado.java` | resultado guardado pela chave |
| **R2** vagas | `backend/parking/.../dominio/AgendamentoService.java` (`criar`) | `update janela ... where ocupadas < capacidade` |
| R2 cobranças | `backend/parking/.../dominio/CobrancaWorker.java` (`pegarLote`) | `for update skip locked` |
| R2 catraca | `backend/parking-control/src/main/resources/db/migration/V1__esquema.sql` | índice `ux_sessao_aberta` |
| **R3** 202 | `backend/parking/.../web/ApiController.java` (`criar`) | `ResponseEntity.accepted()` com `Location` |
| **R4** réplicas | `docker-compose.yml` (`notification`, `replicas: 2`) | as duas na mesma fila |
| **R5** banco instável | `backend/parking/.../banco/BancoSimulado.java` + `CobrancaWorker.java` | latência/recusa do ambiente; espera fora de transação |
| **R6** reconexão | `backend/notification/src/consumidor.ts` (`conectarComBackoff`), `control/.../infra/RabbitConfig.java` | backoff 1 s a 30 s |
| Outbox | `backend/parking/.../infra/OutboxRelay.java` | publica e só marca depois do *publisher confirm* |
| Compensação | `AgendamentoService.java` (`aplicarCobranca`, `expirarVencidos`) + `control/.../dominio/Projecao.java` | os dois lados desfeitos |
| 3 tentativas → DLQ | `control/.../infra/Tentativas.java`, `backend/notification/src/tentativas.ts` | contagem por `messageId` |
| Erro passageiro (RN-16) | `control/.../dominio/AgendamentosListener.java`, `backend/notification/src/consumidor.ts` | laço com espera crescente |
| Filas e DLQs | `rabbitmq/definitions.json` | `quorum`, `x-delivery-limit: 3`, `x-dead-letter-exchange` |
| Lambda | `lambda/limpeza/handler.py`, `infra/lambda.tf`, `infra/eventbridge.tf` | apaga só `fotos/` antigas |
| EC2 simulada | `infra/ec2.tf`, `scripts/deploy-unidade.sh` | 5 instâncias + deploy por unidade |
| Reinício | `docker-compose.yml` (`restart`, `autoheal`) | RB-01, RB-02 |

### 2.3 Os estados

**Reserva (Parking):**

```mermaid
stateDiagram-v2
  [*] --> AGUARDANDO_PAGAMENTO: reserva (202)
  AGUARDANDO_PAGAMENTO --> CONFIRMADO: cobrança aprovada
  AGUARDANDO_PAGAMENTO --> CANCELADO: cobrança recusada (F1)
  AGUARDANDO_PAGAMENTO --> EXPIRADO: prazo passou (F7)
  CONFIRMADO --> CANCELAMENTO_SOLICITADO: usuário cancela
  CANCELAMENTO_SOLICITADO --> CANCELADO: estorno feito
```

**Cobrança (Parking):** `PENDENTE` → `ENVIADA_AO_BANCO` → `APROVADA` ou `RECUSADA`; `APROVADA` →
`ESTORNO_PENDENTE` → `ESTORNADA` (cancelamento ou aprovação tardia).

**Pré-autorização (Parking Control):** `PENDENTE` → `CONFIRMADO`; `PENDENTE`/`CONFIRMADO` → `CANCELADO` ou `EXPIRADO`.

### 2.4 As mensagens (eventos)

| Evento | Quem publica | Quem recebe |
|---|---|---|
| `AgendamentoCriado` | Parking | Parking Control |
| `AgendamentoConfirmado` (v2) / `AgendamentoCancelado` / `AgendamentoExpirado` | Parking | Parking Control **e** Notification |
| `EntradaRegistrada` / `SaidaRegistrada` | Parking Control | Notification |

### 2.5 Os testes

`./scripts/testes.sh` roda tudo e imprime `OK`/`FALHOU`:

| Suíte | Tipo | O que cobre |
|---|---|---|
| Parking (JUnit) | unitário + integração com PostgreSQL real | JWT, regras, criação, 30 reservas simultâneas em 10 vagas, cobrança aprovada/recusada, F7, reembolso 100% e 50%, QR, idempotência do banco, `SKIP LOCKED` |
| Parking Control (JUnit) | unitário + integração com PostgreSQL e S3 reais | QR dentro/fora da janela, chave da catraca, contratos e versões, pré-autorização, duplicadas, ordem, entrada/saída, foto no S3, foto apagada → 404, falha no S3, abertura manual, CQRS, limpeza |
| Notification (node:test) | integração com o banco real | idempotência (inclusive concorrente), contratos, horário local, versões |
| Lambda (pytest) | integração com o S3 do MiniStack | retenção e prefixo `fotos/` |

---

## Parte 3 — Preparar o computador

Faça isso **antes** do dia, no computador da apresentação.

1. **Windows:** PowerShell **como administrador**: `wsl --install --no-distribution`. Reinicie.
2. Instale o **Docker Desktop**, abra e espere "Engine running".
3. Instale o **Git** (traz o *Git Bash*, onde os scripts rodam).
4. Instale o **jq**: `winget install jqlang.jq` (Linux: `sudo apt install jq`).
5. Baixe o projeto e crie o `.env`:

   ```bash
   git clone <url-do-repositório>
   cd <pasta-do-projeto>
   cp .env.example .env      # troque as senhas "troque-..." por quaisquer senhas
   ```

6. **Ensaie** (Parte 4) pelo menos uma vez. A primeira subida baixa imagens e o provedor do Terraform (10–15 min).

> Todos os comandos são para o **Git Bash** (Windows) ou terminal (Linux/macOS), dentro da pasta do projeto.

---

## Parte 4 — Roteiro do dia

### 4.1 Uma hora antes

```bash
docker compose up -d --build
docker compose up infra               # garante que o MiniStack tem tudo (ele perde o estado ao reiniciar)
./scripts/infra/verificar.sh          # tem que terminar com "RESULTADO: OK"
./scripts/e2e.sh                      # fluxo completo; "RESULTADO: OK"
```

Se algo falhar, veja a [Parte 10](#parte-10--quando-algo-dá-errado).

Deixe abertos:

| O quê | Onde |
|---|---|
| O site | http://localhost:8080 |
| Painel do RabbitMQ | http://localhost:15672 — `RABBITMQ_USER` / `RABBITMQ_PASSWORD` do `.env` |
| Logs | `docker compose logs -f --tail 20 parking parking-control notification` |
| Um terminal livre | — |

Logins do site (no `.env`): admin `ADMIN_EMAIL`/`ADMIN_SENHA`; operador `OPERADOR_EMAIL`/`OPERADOR_SENHA`; usuário
comum: crie na tela de cadastro.

### 4.2 Ordem sugerida (≈15 min)

1. **História** (1.1) — 1 min.
2. **Arquitetura** — diagrama do README: 3 serviços, 2 linguagens, um banco por serviço, RabbitMQ, MiniStack.
   Justifique cada serviço de nuvem (1.6) e diga o que é simulado (EC2) — 2 min.
3. **Fluxo pelo site** — reserva, status mudando sozinho (R3), aviso, QR; entre como **operador** e mostre a lista
   do dia — 3 min.
4. **R1–R6 no código** — tabela 2.2 — 4 min.
5. **O cenário que o professor escolher** (Parte 5) — 3 min.
6. **Bônus e nuvem** (Partes 6 e 7) — 2 min.

### 4.3 Comandos úteis

```bash
# status das reservas e das cobranças
docker compose exec parking-db psql -U parking -c "select status, count(*) from agendamento group by status"
docker compose exec parking-db psql -U parking -c "select status, count(*) from cobranca group by status"
# pré-autorizações no Parking Control
docker compose exec control-db psql -U control -c "select status, count(*) from agendamento_projetado group by status"
# seguir uma reserva por todos os serviços (correlationId do log)
docker compose logs parking parking-control notification | grep <correlationId>
# saúde
curl http://localhost:8080/health/parking
curl http://localhost:8080/health/parking-control
curl http://localhost:8080/health/notification
```

---

## Parte 5 — Cada cenário de falha (F1–F8)

O professor escolhe **um** e pede para provocar **ao vivo**. Cada um tem um script que faz tudo e confere
(`OK`/`FALHOU`). Rode o script e explique mostrando os logs e o painel do RabbitMQ; se ele pedir "na mão", use os
comandos manuais. Resultados de uma execução completa: `docs/evidencias/`.

### F1 — Compensação (banco recusa tudo)

- **Script:** `./scripts/cenarios/f1.sh`
- **Na mão:**
  ```bash
  BANCO_TAXA_FALHA=1 docker compose up -d --no-deps parking   # banco simulado recusa tudo
  # reserve pelo site → em segundos a reserva vira CANCELADO
  docker compose up -d --no-deps parking                      # volta ao normal
  ```
- **O que dizer:** "A reserva atravessou dois serviços. O banco recusou: o Parking cancelou e devolveu a vaga, e o
  Parking Control desfez a pré-autorização (`PENDENTE` → `CANCELADO`). Nada foi cobrado, então não há estorno. O
  usuário recebeu o aviso."
- **O que mostrar:** `agendamento` `CANCELADO` no parking-db **e** `agendamento_projetado` `CANCELADO` no control-db.

### F2 — Serviço morre no meio do trabalho

- **Script:** `./scripts/cenarios/f2.sh`
- **Na mão:**
  ```bash
  NOTIFICATION_ATRASO_MS=5000 docker compose up -d --no-deps notification
  # faça reservas; nos logs, veja qual réplica recebeu ("recebida")
  docker kill <nome-da-réplica>          # ex.: estacionamento-notification-1
  docker compose up -d --no-deps notification
  ```
- **O que dizer:** "A réplica morreu antes do commit e do ack. O banco desfez a transação e o RabbitMQ entregou a
  mensagem para a outra réplica: um aviso por evento, nenhum perdido, nenhum duplicado."

### F3 — Mensagem duplicada

- **Script:** `./scripts/cenarios/f3.sh` (publica a mesma mensagem 5 vezes).
- **O que dizer:** "As 5 cópias têm o mesmo `messageId`; a primeira gravou o efeito, as outras 4 foram ignoradas."

### F4 — Mensagem venenosa

- **Script:** `./scripts/cenarios/f4.sh` (payload inválido e JSON quebrado em `agendamento.criado`).
- **O que dizer:** "O Parking Control tentou 3 vezes (`tentativa=1/3`, `2/3`, `3/3` no log) e mandou para a
  `control.agendamentos.dlq`. Uma reserva normal logo depois foi confirmada: a fila não travou."

### F5 — Corrida pela última vaga

- **Script:** `./scripts/cenarios/f5.sh` (10 vagas, 100 pedidos simultâneos).
- **O que dizer:** "Exatamente 10 receberam 202 e 90 receberam 409. A reserva é um único `UPDATE` que confere e
  incrementa ao mesmo tempo."

### F6 — RabbitMQ fora do ar por 30 s

- **Script:** `./scripts/cenarios/f6.sh`
- **Na mão:**
  ```bash
  docker compose stop rabbitmq
  # reserve pelo site: continua respondendo 202!
  curl http://localhost:8080/health/parking          # "broker":"DOWN", mas "status":"UP"
  docker compose exec parking-db psql -U parking -c "select count(*) from outbox where publicado_em is null"
  docker compose start rabbitmq
  ```
- **O que dizer:** "Os serviços não caíram: guardaram os eventos na outbox. Quando o RabbitMQ voltou, todos
  reconectaram sozinhos e a outbox esvaziou."

### F7 — Resposta atrasada

- **Script:** `./scripts/cenarios/f7.sh` (prazo de 10 s e banco simulado com 15 s).
- **O que dizer:** "A reserva expirou em 10 s, liberou a vaga e a pré-autorização virou `EXPIRADO`. A aprovação
  chegou aos 15 s; como a reserva já estava expirada, o Parking não confirmou: pediu estorno integral
  (`EXPIRACAO_TARDIA`). A cobrança terminou `ESTORNADA`."

### F8 — 3 réplicas

- **Script:** `./scripts/cenarios/f8.sh`
- **Na mão:** `docker compose up -d --no-deps --scale notification=3 notification` (volte com `=2`).
- **O que dizer:** "O RabbitMQ divide as mensagens entre as réplicas; cada aviso foi gravado uma vez só."

---

## Parte 6 — Recuperação, limpeza e nuvem

### Reinício automático — `./scripts/cenarios/rb-recuperacao.sh`

| # | O que o script faz | O que dizer |
|---|---|---|
| RB-01 (real) | mata o processo do Parking (como um crash) | "O Docker religou sozinho (`restart: unless-stopped`)" |
| RB-02 (real) | congela o processo do Parking Control (vivo, mas sem responder) | "O health check falhou e o `autoheal` reiniciou o contêiner" |
| RB-05 (real) | mata o RabbitMQ | "O broker voltou sozinho e os consumidores reconectaram; uma reserva depois disso passa normalmente" |
| RB-04 (simulado) | `terraform apply -replace` da instância ec2-parking + `deploy-unidade.sh parking` | "O registro da instância foi recriado e a unidade reimplantada. É simulado: o MiniStack não roda EC2" |
| RB-03 (simulado) | — (manual) | Reinicie o Docker Desktop: tudo volta sozinho. Depois rode `docker compose up infra` |

> Não use `docker kill` para mostrar reinício automático: o Docker trata como parada manual e **não** religa. O
> script manda o sinal de fora do contêiner, como um crash de verdade.

### Limpeza de fotos — `./scripts/cenarios/lambda-limpeza.sh`

Mostra: uma entrada real gera foto no S3 → a Lambda é invocada e apaga a foto → a foto da nota responde **404**
(e não erro 500), e a nota continua até o job do serviço (RF-20, RN-19) → uma regra temporária do EventBridge
dispara a Lambda **sozinha** em até 1 minuto.

### Infraestrutura — `./scripts/infra/verificar.sh`

Confere bucket, 6 segredos, Lambda, regra e alvo do EventBridge, papéis IAM, as 5 EC2 simuladas, filas e DLQs, os
3 bancos, os serviços saudáveis, o rótulo `ec2` de cada contêiner e o `autoheal`.

---

## Parte 7 — Bônus

Cada bônus vale até 0,2 **se for demonstrado**.

| Bônus | Como demonstrar | O que dizer |
|---|---|---|
| **Terraform** | ⚠️ apaga os dados de teste: `docker compose down -v`, `docker compose up -d`, `docker compose logs infra` ("Apply complete") | "Tudo foi recriado do zero por código: S3, segredos, Lambda, EventBridge, IAM e EC2" |
| **Versionamento de eventos** | `./scripts/cenarios/bonus-versionamento.sh` | "`AgendamentoConfirmado` v2 = v1 + `valor`. O Parking publica v2; o Parking Control só conhece a v1 e lê os campos que conhece (*leitor tolerante*); o Notification entende as duas. Regra: versão nova só acrescenta campos" |
| **Autoescala** | `./scripts/cenarios/bonus-autoescala.sh` (≈1 min) | "O script olha a fila e calcula réplicas = mensagens ÷ 20, entre 2 e 5: a fila encheu, subiu para 5, esvaziou, voltou para 2, sem duplicidade" |
| **CQRS** | entre como operador; depois `docker compose stop parking` e recarregue a tela | "O Parking só recebe comandos. A lista do operador vem do modelo de leitura do Parking Control, montado pelos eventos, já com entrada e saída. Continua funcionando com o Parking fora do ar. Custo: pode ficar alguns milissegundos atrasada (consistência eventual)" |

---

## Parte 8 — Falha surpresa

O professor pode derrubar algo e perguntar **antes** o que vai acontecer. Detalhes em
`scripts/cenarios/surpresa.md`. A regra para responder:

> "As mensagens para o serviço derrubado **ficam esperando na fila dele**. Quem publica continua funcionando
> porque grava na outbox. Quando o serviço volta, ele processa tudo uma vez só."

| Derrubar (`docker compose stop <serviço>`) | Previsão |
|---|---|
| `parking` | Login e reservas param (502). Catraca e tela do operador **continuam**. Cobranças pendentes retomam quando ele volta |
| `parking-control` | Catraca e tela do operador param. Reservas continuam. Eventos esperam na fila |
| `rabbitmq` | É o F6: todos continuam, outbox acumula, reconexão automática |
| `notification` | Nada no fluxo principal muda; avisos chegam quando ele voltar |
| um banco (`control-db`) | O serviço responde 503 no `/health`; as mensagens não vão para a DLQ (repetição, RN-16) |
| `ministack` | Fotos falham, mas a entrada segue (`PENDENTE_FOTO`). Ao voltar, rode `docker compose up infra` |

---

## Parte 9 — Perguntas que o professor pode fazer

**Por que só 3 serviços?** Autorizado pelo professor. O pagamento ficou dentro do Parking atrás de uma interface
(`BancoAdapter`); a transação distribuída continua existindo, entre o Parking e o Parking Control
(pré-autorização).

**Por que RabbitMQ e não SQS/Kafka?** DLQ e limite de tentativas nativos, roteamento por tópico e painel visual.
Kafka seria operação demais; SQS deixaria o roteamento menos visível.

**A EC2 é de verdade?** Não. O MiniStack só guarda o registro; o Docker Compose executa cada unidade. O Terraform
é o mesmo que criaria as instâncias numa AWS real.

**O que garante que ninguém é cobrado duas vezes?** O banco simulado é idempotente pela chave da cobrança; a
cobrança é única por agendamento (`unique`); o worker usa `SKIP LOCKED`.

**E se o Parking cair no meio de uma cobrança?** Ela fica `ENVIADA_AO_BANCO`; depois de 120 s volta ao lote e é
reenviada com a mesma chave, e o banco devolve o resultado já gravado.

**Por que não uma transação distribuída (2PC)?** Trava os dois bancos enquanto espera o outro serviço; a
compensação mantém cada serviço independente.

**O QR pode ser falsificado?** Não: é assinado com uma chave só do Parking e do Parking Control (Secrets Manager)
e só vale dentro da janela reservada.

**Por que a Lambda não apaga as notas?** Ela só tem acesso ao S3 (menor privilégio). As linhas são apagadas pelo
job diário de cada serviço.

---

## Parte 10 — Quando algo dá errado

| Sintoma | O que fazer |
|---|---|
| Serviços presos em "starting" depois de reiniciar o PC | `docker compose up infra` (o MiniStack perdeu bucket e segredos; o Terraform recria) |
| `docker compose up` diz que a porta 8080 / 5672 / 15672 / 4566 está em uso | Feche o programa que usa a porta |
| Um serviço `unhealthy` | `docker compose logs <serviço> --tail 50`; espere 1 min e rode `docker compose up -d` |
| `infra` saiu com erro | `docker compose logs infra`; rode `docker compose up infra` de novo (é seguro repetir) |
| Script diz `jq não encontrado` / `crie o .env` | Instale o jq / `cp .env.example .env` |
| A catraca recusa o QR com 403 | O QR só vale **dentro** da janela. Reserve a próxima hora cheia e espere começar (o `e2e.sh` simula isso no banco) |
| Ficou tudo bagunçado | `docker compose down` e `docker compose up -d` (mantém os dados). Último recurso: `docker compose down -v` (apaga tudo) |

---

## Glossário

| Termo | Em uma frase |
|---|---|
| **Microsserviço** | Programa pequeno e independente, com seu próprio banco |
| **Broker / mensageria** | O "correio" (RabbitMQ) que guarda e entrega mensagens |
| **Evento** | Mensagem que conta um fato que já aconteceu |
| **Fila** | Caixa postal de um serviço dentro do broker |
| **Ack** | O aviso "já tratei, pode apagar" |
| **At-least-once** | Entrega "pelo menos uma vez" — pode chegar repetida |
| **Idempotência** | Fazer duas vezes dá o mesmo resultado que fazer uma |
| **Chave de idempotência** | Identificador enviado ao banco para ele reconhecer um pedido repetido |
| **Transação** | Grupo de operações no banco que acontece inteiro ou não acontece |
| **Outbox** | Tabela onde o evento é gravado junto com a mudança, para ser publicado depois |
| **Worker** | Tarefa que roda em segundo plano (aqui, a que fala com o banco simulado) |
| **SKIP LOCKED** | "Pegue as linhas livres e pule as que outro já pegou" |
| **Compensação** | Ação que desfaz um passo quando outro falha |
| **Pré-autorização** | Registro no Parking Control que nasce `PENDENTE` e só libera a catraca quando vira `CONFIRMADO` |
| **DLQ** | Fila para onde vão as mensagens que falharam várias vezes |
| **Réplica** | Uma cópia a mais do mesmo serviço rodando ao mesmo tempo |
| **Backoff** | Esperar cada vez mais entre tentativas |
| **202 Accepted** | "Recebi, ainda estou processando" |
| **Projeção / modelo de leitura** | Cópia dos dados montada a partir de eventos, para responder consultas |
| **CQRS** | Separar quem muda os dados de quem responde as consultas |
| **Versionamento** | Mudar o formato de uma mensagem sem quebrar quem usa o antigo |
| **Autoescala** | Aumentar ou diminuir réplicas conforme a carga |
| **Autoheal** | Contêiner que reinicia os outros quando ficam travados |
| **Lambda** | Função na nuvem que roda sob demanda, sem servidor para manter |
| **EventBridge** | Serviço que dispara ações em horários (como um cron) |
| **EC2** | Máquina virtual da AWS (aqui, só simulada como registro) |
| **IAM** | Sistema de permissões da AWS |
| **Terraform** | Cria a infraestrutura a partir de um arquivo de texto |
| **MiniStack** | Imita a AWS no computador local |
| **Health check** | Endereço `/health` que diz se o serviço está bem |
