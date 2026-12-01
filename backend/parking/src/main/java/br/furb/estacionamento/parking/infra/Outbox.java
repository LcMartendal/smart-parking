package br.furb.estacionamento.parking.infra;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Outbox: o evento é gravado na mesma transação da mudança de estado e publicado pelo OutboxRelay. */
@Component
public class Outbox {

    private final JdbcTemplate jdbc;

    public Outbox(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public String gravar(String tipo, String routingKey, String correlationId, Map<String, Object> payload) {
        return gravar(tipo, 1, routingKey, correlationId, payload);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public String gravar(String tipo, int versao, String routingKey, String correlationId,
                         Map<String, Object> payload) {
        ObjectNode env = Envelope.novo(tipo, versao, correlationId, payload);
        String messageId = env.get("messageId").asText();
        jdbc.update("insert into outbox(message_id, routing_key, tipo, envelope) values (?, ?, ?, ?::jsonb)",
                UUID.fromString(messageId), routingKey, tipo, env.toString());
        return messageId;
    }
}
