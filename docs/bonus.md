# Bônus do projeto

Cada bônus vale até 0,2 e só conta se for demonstrado.

| Bônus | Implementação | Como demonstrar |
|---|---|---|
| Tracing distribuído com OpenTelemetry | Span por requisição HTTP (`TracingFilter`). O `traceparent` é guardado na cobrança e no outbox, vai no header do RabbitMQ e é continuado por Parking Control e Notification. Spans enviados ao Jaeger por OTLP/HTTP. | `bash scripts/cenarios/bonus-otel.sh` e a UI em http://localhost:16686 |
| Infraestrutura como código | Terraform em `infra/` (EC2 simuladas, rede, IAM, S3, segredos, Lambda, EventBridge). | `bash scripts/infra/verificar.sh` |
| Autoescala de um consumidor pela fila | `scripts/autoescala.sh` ajusta as réplicas do Notification pelo tamanho da fila. | `bash scripts/cenarios/bonus-autoescala.sh` |
| Modelo de leitura separado (CQRS) | Escrita no `parking-db`; consultas do operador e projeção no `control-db`. Com o parking parado, a leitura continua. | `bash scripts/cenarios/bonus-cqrs.sh` |
| Versionamento de eventos | `AgendamentoConfirmado` em v1 e v2 convivem. | `bash scripts/cenarios/bonus-versionamento.sh` |
