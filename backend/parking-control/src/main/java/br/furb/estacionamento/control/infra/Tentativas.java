package br.furb.estacionamento.control.infra;

import com.rabbitmq.client.Channel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

/**
 * A3 + F4: limite de 3 tentativas antes da DLQ.
 *
 * <p>No RabbitMQ 4, um basic.nack com requeue=true (AMQP 0.9.1) NÃO incrementa o
 * x-delivery-count da fila quorum; o broker só conta quando o consumidor cai com a mensagem
 * pendente. Sozinho, o x-delivery-limit=3 nunca dispararia para uma mensagem venenosa, que
 * voltaria para a fila para sempre. Por isso o consumidor conta as tentativas (por messageId,
 * ou hash do corpo) e, na terceira, faz nack sem requeue: a fila quorum faz o dead-letter para
 * o exchange estacionamento.dlx e a mensagem cai na .dlq. O x-delivery-limit continua valendo
 * para o caso de o consumidor morrer no meio (F2).
 */
public final class Tentativas {

    public static final int LIMITE = 3;
    private static final int MAX_CHAVES = 10_000;

    private static final Map<String, Integer> CONTAGEM = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Integer> e) {
            return size() > MAX_CHAVES;
        }
    };

    private Tentativas() {}

    /** Mensagem processada com sucesso (ack): esquece a contagem. */
    public static void concluir(Message m) {
        synchronized (CONTAGEM) {
            CONTAGEM.remove(chave(m));
        }
    }

    /** Falha: nack com requeue até a tentativa LIMITE-1; na última, nack sem requeue (DLQ). */
    public static void rejeitar(Channel canal, Message m, String motivo, String correlationId, String type)
            throws IOException {
        MessageProperties p = m.getMessageProperties();
        String chave = chave(m);
        long doBroker = numero(p.getHeaders().get("x-delivery-count"));
        int n;
        synchronized (CONTAGEM) {
            n = (int) Math.max(CONTAGEM.getOrDefault(chave, 0) + 1, doBroker + 1);
            if (n >= LIMITE) {
                CONTAGEM.remove(chave);
            } else {
                CONTAGEM.put(chave, n);
            }
        }
        String tentativa = n + "/" + LIMITE;
        if (n >= LIMITE) {
            Log.erro(motivo + "; limite atingido, nack sem requeue (DLQ)", correlationId, p.getMessageId(), type,
                    "tentativa", tentativa);
            canal.basicNack(p.getDeliveryTag(), false, false);
            return;
        }
        Log.erro(motivo + "; nack com requeue", correlationId, p.getMessageId(), type, "tentativa", tentativa);
        try {
            Thread.sleep(200L * n); // evita um laço quente de reentregas
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        canal.basicNack(p.getDeliveryTag(), false, true);
    }

    private static String chave(Message m) {
        String id = m.getMessageProperties().getMessageId();
        if (id != null && !id.isBlank()) {
            return id;
        }
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(m.getBody());
            return "sha256:" + HexFormat.of().formatHex(h);
        } catch (Exception e) {
            return "corpo:" + new String(m.getBody(), StandardCharsets.UTF_8).hashCode();
        }
    }

    private static long numero(Object v) {
        return v instanceof Number n ? n.longValue() : 0;
    }
}
