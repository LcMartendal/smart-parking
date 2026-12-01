#!/bin/sh
# Com load_definitions o RabbitMQ não cria o usuário padrão (RABBITMQ_DEFAULT_USER).
# A senha vem do .env e não pode ficar no definitions.json (versionado), então o
# usuário é criado aqui, logo depois do boot. O healthcheck só passa quando ele existe.
set -e

(
  # Num volume novo, quem cria o .erlang.cookie tem de ser o servidor (usuário rabbitmq). Se o
  # rabbitmqctl (root) rodar antes, ele cria o cookie como root e o servidor não consegue lê-lo.
  until [ -f /var/lib/rabbitmq/.erlang.cookie ]; do sleep 1; done
  # o nó ainda não existe nos primeiros segundos: insiste até ele responder
  until rabbitmqctl -q await_startup > /dev/null 2>&1; do sleep 2; done
  if rabbitmqctl -q list_users | cut -f1 | grep -qx "$RABBITMQ_USER"; then
    rabbitmqctl -q change_password "$RABBITMQ_USER" "$RABBITMQ_PASSWORD"
  else
    rabbitmqctl -q add_user "$RABBITMQ_USER" "$RABBITMQ_PASSWORD"
  fi
  rabbitmqctl -q set_user_tags "$RABBITMQ_USER" administrator
  rabbitmqctl -q set_permissions -p / "$RABBITMQ_USER" '.*' '.*' '.*'
  echo "usuário $RABBITMQ_USER pronto"
) &

exec docker-entrypoint.sh rabbitmq-server
