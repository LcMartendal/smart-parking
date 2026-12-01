package br.furb.estacionamento.control.infra;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Envelope padrão (contracts/envelope.schema.json). */
public record Envelope(String messageId, String correlationId, String type, int version, String occurredAt,
                       JsonNode payload) {

    public static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> CAMPOS =
            Set.of("messageId", "correlationId", "type", "version", "occurredAt", "payload");

    /** Mensagem inválida levanta MensagemInvalida; o consumidor faz nack com requeue (A3). */
    public static Envelope ler(byte[] corpo) {
        JsonNode n;
        try {
            n = JSON.readTree(corpo);
        } catch (Exception e) {
            throw new MensagemInvalida("JSON malformado: " + e.getMessage());
        }
        if (n == null || !n.isObject()) {
            throw new MensagemInvalida("envelope não é objeto");
        }
        for (String c : CAMPOS) {
            if (!n.hasNonNull(c)) {
                throw new MensagemInvalida("envelope sem " + c);
            }
        }
        n.fieldNames().forEachRemaining(f -> {
            if (!CAMPOS.contains(f)) {
                throw new MensagemInvalida("campo extra no envelope: " + f);
            }
        });
        uuid(n.get("messageId").asText(), "messageId");
        uuid(n.get("correlationId").asText(), "correlationId");
        if (!n.get("payload").isObject()) {
            throw new MensagemInvalida("payload não é objeto");
        }
        if (!n.get("version").isInt()) {
            throw new MensagemInvalida("version não é inteiro");
        }
        return new Envelope(n.get("messageId").asText(), n.get("correlationId").asText(), n.get("type").asText(),
                n.get("version").asInt(), n.get("occurredAt").asText(), n.get("payload"));
    }

    public static UUID uuid(String valor, String campo) {
        try {
            return UUID.fromString(valor);
        } catch (Exception e) {
            throw new MensagemInvalida(campo + " não é uuid: " + valor);
        }
    }

    public String texto(String campo) {
        JsonNode v = payload.get(campo);
        if (v == null || v.isNull()) {
            throw new MensagemInvalida("payload de " + type + " sem " + campo);
        }
        return v.asText();
    }

    public UUID uuid(String campo) {
        return uuid(texto(campo), campo);
    }

    public java.math.BigDecimal numero(String campo) {
        JsonNode v = payload.get(campo);
        if (v == null || !v.isNumber()) {
            throw new MensagemInvalida("payload de " + type + " sem número " + campo);
        }
        return v.decimalValue();
    }

    public static ObjectNode novo(String tipo, String correlationId, Map<String, Object> payload) {
        ObjectNode e = JSON.createObjectNode();
        e.put("messageId", UUID.randomUUID().toString());
        e.put("correlationId", correlationId);
        e.put("type", tipo);
        e.put("version", 1);
        e.put("occurredAt", iso(Instant.now()));
        e.set("payload", JSON.valueToTree(payload));
        return e;
    }

    public static String iso(Instant i) {
        return i == null ? null : i.truncatedTo(ChronoUnit.MILLIS).toString();
    }

    public static class MensagemInvalida extends RuntimeException {
        public MensagemInvalida(String msg) {
            super(msg);
        }
    }
}
