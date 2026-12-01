package br.furb.estacionamento.parking.infra;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

/** Envelope padrão (contracts/envelope.schema.json). O Parking só publica, não consome. */
public final class Envelope {

    public static final ObjectMapper JSON = new ObjectMapper();

    private Envelope() {}

    public static ObjectNode novo(String tipo, int versao, String correlationId, Map<String, Object> payload) {
        ObjectNode e = JSON.createObjectNode();
        e.put("messageId", UUID.randomUUID().toString());
        e.put("correlationId", correlationId);
        e.put("type", tipo);
        e.put("version", versao);
        e.put("occurredAt", iso(Instant.now()));
        e.set("payload", JSON.valueToTree(payload));
        return e;
    }

    public static String iso(Instant i) {
        return i == null ? null : i.truncatedTo(ChronoUnit.MILLIS).toString();
    }
}
