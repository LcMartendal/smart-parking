package br.furb.estacionamento.control.infra;

import java.net.InetAddress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** A6: toda linha tem service, replica, correlationId, messageId e type. */
public final class Log {

    private static final Logger LOG = LoggerFactory.getLogger("parking-control");
    private static final String SERVICO = "parking-control";
    private static final String REPLICA = replica();

    private Log() {}

    private static String replica() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "desconhecida";
        }
    }

    public static void info(String msg, String correlationId, String messageId, String type, Object... extras) {
        LOG.info(linha(msg, correlationId, messageId, type, extras));
    }

    public static void erro(String msg, String correlationId, String messageId, String type, Object... extras) {
        LOG.warn(linha(msg, correlationId, messageId, type, extras));
    }

    private static String linha(String msg, String correlationId, String messageId, String type, Object... extras) {
        StringBuilder sb = new StringBuilder()
                .append("service=").append(SERVICO)
                .append(" replica=").append(REPLICA)
                .append(" correlationId=").append(correlationId == null ? "-" : correlationId)
                .append(" messageId=").append(messageId == null ? "-" : messageId)
                .append(" type=").append(type == null ? "-" : type)
                .append(" msg=\"").append(msg.replaceAll("\\s*[\\r\\n]+\\s*", " ")).append('"'); // uma linha por evento
        for (int i = 0; i + 1 < extras.length; i += 2) {
            sb.append(' ').append(extras[i]).append('=').append(extras[i + 1]);
        }
        return sb.toString();
    }
}
