package br.furb.estacionamento.control.infra;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Outbox: o evento é gravado na mesma transação da mudança de estado. */
@Component
public class Outbox {

    private final JdbcTemplate jdbc;

    public Outbox(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public String gravar(String tipo, String routingKey, String correlationId, Map<String, Object> payload) {
        ObjectNode env = Envelope.novo(tipo, correlationId, payload);
        String messageId = env.get("messageId").asText();
        jdbc.update("insert into outbox(message_id, routing_key, tipo, envelope) values (?, ?, ?, ?::jsonb)",
                UUID.fromString(messageId), routingKey, tipo, env.toString());
        return messageId;
    }

    /** R1: true se o messageId é novo; false se a mensagem já foi processada. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean registrarProcessada(String messageId, String tipo) {
        return jdbc.update("insert into mensagem_processada(message_id, tipo) values (?, ?) on conflict do nothing",
                UUID.fromString(messageId), tipo) == 1;
    }
}
