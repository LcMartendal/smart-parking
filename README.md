# Estacionamento com agendamento e acesso por QR code

Trabalho final de Sistemas Distribuídos (FURB), prof. Gabriel Castellani de Oliveira.
Grupo: Luiz C. Martendal, Fabian Formento, Guilherme B. Hansen, Lucas Visconti e Venâncio D. Cassua.

Especificação: **PRD v5** em [`docs/prd/`](docs/prd/). Três microsserviços em duas linguagens (Java e
TypeScript), com autorização do professor. A limpeza de fotos é uma função Lambda (Python), que é serviço de nuvem.

O usuário agenda uma vaga para uma janela de 1 hora pelo navegador. O Parking reserva a vaga e cobra
antecipadamente pelo banco simulado (lento e instável) que fica dentro dele. O Parking Control cria uma
pré-autorização do acesso. Com o pagamento aprovado, o agendamento é confirmado e o QR code fica disponível;
na catraca, o QR é validado, a entrada é registrada e uma foto da frente do carro vai para o S3. Se a cobrança
falha ou o prazo vence, a reserva e a pré-autorização são desfeitas. Cada etapa gera uma notificação. Uma Lambda,
disparada todo dia pelo EventBridge, apaga as fotos antigas.

| Elemento exigido | Onde está |
|---|---|
| Transação distribuída com compensação | A reserva no Parking e a pré-autorização no Parking Control são desfeitas juntas quando a cobrança é recusada (F1) ou o agendamento expira (F7). O cancelamento atravessa os dois serviços |
| Dependência lenta ou instável | Banco simulado dentro do Parking (`BancoAdapter` → `BancoSimulado`), com latência e taxa de recusa por variável de ambiente |
| Evento com vários interessados | `agendamento.confirmado`, `.cancelado` e `.expirado` são consumidos pelo Parking Control **e** pelo Notification |

**Para o grupo e para a apresentação:** [`docs/GUIA-DO-GRUPO.md`](docs/GUIA-DO-GRUPO.md) explica os conceitos do
zero, o código e o roteiro do dia com os comandos prontos.

## Arquitetura

```mermaid
flowchart LR
  Celular[Navegador do celular] --> EDGE
  Catraca[Catraca] --> EDGE
  subgraph MS [MiniStack sa-east-1: cada unidade é uma EC2 simulada]
    EDGE[ec2-edge: gateway nginx + interface :8080]
    EDGE --> PK[ec2-parking: Parking Java 25 + banco simulado]
    EDGE --> PC[ec2-control: Parking Control Java 25]
    EDGE --> NT[ec2-notification: Notification TS x2]
    PK --> MQ{{ec2-rabbitmq: RabbitMQ 4}}
    PC <--> MQ
    MQ --> NT
    PK --- DB1[(parking-db)]
    PC --- DB2[(control-db)]
    NT --- DB3[(notification-db)]
  end
  PC --> S3[(S3: fotos)]
  PK -. segredos .-> SM[(Secrets Manager)]
  PC -. segredos .-> SM
  NT -. segredos .-> SM
  EB[EventBridge: cron diário] --> LB[Lambda limpeza Python 3.13] --> S3
```

Serviços não se chamam por HTTP: toda comunicação entre eles passa pelo RabbitMQ. O gateway é o único ponto de
entrada. Cada serviço tem o próprio PostgreSQL, e nenhum lê o banco de outro.

| Serviço | Linguagem | Responsabilidade | Publica | Consome |
|---|---|---|---|---|
| `parking` | Java 25, Spring Boot 4.1 | Login (JWT), agendamento, cobrança interna (banco simulado + worker), saga, cancelamento, expiração, QR | `agendamento.criado`, `.confirmado`, `.cancelado`, `.expirado` | nenhuma fila |
| `parking-control` | Java 25, Spring Boot 4.1 | Pré-autorização (projeção), catraca, QR, sessões, fotos (S3), notas, abertura manual, consultas do operador | `acesso.entrada-registrada`, `acesso.saida-registrada` | `control.agendamentos` |
| `notification` | TypeScript, NestJS 12 (2 réplicas) | Avisos ao usuário e lista de notificações | — | `notification.agendamentos`, `notification.acessos` |
| `gateway` | nginx | Único ponto de entrada; serve a interface web em `/` | — | — |
| Lambda `estacionamento-limpeza-fotos` | Python 3.13 (serviço de nuvem) | Apaga fotos antigas no S3 | — | gatilho do EventBridge |

### Serviços de nuvem (MiniStack, região sa-east-1)

| Categoria | Serviço | Por que este | Alternativa descartada |
|---|---|---|---|
| Mensageria | RabbitMQ 4 em contêiner | Roteamento por tópico, filas quorum com DLQ, publisher confirms. Deixa F4 (DLQ) e F6 (reconexão + outbox) diretos de mostrar | SQS/SNS: o DLQ e o roteamento ficam menos visíveis. Kafka: operação demais para o escopo |
| Armazenamento | S3 | Fotos fora do banco | Disco local: não escala com réplicas |
| Segredos | Secrets Manager | Chaves de JWT, QR e dispositivo geradas pelo Terraform; senhas dos bancos fora do código | Variáveis em texto: fere a regra de segredos |
| Computação | Lambda (+ EC2 simulada) | Limpeza sob demanda, sem servidor para manter. Cada unidade é declarada como EC2 (só registro no MiniStack) | Job dentro de um serviço: acoplaria a limpeza do S3 a um serviço |
| Agendamento | EventBridge (cron) | Gatilho gerenciado da Lambda | cron no host: fora da infraestrutura versionada |
| Permissões | IAM | Papéis com menor privilégio para as instâncias e a Lambda | — |

Como o RabbitMQ roda em contêiner, as outras categorias exigidas são serviços gerenciados (S3 e Secrets Manager).
**Simulado, não real:** o MiniStack guarda as EC2 só como registro (não há máquina virtual nem `user-data`); o
contêiner de cada unidade é executado pelo Docker Compose. Ver PRD v5 (2/3), seção 5.

### Contratos

[`contracts/`](contracts/): envelope padrão (`messageId`, `correlationId`, `type`, `version`, `occurredAt`,
`payload`) em JSON Schema 2020-12 e um schema por evento em `contracts/eventos/` (seis tipos, e
`AgendamentoConfirmado` em v1 e v2). O Notification valida cada mensagem contra os schemas (Ajv); o Parking
Control valida tipo, versão e campos obrigatórios da v1.

## Como executar

Pré-requisitos: Docker Desktop (no Windows, com WSL2). Para os scripts: `bash` (no Windows, Git Bash), `curl` e `jq`.

Na primeira execução, crie seu arquivo local de configuração e ajuste as senhas: `cp .env.example .env`. O arquivo `.env` é ignorado pelo Git e não deve ser enviado ao GitHub.

```bash
cp .env.example .env       # faça isso uma única vez e edite as senhas
bash iniciar.sh                   # valida, constrói, inicia e aguarda os healthchecks
./scripts/infra/verificar.sh      # S3, segredos, Lambda, EventBridge, IAM, EC2, filas, bancos, serviços
./scripts/e2e.sh                  # fluxo completo pelo gateway
```

- Interface web: http://localhost:8080
- Login administrador: `admin@estacionamento.local` / senha definida em `ADMIN_SENHA` no seu `.env`
- Login operador: `operador@estacionamento.local` / senha definida em `OPERADOR_SENHA` no seu `.env`
- As credenciais do RabbitMQ e dos bancos são definidas no seu `.env` local, criado a partir de `.env.example`; não compartilhe esse arquivo.
- Painel do RabbitMQ: http://localhost:15672 (`RABBITMQ_USER` / `RABBITMQ_PASSWORD`)
- Traces distribuídos (Jaeger): http://localhost:16686

**Depois de reiniciar o computador:** os contêineres voltam sozinhos, mas o MiniStack guarda o estado em memória
e perde bucket e segredos. Rode `docker compose up infra` (o Terraform recria tudo; os serviços esperam os
segredos e sobem sozinhos).

**Recriar do zero:** `docker compose down -v && docker compose up -d --build`.

**Unidades (EC2 simuladas):** os perfis do compose (`infra`, `broker`, `parking`, `control`, `notification`,
`edge`) estão todos em `COMPOSE_PROFILES` no `.env`. Para subir uma unidade só (o papel do `user-data`):
`./scripts/deploy-unidade.sh parking`.

### Testes automatizados

```bash
./scripts/testes.sh
```

| Suíte | O que testa | Contra |
|---|---|---|
| Parking (JUnit 5) | JWT, regras, saga, R2 sob concorrência, cobrança/estorno, F1, F7, reembolsos, idempotência do banco simulado, `SKIP LOCKED` | PostgreSQL real (`testes-db`, migrations do Flyway) |
| Parking Control (JUnit 5) | QR (`nbf`/`exp`), chave de dispositivo, contratos e versionamento, pré-autorização, idempotência, ordenação, catraca, foto, RF-20, RN-10, abertura manual, CQRS, limpeza | PostgreSQL real e S3 do MiniStack |
| Notification (node:test) | Idempotência (R1, R4 concorrente), contratos, horário local, versionamento | notification-db real |
| Lambda (pytest) | Retenção de fotos, só o prefixo `fotos/` | S3 do MiniStack |

## Cenários de falha F1–F8

Cada cenário é um script em [`scripts/cenarios/`](scripts/cenarios/) que prepara o ambiente, provoca a falha,
confere por SQL ou pela API do RabbitMQ, imprime `OK` ou `FALHOU` e restaura o que alterou.
`./scripts/cenarios/todos.sh` roda testes, verificação, e2e, F1–F8, recuperação, limpeza e bônus, e salva as
saídas em `docs/evidencias/`.

| # | Script | Como provoca | O que confere |
|---|---|---|---|
| F1 | `scripts/cenarios/f1.sh` | Recria o parking com `BANCO_TAXA_FALHA=1` | Parking: `CANCELADO`, vaga liberada, cobrança `RECUSADA`, nenhum estorno. Parking Control: pré-autorização `PENDENTE` → `CANCELADO`. Aviso enviado |
| F2 | `scripts/cenarios/f2.sh` | `NOTIFICATION_ATRASO_MS=5000`, lote de 10 eventos, `docker kill` na réplica que recebeu | Exatamente 10 notificações, nenhuma duplicada |
| F3 | `scripts/cenarios/f3.sh` | Mesmo `messageId` publicado 5× | 1 efeito em cada consumidor, 4 "duplicada, ignorada" no log |
| F4 | `scripts/cenarios/f4.sh` | Payload inválido e JSON malformado em `agendamento.criado` | As duas na `control.agendamentos.dlq` após exatamente 3 tentativas; um agendamento normal em seguida confirma |
| F5 | `scripts/cenarios/f5.sh` | Janela com 10 vagas; 100 `POST` simultâneos | 10 respostas 202, 90 respostas 409, `janela.ocupadas = 10` |
| F6 | `scripts/cenarios/f6.sh` | `docker compose stop rabbitmq` por 30 s durante um laço de agendamentos | Outbox acumula e drena, todos confirmados, consumidores de volta, reconexão nos logs |
| F7 | `scripts/cenarios/f7.sh` | `PRAZO_PAGAMENTO_SEG=10` e banco simulado com 15 s | `EXPIRADO`, vaga liberada, pré-autorização `EXPIRADO`, cobrança aprovada tarde e estornada (`EXPIRACAO_TARDIA`) |
| F8 | `scripts/cenarios/f8.sh` | `--scale notification=3` e rajada de 30 agendamentos | 30 notificações sem duplicidade, divididas entre as 3 réplicas |

Outros cenários:

| Script | O que mostra |
|---|---|
| `scripts/cenarios/rb-recuperacao.sh` | RB-01 processo morre → Docker religa; RB-02 processo trava → `autoheal` religa; RB-05 broker morre → volta e os consumidores reconectam; RB-04 (simulado) instância substituída com `terraform -replace` + `deploy-unidade.sh`; RB-03 (simulado) reboot: procedimento manual |
| `scripts/cenarios/lambda-limpeza.sh` | Lambda apaga a foto (RF-18), a foto responde 404 e a nota permanece (RF-20, RN-19), EventBridge dispara a Lambda sozinho |
| [`surpresa.md`](scripts/cenarios/surpresa.md) | O que acontece quando cada unidade cai (falha surpresa) |

## Bônus

| Bônus | Como | Onde | Demonstração |
|---|---|---|---|
| Infraestrutura como código | Terraform cria S3, segredos, Lambda, EventBridge, IAM, VPC e as 5 EC2 simuladas | `infra/` | `docker compose down -v && docker compose up -d`, `docker compose logs infra` |
| Versionamento de eventos | `AgendamentoConfirmado` v2 = v1 + `valor`. O Parking publica v2; o Parking Control (leitor tolerante) lê os campos da v1; o Notification valida v1 e v2 pelos próprios schemas | `contracts/eventos/AgendamentoConfirmado.v{1,2}.schema.json`, `backend/parking-control/.../dominio/Projecao.java`, `backend/notification/src/processamento.ts` | `./scripts/cenarios/bonus-versionamento.sh` |
| Autoescala de consumidor | Réplicas do Notification = mensagens na fila ÷ 20, entre 2 e 5 | `scripts/autoescala.sh` | `./scripts/cenarios/bonus-autoescala.sh` |
| CQRS | O Parking é o lado de comando; a consulta do operador vem do modelo de leitura do Parking Control (projeção alimentada por eventos), já com entrada e saída da catraca | `backend/parking-control/.../dominio/AcessoService.java` (`agendamentosDoDia`), `gateway/nginx.conf` | `./scripts/cenarios/bonus-cqrs.sh` (com o parking parado, a leitura continua) |
| Tracing distribuído (OpenTelemetry) | Span por requisição HTTP; o `traceparent` acompanha a cobrança, o outbox e o header AMQP; Parking Control e Notification continuam o mesmo trace; spans no Jaeger | `backend/*/.../infra/Trace.java`, `Telemetria.java`, `TracingFilter.java`; `backend/notification/src/telemetria.ts`, `contexto.ts` | `./scripts/cenarios/bonus-otel.sh` e http://localhost:16686 |

## R1–R6: onde está no código

`backend/parking/...` = `backend/parking/src/main/java/br/furb/estacionamento/parking`; `backend/parking-control/...` =
`backend/parking-control/src/main/java/br/furb/estacionamento/control`.

| Req. | Como | Onde |
|---|---|---|
| **R1** at-least-once + idempotência | `messageId` gravado em `mensagem_processada` na mesma transação do efeito; ack só depois do commit. Banco simulado idempotente pela chave da cobrança (RN-15) | `backend/parking-control/.../dominio/Projecao.java` (`aplicar`) e `backend/parking/.../infra/Outbox.java` (`registrarProcessada`); `backend/notification/src/processamento.ts` (`processar`); `backend/parking/.../banco/BancoSimulado.java` |
| **R2** concorrência | `UPDATE janela ... WHERE ocupadas < capacidade` + `check`; cobranças com `SELECT ... FOR UPDATE SKIP LOCKED`; transições condicionais; `versao` no cancelamento; índice único parcial de sessão aberta | `backend/parking/.../dominio/AgendamentoService.java` (`criar`, `cancelar`), `backend/parking/.../dominio/CobrancaWorker.java` (`pegarLote`); `backend/parking-control/src/main/resources/db/migration/V1__esquema.sql` (`ux_sessao_aberta`) |
| **R3** API assíncrona | `POST /api/agendamentos` e `.../cancelamento` respondem 202 com `Location` | `backend/parking/.../web/ApiController.java`; `frontend/web/app.js` (polling) |
| **R4** consumidores concorrentes | Notification com `deploy.replicas: 2` na mesma fila | `docker-compose.yml`; `backend/notification/src/consumidor.ts` |
| **R5** dependência instável | `BANCO_LATENCIA_MIN_MS`, `BANCO_LATENCIA_MAX_MS`, `BANCO_TAXA_FALHA`; espera fora de transação, numa thread virtual por cobrança | `backend/parking/.../banco/BancoSimulado.java`, `backend/parking/.../dominio/CobrancaWorker.java` |
| **R6** reconexão | Spring AMQP (`recoveryInterval`); amqplib com backoff 1–30 s; outbox com publisher confirm | `control/.../infra/RabbitConfig.java`, `backend/parking/.../infra/OutboxRelay.java` (igual no Parking); `backend/notification/src/consumidor.ts` |

### Ordenação (R4)

O sistema não depende da ordem de chegada: cada efeito é idempotente por `messageId`; as transições do Parking são
condicionais (`WHERE status = ...`), então uma aprovação depois da expiração vira estorno (F7); a projeção do
Parking Control nunca volta de `CANCELADO`/`EXPIRADO` para `CONFIRMADO` e, se o "confirmado" chegar antes do
"criado", nasce direto `CONFIRMADO`; as notificações são ordenadas por data na leitura.

## Decisões registradas

| # | Decisão | Motivo |
|---|---|---|
| D-11 | Pagamento dentro do Parking, com interface `BancoAdapter` | Autorizado pelo professor (PRD v5) |
| D-16 | Compensação entre dois serviços: `agendamento.criado` cria a pré-autorização no Parking Control; cancelamento e expiração a desfazem | Item 2 do enunciado sem um serviço de pagamento |
| D-18 | Cada unidade é uma EC2 simulada (registro no MiniStack + perfil do compose) | O MiniStack não executa EC2 |
| D-19 | A Lambda só apaga fotos no S3; as linhas são apagadas pelos jobs dos serviços | Lambda sem acesso aos bancos |
| RN-16 | Erro transitório é repetido dentro do consumidor (0,5 s a 30 s); só mensagem inválida vai para a DLQ, após 3 tentativas | Uma mensagem boa nunca vai para a DLQ por causa de uma queda do banco |
| — | Cada consumidor conta as tentativas por `messageId` (`Tentativas.java`, `tentativas.ts`) | No RabbitMQ 4 o `nack` com requeue não incrementa o `x-delivery-count` da fila quorum (medido: 10 mil reentregas sem chegar à DLQ) |
| — | Usuário do RabbitMQ criado por `rabbitmq/iniciar.sh` | Com `load_definitions` o RabbitMQ não cria o usuário padrão, e a senha não pode ir no `definitions.json` |
| — | `autoheal` + `restart: unless-stopped` | RB-01 e RB-02. `docker kill` conta como parada manual e não é religado; o `scripts/cenarios/rb-recuperacao.sh` simula o crash de fora do contêiner |
| — | O QR traz `nbf` = início da janela e `exp` = fim | RN-07: a catraca só abre dentro da janela reservada |
| — | JWT HS256 implementado direto (HMAC-SHA256), sem biblioteca | Mesmo formato nos dois serviços Java e no Notification |
| — | `PUT /api/admin/janelas` (ADMIN) ajusta a capacidade de uma janela | Montar o F5 (10 vagas) sem reiniciar o Parking |
| A1 | `PRAZO_PAGAMENTO_SEG` substitui `PRAZO_PAGAMENTO_MIN` quando definida | F7 em segundos |
| A2 | `NOTIFICATION_ATRASO_MS` (padrão 0): espera antes do commit | Abrir a janela do `docker kill` no F2 |

## Estrutura

```
contracts/           envelope e schemas dos eventos (JSON Schema)
infra/               Terraform: S3, segredos, Lambda, EventBridge, IAM, VPC e EC2 simuladas
lambda/limpeza/      função Lambda de limpeza de fotos (+ tests/)
rabbitmq/            definitions.json (exchanges, filas quorum, DLQs, bindings) e iniciar.sh (usuário)
gateway/nginx.conf   rotas externas
frontend/web/        interface (HTML + JS)
backend/parking/             serviço Java (+ src/test)
backend/parking-control/     serviço Java (+ src/test)
backend/notification/        serviço TypeScript (+ test/)
scripts/             e2e, testes, verificação, deploy por unidade, autoescala, cenários
docs/                PRD v5, guia do grupo, bonus.md, evidências (docs/historico: PRDs anteriores)
```
