package br.furb.estacionamento.parking.infra;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Publica a outbox com publisher confirm. Se o broker estiver fora, as linhas ficam com
 * publicado_em nulo e são reenviadas na próxima rodada (R6, F6). Entrega at-least-once:
 * os consumidores são idempotentes (R1).
 */
@Component
public class OutboxRelay {

    private record Pendente(long id, String routingKey, String envelope) {}

    private final JdbcTemplate jdbc;
    private final RabbitTemplate rabbit;
    private final String exchange;
    private volatile boolean falhando;

    public OutboxRelay(JdbcTemplate jdbc, RabbitTemplate rabbit,
                       @Value("${app.exchange:estacionamento}") String exchange) {
        this.jdbc = jdbc;
        this.rabbit = rabbit;
        this.exchange = exchange;
    }

    @Scheduled(fixedDelayString = "${app.outbox-intervalo-ms:500}")
    public void publicar() {
        List<Pendente> pendentes = jdbc.query(
                "select id, routing_key, envelope::text from outbox where publicado_em is null order by id limit 100",
                (rs, i) -> new Pendente(rs.getLong(1), rs.getString(2), rs.getString(3)));
        if (pendentes.isEmpty()) {
            try {
                rabbit.execute(canal -> null); // mantém a conexão (e o /health) atualizada mesmo sem eventos
            } catch (Exception e) {
                RabbitConfig.BROKER_UP.set(false);
            }
            return;
        }
        for (Pendente p : pendentes) {
            JsonNode env;
            try {
                env = Envelope.JSON.readTree(p.envelope());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            Message msg = MessageBuilder.withBody(p.envelope().getBytes(StandardCharsets.UTF_8))
                    .setContentType("application/json")
                    .setMessageId(env.get("messageId").asText())
                    .setCorrelationId(env.get("correlationId").asText())
                    .setType(env.get("type").asText())
                    .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                    .build();
            try {
                rabbit.invoke(ops -> {
                    ops.send(exchange, p.routingKey(), msg);
                    ops.waitForConfirmsOrDie(5000);
                    return null;
                });
            } catch (Exception e) {
                if (!falhando) {
                    Log.erro("broker indisponível; outbox acumulando (" + e.getClass().getSimpleName() + ")",
                            null, null, null, "pendentes", pendentes.size());
                }
                falhando = true;
                return;
            }
            if (falhando) {
                Log.info("broker de volta; drenando outbox", null, null, null);
                falhando = false;
            }
            jdbc.update("update outbox set publicado_em = now() where id = ?", p.id());
            Log.info("publicado", env.get("correlationId").asText(), env.get("messageId").asText(),
                    env.get("type").asText(), "routingKey", p.routingKey());
        }
    }
}
