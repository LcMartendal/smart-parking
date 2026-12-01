package br.furb.estacionamento.control;

import br.furb.estacionamento.control.infra.Envelope;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/** Monta envelopes como os que o Parking publica, para os testes. */
public final class Eventos {

    private Eventos() {}

    public static ObjectNode envelope(String tipo, int versao, UUID ag, UUID usuario) {
        ObjectNode e = Envelope.JSON.createObjectNode();
        e.put("messageId", UUID.randomUUID().toString());
        e.put("correlationId", UUID.randomUUID().toString());
        e.put("type", tipo);
        e.put("version", versao);
        e.put("occurredAt", Instant.now().toString());
        ObjectNode p = e.putObject("payload");
        p.put("agendamentoId", ag.toString());
        p.put("usuarioId", usuario.toString());
        Instant inicio = Instant.now().truncatedTo(ChronoUnit.HOURS);
        switch (tipo) {
            case "AgendamentoCriado" -> {
                p.put("inicio", inicio.toString());
                p.put("fim", inicio.plus(1, ChronoUnit.HOURS).toString());
                p.put("expiraEm", Instant.now().plus(90, ChronoUnit.MINUTES).toString());
            }
            case "AgendamentoConfirmado" -> {
                p.put("inicio", inicio.toString());
                p.put("fim", inicio.plus(1, ChronoUnit.HOURS).toString());
                p.put("confirmadoEm", Instant.now().toString());
            }
            case "AgendamentoCancelado" -> {
                p.put("motivo", "PAGAMENTO_RECUSADO");
                p.put("percentualReembolso", 0);
            }
            default -> { }
        }
        return e;
    }

    public static Envelope ler(ObjectNode e) {
        return Envelope.ler(e.toString().getBytes());
    }

    public static Envelope evento(String tipo, UUID ag, UUID usuario) {
        return ler(envelope(tipo, 1, ag, usuario));
    }
}
