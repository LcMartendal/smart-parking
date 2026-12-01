# PRD 1/3: Visão, requisitos e conformidade com o enunciado

**Projeto:** Estacionamento com agendamento e acesso por QR code
**Disciplina:** Sistemas Distribuídos (FURB), prof. Gabriel Castellani de Oliveira
**Grupo:** Luiz C. Martendal, Fabian Formento, Guilherme B. Hansen, Lucas Visconti e Venâncio D. Cassua
**Documentos:** 01 (este), 02 (arquitetura e tecnologia), 03 (infraestrutura, execução, testes e status)

---

## 1. Resumo do produto

O usuário agenda uma vaga pelo navegador do celular. O agendamento é cobrado antecipadamente. Quando o pagamento é aprovado, o usuário recebe um QR code. Na catraca, o QR é lido e a entrada é registrada, com uma foto da frente do carro guardada como comprovante. Se a cobrança falha, ou se o usuário cancela, a reserva é desfeita e o valor é estornado. Cada etapa avisa o usuário por notificação.

## 2. Contexto acadêmico e prazos

| Data | Marco | Situação |
|---|---|---|
| Antes de qualquer código | Registro do tema com o professor (meia página) | **Confirmar que foi enviado.** O código foi iniciado antes da confirmação. |
| 25/11/2026 (qua) | Apresentação e defesa. O professor escolhe um cenário de falha, e o grupo o provoca ao vivo. | Em andamento |
| 02/12/2026 (qua) | Código-fonte no Git público | Repositório `LcMartendal/smart-parking` existe, com commit inicial |

**Regra do enunciado:** o tema precisa ser registrado antes de qualquer código. O enunciado não informa a data limite do registro. Se ainda não foi enviado, enviar antes da defesa e registrar no README a data do envio.

## 3. Objetivos e não-objetivos

**Objetivos**
- Atender a todos os requisitos do enunciado (seção 8).
- Demonstrar os requisitos de sistemas distribuídos R1 a R6 (seção 7).
- Passar pelos oito cenários de falha F1 a F8, provocados na apresentação.
- Subir o sistema inteiro com um `docker compose up`, a partir de um clone limpo.
- Criar a infraestrutura com Terraform, no MiniStack.

**Não-objetivos**
- Emissão de nota fiscal eletrônica (NF-e). A "nota" é um comprovante simulado.
- Leitura automática de placa (OCR). A entrada é feita só por QR code.
- Integração com um banco real. O banco é simulado, com latência e recusa configuráveis.
- Aplicativo nativo. A interface é uma página web responsiva.
- Autenticação de dispositivo com certificado (mTLS). Usa-se chave de dispositivo.

## 4. Perfis

| Perfil | Quem é | Pode |
|---|---|---|
| USUARIO | Motorista, pelo celular | Agendar, pagar (automático), cancelar, gerar QR, ver notas e notificações |
| OPERADOR | Funcionário do estacionamento | Ver agendamentos do dia, consultar entradas e abrir a cancela manualmente |
| ADMIN | Administrador | Tudo do operador, limpar notas e gerenciar usuários |
| Dispositivo | Catraca | Enviar entrada e saída com a chave de dispositivo. Não usa JWT. |

## 5. Requisitos funcionais

| ID | Requisito | Serviço | Perfil |
|---|---|---|---|
| RF-01 | Cadastrar usuário e fazer login, recebendo um JWT com o perfil | Parking | público |
| RF-02 | Criar agendamento para uma janela de 1 hora. Responde 202 com o id e o `Location`. | Parking | USUARIO |
| RF-03 | Cobrar o agendamento automaticamente, com o valor fixo da tarifa | Parking → Payment | sistema |
| RF-04 | Confirmar o agendamento quando o pagamento é aprovado | Parking | sistema |
| RF-05 | Desfazer a reserva quando o pagamento é recusado | Parking | sistema |
| RF-06 | Expirar agendamentos sem pagamento dentro do prazo | Parking | sistema |
| RF-07 | Cancelar agendamento confirmado, com reembolso parcial ou total | Parking → Payment | USUARIO |
| RF-08 | Gerar o QR code de um agendamento confirmado | Parking | USUARIO |
| RF-09 | Registrar entrada pela catraca, validando o QR, e gerar a nota com a foto | Parking Control | Dispositivo |
| RF-10 | Registrar saída pela catraca, fechando a sessão | Parking Control | Dispositivo |
| RF-11 | Permitir abertura manual da cancela por um operador, com motivo registrado | Parking Control | OPERADOR |
| RF-12 | Listar entradas de um dia | Parking Control | OPERADOR |
| RF-13 | Listar as notas e acessar a foto de cada uma | Parking Control | USUARIO (as suas), OPERADOR, ADMIN |
| RF-14 | Limpar notas e fotos anteriores a uma data | Parking Control | ADMIN |
| RF-15 | Listar as notificações do usuário | Notification | USUARIO |
| RF-16 | Enviar aviso ao usuário em cada evento relevante | Notification | sistema |
| RF-17 | Mostrar os agendamentos do dia | Parking Control (CQRS: modelo de leitura) | OPERADOR |

## 6. Regras de negócio

| ID | Regra | Valor (variável de ambiente) |
|---|---|---|
| RN-01 | Cada janela de 1 hora tem capacidade fixa de vagas | `VAGAS_POR_JANELA=50` |
| RN-02 | O pagamento é antecipado, no momento do agendamento | — |
| RN-03 | O prazo para pagamento é de 90 minutos. Passado o prazo, o agendamento expira. | `PRAZO_PAGAMENTO_MIN=90` |
| RN-04 | Cancelamento até 30 minutos depois da confirmação: reembolso de 100% | `CANCELAMENTO_JANELA_MIN=30` |
| RN-05 | Cancelamento depois desse prazo: reembolso de 50% | `CANCELAMENTO_PERCENTUAL_TARDIO=0.5` |
| RN-06 | Cancelamento só é permitido antes do início da janela | — (ver decisão D-05) |
| RN-07 | A entrada exige QR válido (assinatura, validade e agendamento confirmado) e não pode haver sessão aberta para o mesmo agendamento | — |
| RN-08 | A saída só é válida com sessão aberta. Não há nova cobrança. | — |
| RN-09 | A foto da frente do carro é guardada até a limpeza de notas. Não há expiração automática. | — |
| RN-10 | Se a foto falhar, a entrada segue e a nota fica marcada como pendente de foto | — |
| RN-11 | A abertura manual exige agendamento confirmado e fica registrada com o motivo e o operador | — |
| RN-12 | A tarifa é fixa por agendamento | `TARIFA=10.00` |
| RN-13 | O Payment simula o banco. Latência e taxa de recusa são configuráveis. | `BANCO_LATENCIA_MIN_MS`, `BANCO_LATENCIA_MAX_MS`, `BANCO_TAXA_FALHA` |
| RN-14 | Pagamento aprovado depois da expiração ou do cancelamento gera estorno integral (F7) | — |

## 7. Requisitos de sistemas distribuídos (R1 a R6)

Requisitos do enunciado, com a implementação prevista e o status atual.

| ID | Requisito | Como é atendido | Verificação |
|---|---|---|---|
| R1 | Entrega at-least-once com idempotência | Tabela `mensagem_processada` gravada na mesma transação do efeito. Mensagem repetida é ignorada. | **Parking Control:** testado (`test_evento_duplicado`). Parking, Payment e Notification: código escrito, não executado. |
| R2 | Controle de concorrência, sem venda dupla | Reserva com `UPDATE ... WHERE ocupadas < capacidade`. Transições de estado condicionais. Versão otimista em `agendamento`. Índice único parcial para sessão aberta. | **Parking Control:** índice testado. Reserva de vaga (F5): código escrito, não executado. |
| R3 | API assíncrona com 202 | `POST /api/agendamentos` responde 202 com `Location`. O cliente consulta o status. | Código escrito no Parking, não executado. |
| R4 | Consumidores concorrentes | Notification com 2 réplicas na mesma fila. Ordenação discutida na apresentação. | Não implementado ainda. |
| R5 | Dependência instável simulada | Payment com latência e taxa de recusa por variável de ambiente | Código escrito no Payment, não executado. |
| R6 | Reconexão do broker sem reinício | Parking Control: laço com reconexão. Parking: Spring AMQP. Notification: laço com backoff. Outbox reenvia pendentes. | Parking Control: código escrito, não testado contra broker. |

## 8. Conformidade com o enunciado

| Exigência | Como está | Status |
|---|---|---|
| Mínimo de 4 microsserviços | Parking, Parking Control, Payment e Notification | Desenhado e parcialmente implementado |
| Mínimo de 3 linguagens | Java 25 (Parking, Payment), Python 3.13 (Parking Control), TypeScript/Node 22+ com NestJS 12 (Notification) | Três linguagens confirmadas |
| Comunicação por mensageria assíncrona | RabbitMQ com exchange `estacionamento`, filas quorum e DLQ | Topologia criada, não carregada no broker |
| Consumo de serviços de nuvem, com mensageria obrigatória | Mensageria: RabbitMQ em contêiner próprio. Armazenamento: S3. Segredos: Secrets Manager. A regra exige duas categorias gerenciadas além da mensageria, e S3 e Secrets Manager cumprem isso. | Atendido, ver doc 2 |
| MiniStack como provedor | Região sa-east-1. S3 e Secrets Manager confirmados na lista de serviços do MiniStack (versão 1.5.41) | Confirmado |
| Registro do tema antes do código | Rascunho pronto no plano | **Confirmar envio** |
| Justificativa de cada serviço de nuvem | Ver doc 2, seção 3 | Texto pronto, falta levar à apresentação |
| Justificativa do broker | Ver doc 2, seção 4 | Texto pronto |
| Banco por serviço | Quatro bancos PostgreSQL, um por serviço. Nenhum serviço acessa o banco de outro. | Atendido no compose |
| Contratos explícitos | `contracts/` com JSON Schema, envelope padrão e um schema por tipo de evento | Atendido e validado com exemplos |
| Envelope padrão | `messageId`, `correlationId`, `type`, `version`, `occurredAt`, `payload` | Atendido |
| Dockerfile e health check em cada serviço | Dockerfile em cada serviço. `/health` em Parking, Payment, Parking Control. Notification ainda não tem. | Parcial |
| `docker compose up` sobe tudo | Compose inclui infra, broker, bancos, Parking, Payment e gateway. Faltam Parking Control e Notification. | **Não validado** (sem Docker neste ambiente) |
| Infraestrutura por scripts versionados | Terraform (`infra/`) cria bucket e segredos. RabbitMQ carrega `definitions.json`. | Terraform validado sintaticamente, não aplicado |
| Cenários F1 a F8 | Não automatizados ainda | Pendente |
| Teste de ponta a ponta | Não feito | Pendente |

## 9. Bônus

| Item | Valor | Situação |
|---|---|---|
| Infraestrutura como código (Terraform) | até 0,2 | Implementado, falta aplicar e demonstrar |
| Tracing com OpenTelemetry | até 0,2 | Não planejado no escopo atual |
| Autoescala de consumidor | até 0,2 | Não planejado no escopo atual |
| CQRS para as consultas | até 0,2 | A projeção de agendamentos no Parking Control é um modelo de leitura parcial, mas não é um CQRS demonstrado |
| Versionamento de eventos | até 0,2 | Não implementado |

Só vale o bônus demonstrado na apresentação. O total do bônus é limitado a 1,0, e a nota final não passa de 10.

## 10. Decisões de produto registradas

| ID | Decisão | Origem |
|---|---|---|
| D-01 | Cobrança antecipada, no agendamento | Grupo |
| D-02 | Entrada só por QR code. Sem leitura de placa. | Grupo |
| D-03 | Foto da frente do carro, guardada até a limpeza das notas | Grupo |
| D-04 | Capacidade de 50 vagas por janela de 1 hora | Indicação do plano, aceita pelo grupo |
| D-05 | Cancelamento só antes do início da janela (e não "sem sessão aberta"), porque o Parking não conhece as sessões. Pode ser revisto com um evento de entrada consumido pelo Parking. | Decisão técnica do plano |
| D-06 | Falha do QR: operador abre a cancela manualmente, com motivo | Indicação do plano, aceita pelo grupo |
| D-07 | Interface: página web simples, sem framework | Grupo |
| D-08 | Login com perfis USUARIO, OPERADOR e ADMIN | Grupo |
| D-09 | Infraestrutura com Terraform | Grupo |
| D-10 | Repositório Git criado pelo grupo | Grupo |
