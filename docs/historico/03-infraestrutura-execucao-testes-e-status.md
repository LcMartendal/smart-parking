# PRD 3/3: Infraestrutura, execução, testes e status

Ver também os documentos 01 (requisitos) e 02 (arquitetura).

---

## 1. Infraestrutura com Docker Compose

### 1.1 Serviços do compose

| Serviço | Imagem ou build | Porta externa | Depende de | Situação |
|---|---|---|---|---|
| ministack | `ministackorg/ministack:latest` | 4566 | — | Definido |
| infra | `hashicorp/terraform:1.9` | — | ministack (saudável) | Definido |
| rabbitmq | `rabbitmq:4-management` | 5672, 15672 | — | Definido |
| parking-db | `postgres:17-alpine` | — | — | Definido |
| control-db | `postgres:17-alpine` | — | — | Definido |
| payment-db | `postgres:17-alpine` | — | — | Definido |
| notification-db | `postgres:17-alpine` | — | — | Definido |
| parking | `./parking` | — | ministack, infra (concluído), rabbitmq, parking-db, payment | Definido, não executado |
| payment | `./payment` | — | rabbitmq, payment-db | Definido, não executado |
| parking-control | `./parking-control` | — | — | **Falta adicionar** |
| notification | `./notification`, 2 réplicas | — | — | **Falta adicionar** |
| gateway | `nginx:alpine` | 8080 | parking | Definido, rotas incompletas |

Ordem de subida: MiniStack e bancos primeiro. Depois o `infra` (Terraform), que cria o bucket e os segredos e encerra. Depois o RabbitMQ e os serviços. A dependência do `infra` usa `service_completed_successfully`.

### 1.2 Comandos

```bash
cp .env.example .env              # trocar todas as senhas
docker compose up -d --build      # subir tudo
docker compose ps                 # ver o estado dos serviços
docker compose logs infra         # confirmar que o Terraform aplicou
./scripts/infra/verificar.sh      # checar bucket, segredos, broker, filas e bancos
docker compose down               # parar sem apagar dados
docker compose down -v            # parar e apagar os volumes (recriar do zero)
```

**Recriar do zero:** `docker compose down -v`, depois `docker compose up -d --build`. Esse é o teste de que o ambiente pode ser recriado seguindo o README, exigido pelo enunciado.

### 1.3 Gateway: rotas que faltam

| Rota | Destino | Situação |
|---|---|---|
| `/api/auth/`, `/api/agendamentos`, `/health` | parking | Feito |
| `/api/operador/agendamentos` (CQRS) | parking-control | Feito |
| `= /api/operador/abertura-manual` | parking-control | **Falta** |
| `/api/catraca/` | parking-control | **Falta** |
| `/api/acessos`, `/api/notas`, `/api/admin/` | parking-control | **Falta** |
| `/api/notificacoes` | notification | **Falta** |
| `/` (interface) | web | **Falta** |

Qualquer rota não listada responde 404. Rotas internas nunca são expostas.

## 2. Terraform

**Pasta:** `infra/`

| Arquivo | Conteúdo |
|---|---|
| `providers.tf` | Provider `aws` ~> 5.0 e `random` ~> 3.6. Endpoints apontando para o MiniStack, com `s3_use_path_style` e `skip_credentials_validation`. |
| `variables.tf` | Endpoint, região, credenciais de teste e senhas dos bancos (sensíveis, vindas do `.env`) |
| `s3.tf` | Bucket `estacionamento-comprovantes`, com `force_destroy`. Sem expiração automática (RN-09). |
| `secrets.tf` | Chaves de JWT, QR e dispositivo geradas por `random_password`. Senhas dos bancos a partir das variáveis. Sete segredos com `for_each`. |
| `outputs.tf` | Nome do bucket e lista dos nomes dos segredos. Os valores não são exibidos. |

O serviço `infra` roda `terraform init` e `terraform apply -auto-approve` dentro do compose. O estado fica em `infra/terraform.tfstate`, fora do Git.

**Status:** a sintaxe foi validada com `python-hcl2`. Ainda não foi aplicado, porque o binário do Terraform não está disponível neste ambiente. O bucket e os segredos foram criados nos testes por um script Python equivalente.

## 3. Variáveis de ambiente

As variáveis estão em `.env.example`. O `.env` real é criado a partir dele e não vai para o Git.

| Grupo | Variáveis |
|---|---|
| Broker | `RABBITMQ_USER`, `RABBITMQ_PASSWORD` |
| Bancos | `PARKING_DB_PASSWORD`, `CONTROL_DB_PASSWORD`, `PAYMENT_DB_PASSWORD`, `NOTIFICATION_DB_PASSWORD` |
| Nuvem | `AWS_ENDPOINT_URL`, `AWS_DEFAULT_REGION`, `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, `BUCKET_COMPROVANTES` |
| Segredos | `SECRET_JWT_KEY`, `SECRET_QR_KEY`, `SECRET_DEVICE_KEY` |
| Regras | `VAGAS_POR_JANELA`, `JANELA_AGENDAMENTO_MIN`, `PRAZO_PAGAMENTO_MIN`, `CANCELAMENTO_JANELA_MIN`, `CANCELAMENTO_PERCENTUAL_TARDIO`, `TARIFA` |
| Banco simulado (R5) | `BANCO_LATENCIA_MIN_MS`, `BANCO_LATENCIA_MAX_MS`, `BANCO_TAXA_FALHA` |
| Usuários iniciais | `ADMIN_EMAIL`, `ADMIN_SENHA`, `OPERADOR_EMAIL`, `OPERADOR_SENHA` |

## 4. Plano de execução e cronograma

Hoje é 17/11. A defesa é em 25/11, com 8 dias úteis. A entrega do Git é em 02/12.

| Dia | Data | Entrega | Situação |
|---|---|---|---|
| 1 | 16/11 | Contratos, RabbitMQ, Terraform, compose base | Feito, com validação estática |
| 2 | 17/11 | Parking: login, roles, agendamento, saga, cancelamento, expiração, QR | Código feito, não compilado |
| 3 | 17/11 | Payment: cobrança idempotente, banco simulado, estorno | Código feito, não compilado |
| 3 | 17/11 | Parking Control em FastAPI, com testes | Feito. 13 testes passam. |
| 4 | 18/11 | **Notification em NestJS 12**: consumo com reconexão, idempotência, notificações, JWT, Dockerfile | Dependências instaladas. Código não escrito. |
| 4 | 18/11 | Compose com Parking Control e Notification (2 réplicas), gateway completo | Pendente |
| 5 | 19/11 | Interface web mínima | Pendente |
| 5 | 19/11 | **Primeiro `docker compose up` completo** (ação do grupo, na máquina com Docker) | Pendente |
| 6 | 20/11 | Correção dos erros do primeiro up. Testes de fluxo ponta a ponta. | Pendente |
| 7 | 21/11 | Cenários F1, F3, F4, F7 automatizados | Pendente |
| 8 | 22/11 | Cenários F2, F5, F6, F8 automatizados. Teste de falha surpresa. | Pendente |
| 9 | 23/11 | Ensaio completo. Slides. Justificativas. Diagrama final. | Pendente |
| 10 | 24/11 | Correções finais. Ensaio com cronômetro. | Pendente |
| 11 | 25/11 | **Defesa** | — |
| — | até 02/12 | Git público, README final, limpeza | — |

**Risco de cronograma:** a primeira execução real do compose, do Maven e do Terraform pode revelar erros. O dia 5 está reservado para isso.

## 5. Estado atual, com evidências

| Item | Situação | Evidência | Falta |
|---|---|---|---|
| Contratos JSON Schema | Validado | 10 exemplos válidos aceitos, 2 inválidos rejeitados | — |
| Topologia do RabbitMQ | Validada estruturalmente | Todos os bindings apontam para exchanges e filas que existem. Filas quorum com DLQ. | Carregar no broker real (`load_definitions`) |
| Terraform | Sintaxe validada | `python-hcl2` nos cinco arquivos | Aplicar no MiniStack |
| Compose base | Validado estaticamente | YAML válido, dependências existem, variáveis sem valor no `.env.example`: nenhuma | Executar com Docker |
| Parking (Java) | Sintaxe validada | `javac` sem erros de sintaxe nos 31 arquivos | Compilar com Maven, executar, testar |
| Payment (Java) | Sintaxe validada | `javac` sem erros de sintaxe nos 17 arquivos | Compilar com Maven, executar, testar |
| Parking Control (Python) | **Testado** | 13 testes de integração passam contra PostgreSQL 16 e MiniStack 1.5.41 (S3 e Secrets Manager). Aplicação sobe, cria tabelas e responde `/health`. | Dockerfile não construído. Mensageria não testada contra broker. Migrations por `create_all`. |
| Notification (TypeScript) | Só dependências | `npm install` concluído, NestJS 12 e TypeORM instalados | Todo o código-fonte, Dockerfile e testes |
| Gateway | Parcial | Rotas do Parking definidas e a configuração tem chaves balanceadas | Rotas dos demais serviços |
| Interface web | Não iniciada | — | Tudo |
| Cenários F1 a F8 | Não iniciados | — | Scripts e execução |
| Docker | **Não executado** | Não há Docker neste ambiente | Todo o build e o `up` |
| MiniStack | Testado localmente | Serviços S3 e Secrets Manager disponíveis e funcionais | — |

## 6. Plano de testes

### 6.1 Testes automatizados

| Serviço | Tipo | Ferramenta | Situação |
|---|---|---|---|
| Parking Control | Integração (banco, S3, segredos) | pytest + TestClient | 13 passando |
| Parking | Integração (banco, broker) | JUnit + Testcontainers | Não escrito |
| Payment | Integração | JUnit | Não escrito |
| Notification | Integração | node:test | Não escrito |
| Contratos | Validação de schema | jsonschema | Passando |

### 6.2 Cenários de falha F1 a F8

Cada cenário tem um script em `scripts/cenarios/`, com critério verificável por log ou SQL.

| # | Como provocar | Resultado esperado | Como verificar | Status |
|---|---|---|---|---|
| F1 | `BANCO_TAXA_FALHA=1.0`, criar agendamento | Cancelado, vaga liberada, aviso enviado | Status na API. Contador de `janela`. Logs da Notification. | Pendente |
| F2 | `docker kill` em uma réplica da Notification durante um lote | Mensagem reentregue, um único aviso | Contagem em `notificacao` = número de eventos | Pendente |
| F3 | Publicar a mesma mensagem 5 vezes pela interface do RabbitMQ | Um único efeito | `mensagem_processada` com uma linha por messageId | Parcial: testado no Parking Control |
| F4 | Publicar payload inválido | 3 tentativas, depois DLQ | Mensagem em `*.dlq` no painel do RabbitMQ | Pendente |
| F5 | 100 requisições simultâneas para uma janela de 10 vagas | 10 aceitas, 90 recusadas, vagas finais 0 | Contagem de respostas 202 e 409. `janela.ocupadas` = 10. | Pendente |
| F6 | `docker stop rabbitmq` por 30 s, com agendamentos durante a parada | Eventos na outbox, drenados depois. Sem perda. | Contagem na `outbox` com `publicado_em` nulo, depois zero | Pendente |
| F7 | `PRAZO_PAGAMENTO_MIN=1` e `BANCO_LATENCIA_MIN_MS=90000` | Expirado, estorno de 100% na aprovação tardia | Status `EXPIRADO`. Evento `pagamento.estornado`. | Pendente |
| F8 | `docker compose up -d --scale notification=3`, com carga | Carga dividida, sem duplicidade | Logs de cada réplica. Contagem de avisos = eventos. | Pendente |

**Falha surpresa:** o professor pode pedir a queda de um serviço específico. Antes da defesa, o grupo deve ter o procedimento escrito para o Parking, o Payment e o RabbitMQ.

### 6.3 Teste de ponta a ponta (manual, para a defesa)

1. Cadastro e login de um usuário.
2. Agendamento. Verificar 202 e o `Location`.
3. Consultar o status até `CONFIRMADO`.
4. Obter o QR code.
5. Entrada na catraca. Verificar `abrir: true` e a nota com foto.
6. Saída na catraca.
7. Cancelamento e verificação do reembolso.

## 7. Riscos e pendências

| # | Risco ou pendência | Impacto | Ação |
|---|---|---|---|
| 1 | **Registro do tema não confirmado.** O enunciado exige o registro antes do código. | Pode invalidar o trabalho | Confirmar com o grupo o envio e a data. Se não foi enviado, enviar hoje. |
| 2 | Nenhum `docker compose up` executado. O ambiente não tem Docker. | Erros de build e de configuração só aparecem no primeiro up | Dia 5 reservado para correção. Enviar a saída de erros se algo falhar. |
| 3 | Java não compilado com dependências (sem acesso ao Maven Central aqui) | Erros de tipo ou configuração no Spring Boot 4.1 | Primeiro build pelo Docker. Ajuste na mesma semana. |
| 4 | Parking Control usa `create_all`, e não migrations | Não atende ao "trabalhar com migrations" do plano | Adicionar Alembic antes da entrega, ou documentar a decisão |
| 5 | Notification não implementado | Falta um serviço e o R4 | Prioridade dia 4 |
| 6 | Gateway sem as rotas do Parking Control e do Notification | Telas não funcionam pelo gateway | Dia 4 |
| 7 | Interface web não iniciada | Demonstração só via curl | Dia 5, com escopo mínimo |
| 8 | Cenários F1 a F8 não automatizados | Falta de evidência na defesa | Dias 7 e 8 |
| 9 | `load_definitions` não confirmado no RabbitMQ | Filas podem não ser criadas | Verificar no primeiro up. Se falhar, criar via script. |
| 10 | Tags de imagens não confirmadas no Docker Hub | Build pode falhar | Conferir `postgres:17-alpine`, `rabbitmq:4-management`, `hashicorp/terraform:1.9`, `maven:3.9-eclipse-temurin-25` |
| 11 | Terraform não aplicado | Bônus de IaC depende da demonstração | Aplicar no primeiro up |
| 12 | Cancelamento antes do início (D-05) | Diferente da regra inicial | Decidir se mantém. Se mudar, o Parking precisa consumir um evento de entrada. |

## 8. Próximos passos, em ordem

1. Confirmar o registro do tema com o professor (risco 1).
2. Escrever o Notification: configuração, segredos, banco, entidades, migration, consumidor com reconexão e idempotência, controller com JWT, `main.ts`, Dockerfile.
3. Adicionar Parking Control e Notification ao compose. Notification com `deploy.replicas: 2`.
4. Completar o gateway (seção 1.3).
5. Escrever a interface web mínima.
6. Primeiro `docker compose up --build` e correção dos erros.
7. Rodar `./scripts/infra/verificar.sh`.
8. Testes de fluxo ponta a ponta.
9. Scripts dos cenários F1 a F8, com execução e registro das saídas.
10. Alembic para o Parking Control, ou documentar a decisão.
11. Diagrama final e slides, com as justificativas dos documentos 02 e 03.
12. Commit e push para o repositório público.

## 9. Checklist de entrega

- [ ] Registro do tema enviado ao professor (data no README)
- [ ] `docker compose up -d --build` funciona a partir de um clone limpo
- [ ] `./scripts/infra/verificar.sh` passa
- [ ] Terraform aplicado, com `docker compose logs infra` mostrando sucesso
- [ ] Cada serviço tem Dockerfile e `/health`
- [ ] `contracts/` com envelope e schemas
- [ ] R1 a R6 demonstrados e apontados no código
- [ ] Cenários F1 a F8 com scripts e saídas registradas
- [ ] Justificativa de cada serviço de nuvem na apresentação
- [ ] Justificativa do broker na apresentação
- [ ] Diagrama de arquitetura no README
- [ ] README com o passo a passo para recriar o ambiente
- [ ] Repositório público no Git (02/12)
- [ ] Nenhum segredo no repositório (`git log -p` sem `.env`)
- [ ] Procedimento escrito para falha surpresa
