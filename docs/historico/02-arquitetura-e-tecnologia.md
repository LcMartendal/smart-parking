# PRD 2/3: Arquitetura e tecnologia

Ver também o documento 01 (requisitos) e o documento 03 (infraestrutura, execução e status).

---

## 1. Visão da arquitetura

```mermaid
flowchart LR
  Celular[Navegador do celular] --> GW[Gateway nginx :8080]
  Catraca[Catraca] --> GW
  GW --> PK[Parking - Java 25]
  GW --> PC[Parking Control - Python 3.13]
  GW --> NT[Notification - TypeScript x2]
  PK <--> MQ{{RabbitMQ 4}}
  PC <--> MQ
  MQ <--> PY[Payment - Java 25]
  MQ --> NT
  MQ --> PC
  PC --> S3[(S3 - MiniStack)]
  PK -. segredos .-> SM[(Secrets Manager - MiniStack)]
  PC -. segredos .-> SM
  NT -. segredos .-> SM
  PK --- DB1[(parking-db)]
  PC --- DB2[(control-db)]
  PY --- DB3[(payment-db)]
  NT --- DB4[(notification-db)]
```

Regra de comunicação: serviços não chamam uns aos outros por HTTP. Toda comunicação entre serviços passa pelo RabbitMQ. O gateway só recebe chamadas externas.

## 2. Serviços

| Serviço | Linguagem e framework | Responsabilidade | Banco | Publica | Consome |
|---|---|---|---|---|---|
| Parking | Java 25, Spring Boot 4.1 | Login, agendamento, saga, cancelamento, expiração, QR | parking-db (Flyway) | `pagamento.cobranca-solicitada`, `pagamento.estorno-solicitado`, `agendamento.confirmado`, `agendamento.cancelado`, `agendamento.expirado` | `parking.pagamentos` |
| Parking Control | Python 3.13, FastAPI | Catraca, validação de QR, sessões, foto, nota, limpeza | control-db (`create_all` por ora, ver doc 3) | `acesso.entrada-registrada`, `acesso.saida-registrada` | `control.agendamentos` |
| Payment | Java 25, Spring Boot 4.1 | Banco simulado: cobrança e estorno | payment-db (Flyway) | `pagamento.aprovado`, `pagamento.recusado`, `pagamento.estornado` | `payment.cobrancas`, `payment.estornos` |
| Notification | TypeScript, NestJS 12, Node 22+ | Avisos e lista de notificações | notification-db (TypeORM) | nenhum | `notification.agendamentos`, `notification.acessos` |
| Gateway | nginx | Ponto de entrada externo, com rotas restritas | — | — | — |
| Interface | HTML e JavaScript | Telas do usuário, do operador e do administrador | — | — | — |

Cada serviço expõe `GET /health`. Os quatro serviços têm Dockerfile próprio.

## 3. Serviços de nuvem e justificativas

Região: sa-east-1 (São Paulo), no MiniStack.

| Categoria | Serviço | Por que este | Alternativa descartada | Verificado no MiniStack |
|---|---|---|---|---|
| Mensageria | RabbitMQ 4 (contêiner próprio) | Roteamento por tópico, quorum queues, DLX e publisher confirms. Permite demonstrar DLQ e reconexão. | SQS/SNS: também serviria, mas o DLQ e o roteamento ficam menos explícitos para a apresentação. Kafka: mais operação para o escopo. | Não se aplica (contêiner) |
| Armazenamento de objetos | S3 | Fotos e notas com controle de ciclo de vida pela aplicação. Separa dados binários do banco. | Disco local no serviço: não separa responsabilidades e não escala. | Sim (serviço `s3` na lista) |
| Segredos | Secrets Manager | Chaves de JWT, QR e dispositivo geradas e guardadas fora do código. | Variáveis de ambiente em texto: fora da regra de segredos do enunciado. | Sim (serviço `secretsmanager` na lista) |

A regra do enunciado pede três categorias, com mensageria obrigatória. Como o RabbitMQ roda em contêiner, as outras duas categorias precisam ser gerenciadas, e S3 e Secrets Manager cumprem isso. Os bancos são PostgreSQL em contêineres, o que não conta como serviço gerenciado e não é usado para cumprir a regra.

## 4. Mensageria

**Broker:** RabbitMQ 4.x (`rabbitmq:4-management`).

**Justificativa para a apresentação:** o RabbitMQ oferece roteamento por tópico (`agendamento.*`, `acesso.*`), filas quorum com limite de tentativas e dead-letter exchange, e publisher confirms. Isso permite demonstrar F4 (DLQ) e F6 (reconexão e outbox) de forma direta. Roda em contêiner, o que mantém o ambiente local e reproduzível.

**Topologia** (carregada de `rabbitmq/definitions.json` na inicialização):

| Elemento | Nome | Tipo | Observação |
|---|---|---|---|
| Exchange principal | `estacionamento` | topic | Eventos de domínio |
| Exchange de mensagens mortas | `estacionamento.dlx` | direct | Recebe o que passou do limite de tentativas |
| Fila | `payment.cobrancas` | quorum | Recebe `pagamento.cobranca-solicitada` |
| Fila | `payment.estornos` | quorum | Recebe `pagamento.estorno-solicitado` |
| Fila | `parking.pagamentos` | quorum | Recebe `pagamento.aprovado`, `recusado`, `estornado` |
| Fila | `notification.agendamentos` | quorum | Recebe `agendamento.*` |
| Fila | `control.agendamentos` | quorum | Recebe `agendamento.*` (o mesmo evento, consumido por dois serviços) |
| Fila | `notification.acessos` | quorum | Recebe `acesso.*` |
| Filas DLQ | `<fila>.dlq` | quorum | Uma por fila principal |

Limite de tentativas: `x-delivery-limit=3`. Depois disso, a mensagem vai para a DLQ.

**Padrão de publicação:** outbox. O evento é gravado na mesma transação da mudança de estado e publicado depois, com confirmação do broker. Se o broker cai, o evento fica pendente e é reenviado.

**Padrão de consumo:** idempotente. Cada consumidor grava o `messageId` na mesma transação do efeito. Mensagem repetida não gera efeito.

## 5. Contratos

**Pasta:** `contracts/`
- `envelope.schema.json`: envelope padrão, com `additionalProperties: false`.
- `eventos/<Tipo>.v1.schema.json`: um arquivo por tipo, com `allOf` sobre o envelope e o payload tipado.

**Envelope (obrigatório):**

```json
{
  "messageId": "uuid",
  "correlationId": "uuid",
  "type": "AgendamentoConfirmado",
  "version": 1,
  "occurredAt": "2026-11-25T14:00:00Z",
  "payload": { }
}
```

**Eventos v1:**

| Tipo | Routing key | Produtor | Payload principal |
|---|---|---|---|
| CobrancaSolicitada | `pagamento.cobranca-solicitada` | Parking | agendamentoId, usuarioId, valor, expiraEm |
| EstornoSolicitado | `pagamento.estorno-solicitado` | Parking | agendamentoId, usuarioId, valor, motivo (CANCELAMENTO_JANELA, CANCELAMENTO_TARDIO, EXPIRACAO_TARDIA) |
| PagamentoAprovado | `pagamento.aprovado` | Payment | agendamentoId, pagamentoId, valor |
| PagamentoRecusado | `pagamento.recusado` | Payment | agendamentoId, motivo |
| PagamentoEstornado | `pagamento.estornado` | Payment | agendamentoId, pagamentoId, valor |
| AgendamentoConfirmado | `agendamento.confirmado` | Parking | agendamentoId, usuarioId, inicio, fim, confirmadoEm |
| AgendamentoCancelado | `agendamento.cancelado` | Parking | agendamentoId, usuarioId, motivo, percentualReembolso |
| AgendamentoExpirado | `agendamento.expirado` | Parking | agendamentoId, usuarioId |
| EntradaRegistrada | `acesso.entrada-registrada` | Parking Control | sessaoId, agendamentoId, usuarioId, origem (QR ou OPERADOR), motivo, fotoKey, registradaEm |
| SaidaRegistrada | `acesso.saida-registrada` | Parking Control | sessaoId, agendamentoId, usuarioId, registradaEm |

**Validação:** exemplos válidos e inválidos foram testados contra os schemas (10 válidos aceitos, 2 inválidos rejeitados).

## 6. Fluxos

### 6.1 Agendamento e pagamento
1. Usuário envia `POST /api/agendamentos` com o horário. O Parking reserva a vaga (UPDATE condicional), cria o agendamento como `AGUARDANDO_PAGAMENTO` e grava `pagamento.cobranca-solicitada` na outbox. Responde 202.
2. Payment consome, simula o banco (latência e recusa) e grava `pagamento.aprovado` ou `pagamento.recusado`.
3. Parking, ao receber o resultado:
   - Aprovado: passa para `CONFIRMADO` e publica `agendamento.confirmado`.
   - Recusado: passa para `CANCELADO`, libera a vaga e publica `agendamento.cancelado`. Não há estorno, porque nada foi cobrado (F1).

### 6.2 Cancelamento
1. Usuário envia `POST /api/agendamentos/{id}/cancelamento`.
2. Parking calcula o reembolso (100% até 30 min depois da confirmação; 50% depois), passa para `CANCELAMENTO_SOLICITADO` e publica `pagamento.estorno-solicitado`.
3. Payment estorna e publica `pagamento.estornado`.
4. Parking passa para `CANCELADO`, libera a vaga e publica `agendamento.cancelado`.
- Se o reembolso for zero, o cancelamento é concluído sem passar pelo Payment.

### 6.3 Expiração e resposta tardia
- Job do Parking, a cada 5 s: agendamentos `AGUARDANDO_PAGAMENTO` com prazo vencido passam para `EXPIRADO`, liberam a vaga e publicam `agendamento.expirado`.
- Se `pagamento.aprovado` chega depois disso, o Parking não confirma. Publica `pagamento.estorno-solicitado` com 100% (F7).

### 6.4 Entrada pela catraca
1. Catraca envia `POST /api/catraca/entrada` com o QR, a foto em base64 e a chave de dispositivo.
2. Parking Control valida a assinatura do QR, a validade e o agendamento confirmado na projeção local. Verifica que não há sessão aberta.
3. Grava a foto no S3 e cria a nota. Se a foto falhar, a nota fica pendente (RN-10).
4. Grava `acesso.entrada-registrada` na outbox. Responde `abrir: true`.

### 6.5 Saída
- Catraca envia `POST /api/catraca/saida` com o QR. A sessão fecha e é publicado `acesso.saida-registrada`.

### 6.6 Abertura manual
- Operador envia `POST /api/operador/abertura-manual` com o id do agendamento e o motivo. Parking Control abre a sessão com origem `OPERADOR` e publica `acesso.entrada-registrada`.

### 6.7 Projeção de agendamentos
- O Parking Control não consulta o Parking durante a entrada. Ele mantém uma cópia local dos agendamentos, alimentada pelos eventos `agendamento.*`. Assim a entrada não depende de chamada síncrona entre serviços.

## 7. Stack e versões

| Item | Versão | Situação |
|---|---|---|
| Java | 25 (LTS) | Imagens `maven:3.9-eclipse-temurin-25` e `eclipse-temurin:25-jre-alpine`. **Não validadas** (sem acesso ao Maven Central aqui). |
| Spring Boot | 4.1.0 | Versão estável de 10/06/2026. Starters modulares. **Não compilado com dependências.** |
| JJWT | 0.12.6 | JWT e QR code |
| Flyway | via Spring Boot 4.1 | Migrations do Parking e do Payment |
| Python | 3.13 | Imagem `python:3.13-slim`. Testado localmente com Python 3.12, sem diferenças de código esperadas. |
| FastAPI | 0.163.1 | Testado |
| SQLAlchemy | 2.1.9 | Testado |
| psycopg | 3.x | Testado contra PostgreSQL 16 |
| aio-pika | 9.x | Consumo e relay. **Não testado contra broker.** |
| Node | 22.23 local; `node:22-alpine` no Docker | Node 22 é o mínimo do NestJS 12 |
| NestJS | 12 | `npm install` concluído. Código ainda não escrito. |
| TypeORM | 0.3.x | Dependência instalada |
| amqplib | 0.10.x | Dependência instalada |
| RabbitMQ | 4.x (`rabbitmq:4-management`) | Tag a confirmar no Docker Hub |
| PostgreSQL | 17 (`postgres:17-alpine`) no compose; 16 nos testes locais | Tag a confirmar no Docker Hub |
| MiniStack | `ministackorg/ministack:latest`, versão 1.5.41 testada | Testado localmente |
| Terraform | 1.9 (`hashicorp/terraform:1.9`), provider aws ~> 5.0, random ~> 3.6 | Sintaxe validada. **Não aplicado.** |
| nginx | `nginx:alpine` | Gateway |

## 8. Dados

Um banco por serviço. Tabelas principais:

| Banco | Tabela | Finalidade |
|---|---|---|
| parking-db | `usuario`, `janela`, `agendamento`, `outbox`, `mensagem_processada` | Agendamentos, capacidade por janela e idempotência |
| control-db | `agendamento_projetado`, `sessao`, `nota`, `outbox`, `mensagem_processada` | Cópia local dos agendamentos, sessões de acesso, notas e idempotência |
| payment-db | `cobranca`, `outbox`, `mensagem_processada` | Cobranças e estornos |
| notification-db | `notificacao`, `mensagem_processada` | Notificações do usuário e idempotência |

Restrições que sustentam R2:
- `janela`: `check (ocupadas >= 0 and ocupadas <= capacidade)`
- `sessao`: índice único parcial em `agendamento_id` onde `status = 'ABERTA'`
- `agendamento`: coluna `versao` para controle otimista

## 9. APIs

Acesso externo, pelo gateway (porta 8080):

| Método | Rota | Serviço | Perfil |
|---|---|---|---|
| POST | `/api/auth/cadastro` | Parking | público |
| POST | `/api/auth/login` | Parking | público |
| POST | `/api/agendamentos` | Parking | USUARIO (202) |
| GET | `/api/agendamentos` | Parking | USUARIO |
| GET | `/api/agendamentos/{id}` | Parking | USUARIO ou OPERADOR |
| POST | `/api/agendamentos/{id}/cancelamento` | Parking | USUARIO (202) |
| GET | `/api/agendamentos/{id}/qr` | Parking | USUARIO |
| GET | `/api/operador/agendamentos?dia=` | Parking Control (CQRS: modelo de leitura) | OPERADOR, ADMIN |
| POST | `/api/catraca/entrada` | Parking Control | dispositivo |
| POST | `/api/catraca/saida` | Parking Control | dispositivo |
| POST | `/api/operador/abertura-manual` | Parking Control | OPERADOR, ADMIN |
| GET | `/api/acessos?dia=` | Parking Control | OPERADOR, ADMIN |
| GET | `/api/notas` | Parking Control | USUARIO |
| GET | `/api/notas/{id}/foto` | Parking Control | dono da nota, OPERADOR, ADMIN |
| POST | `/api/admin/notas/limpeza?ate=` | Parking Control | ADMIN |
| GET | `/api/notificacoes` | Notification | USUARIO |

Não expostas pelo gateway: `/verificar-entrada`, `/cobrar`, `/estornar` e qualquer rota de mensageria.

**Pendência:** o gateway ainda não tem as rotas do Parking Control e do Notification. Ver doc 3.

## 10. Segurança

| Mecanismo | Uso | Segredo |
|---|---|---|
| JWT HS256 | Login de usuários e operadores. Emitido pelo Parking. Validado por Parking, Parking Control e Notification. | `estacionamento/jwt-key` |
| QR JWT HS256 | Assinado pelo Parking. Validado pelo Parking Control. Claims: `sub` (agendamento), `usuarioId`, `jti`, `iat`, `exp` (fim da janela). | `estacionamento/qr-key` |
| Chave de dispositivo | Cabeçalho `X-Device-Key` na catraca. Comparação em tempo constante. | `estacionamento/device-key` |
| Senhas | BCrypt para usuários | — |
| Senhas dos bancos | Vêm do `.env` e são o mesmo valor usado pelo contêiner e pelo Terraform | `.env`, fora do Git |

Nenhum segredo está no código. O `.env` e o estado do Terraform estão no `.gitignore`.
