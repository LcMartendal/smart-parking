#!/bin/sh

set -e

(

  until [ -f /var/lib/rabbitmq/.erlang.cookie ]; do sleep 1; done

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
