# Falha surpresa: procedimento e resultado esperado

Regra geral: os serviços só conversam pelo RabbitMQ. Se um serviço cai, as mensagens destinadas a ele
**acumulam na fila dele** (filas quorum, duráveis) e são processadas quando ele volta. Quem publica continua
aceitando requisições, porque grava o evento na outbox na mesma transação.

Antes de provocar, abra o painel do RabbitMQ (http://localhost:15672, usuário e senha do `.env`) na aba *Queues*
para mostrar as filas enchendo e esvaziando. Para voltar: `docker compose start <serviço>`.

> `docker compose stop` e `docker kill` são paradas **manuais**: o Docker não religa o contêiner. Para mostrar o
> reinício automático (processo que morre ou trava sozinho), use `./scripts/cenarios/rb-recuperacao.sh`.

## Queda do Parking (ec2-parking)

```bash
docker compose stop parking
```

| O que acontece | Por quê |
|---|---|
| Login, cadastro e novos agendamentos respondem 502 no gateway | O Parking é a porta de entrada do agendamento e da cobrança |
| A catraca continua funcionando para agendamentos já confirmados | O Parking Control valida o QR com a projeção local, sem chamar o Parking |
| A tela do operador (agendamentos e acessos do dia) continua funcionando | CQRS: essa consulta é servida pelo modelo de leitura do Parking Control |
| Cobranças pendentes ficam paradas no parking-db | O worker de cobrança roda dentro do Parking |
| Ao voltar: o worker retoma as cobranças (as entregues ao banco há mais de 120 s voltam ao lote; o banco simulado é idempotente pela chave) e o job de expiração trata os vencidos | `RECUPERACAO_COBRANCA_SEGUNDOS`, RN-15 |

Verificar: `docker compose exec parking-db psql -U parking -c "select status, count(*) from cobranca group by status"`.

## Queda do Parking Control (ec2-control)

```bash
docker compose stop parking-control
```

| O que acontece | Por quê |
|---|---|
| Entradas, saídas, notas e tela do operador param (502) | São do Parking Control |
| Agendamentos continuam sendo criados e confirmados | O Parking não depende dele |
| `agendamento.*` acumula em `control.agendamentos` | Fila durável |
| Ao voltar: as pré-autorizações são criadas e atualizadas na ordem certa e a catraca volta | Transições condicionais da projeção; idempotência por `messageId` |

## Queda do RabbitMQ (ec2-rabbitmq)

```bash
docker compose stop rabbitmq
```

É o cenário F6 (`./scripts/cenarios/f6.sh`). Os serviços continuam no ar, `/health` mostra `"broker":"DOWN"`, as
outboxes acumulam (`select count(*) from outbox where publicado_em is null`) e, quando o broker volta, todos
reconectam sozinhos e drenam as outboxes. Nada se perde: filas quorum em disco e ack só depois do commit.

## Queda do Notification (todas as réplicas, ec2-notification)

Nada no fluxo principal é afetado. `notification.agendamentos` e `notification.acessos` acumulam e, quando uma
réplica volta, cada aviso é gerado uma única vez (idempotência por `messageId`).

## Queda de um banco (ex.: `docker compose stop control-db`)

O `/health` do serviço passa a responder 503. As mensagens recebidas **não** vão para a DLQ: o consumidor repete
o processamento com espera crescente (RN-16) até o banco voltar. Ao voltar, tudo é processado.

## Queda do MiniStack

Os serviços em execução já têm os segredos em memória e continuam funcionando. Só a gravação de fotos falha: a
entrada **segue** e a nota fica `PENDENTE_FOTO` (RN-10). **Atenção:** o MiniStack guarda o estado em memória; ao
voltar, ele está vazio. Rode `docker compose up infra` para o Terraform recriar bucket, segredos, Lambda,
EventBridge e EC2. Um serviço reiniciado nesse intervalo fica tentando ler os segredos até eles voltarem.
