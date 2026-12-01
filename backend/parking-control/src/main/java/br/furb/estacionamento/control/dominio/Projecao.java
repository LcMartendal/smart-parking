package br.furb.estacionamento.control.dominio;

import br.furb.estacionamento.control.infra.Envelope;
import br.furb.estacionamento.control.infra.Envelope.MensagemInvalida;
import br.furb.estacionamento.control.infra.Outbox;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Projeção de acesso (pré-autorização, RN-17), alimentada por agendamento.*.
 *
 * <pre>
 *   criado     → PENDENTE   (a catraca ainda não abre)
 *   confirmado → CONFIRMADO (só a partir de PENDENTE; nunca reabre um estado terminal)
 *   cancelado  → CANCELADO  (compensação: desfaz a pré-autorização)
 *   expirado   → EXPIRADO   (compensação)
 * </pre>
 * Toda transição é condicional, então a ordem de chegada não importa (R4).
 */
@Service
public class Projecao {

    /** Campos obrigatórios da v1 de cada tipo. Versões maiores só acrescentam campos (leitor tolerante). */
    static final Map<String, List<String>> OBRIGATORIOS = Map.of(
            "AgendamentoCriado", List.of("agendamentoId", "usuarioId", "inicio", "fim", "expiraEm"),
            "AgendamentoConfirmado", List.of("agendamentoId", "usuarioId", "inicio", "fim", "confirmadoEm"),
            "AgendamentoCancelado", List.of("agendamentoId", "usuarioId", "motivo", "percentualReembolso"),
            "AgendamentoExpirado", List.of("agendamentoId", "usuarioId"));

    private final JdbcTemplate jdbc;
    private final Outbox outbox;

    public Projecao(JdbcTemplate jdbc, Outbox outbox) {
        this.jdbc = jdbc;
        this.outbox = outbox;
    }

    /** Contrato: tipo conhecido, versão ≥ 1 e campos da v1 presentes. Inválida → DLQ após as tentativas. */
    public static void validar(Envelope e) {
        List<String> campos = OBRIGATORIOS.get(e.type());
        if (campos == null) {
            throw new MensagemInvalida("tipo desconhecido: " + e.type());
        }
        if (e.version() < 1) {
            throw new MensagemInvalida("versão inválida: " + e.version());
        }
        for (String c : campos) {
            e.texto(c);
        }
        e.uuid("agendamentoId");
        e.uuid("usuarioId");
        for (String c : List.of("inicio", "fim")) {
            if (campos.contains(c)) {
                data(e, c);
            }
        }
    }

    static Timestamp data(Envelope e, String campo) {
        try {
            return Timestamp.from(OffsetDateTime.parse(e.texto(campo)).toInstant());
        } catch (java.time.format.DateTimeParseException ex) {
            throw new MensagemInvalida(campo + " não é data/hora: " + e.texto(campo));
        }
    }

    /** R1: messageId e efeito na mesma transação. Retorna false se a mensagem já foi processada. */
    @Transactional
    public boolean aplicar(Envelope e) {
        if (!outbox.registrarProcessada(e.messageId(), e.type())) {
            return false;
        }
        UUID ag = e.uuid("agendamentoId");
        UUID usuario = e.uuid("usuarioId");
        UUID correlationId = UUID.fromString(e.correlationId());
        switch (e.type()) {
            case "AgendamentoCriado" -> jdbc.update(
                    "insert into agendamento_projetado(agendamento_id, usuario_id, correlation_id, inicio, fim, status) "
                            + "values (?, ?, ?, ?, ?, 'PENDENTE') on conflict (agendamento_id) do nothing",
                    ag, usuario, correlationId, data(e, "inicio"), data(e, "fim"));
            // se o "confirmado" chegar antes do "criado", a projeção nasce CONFIRMADO
            case "AgendamentoConfirmado" -> jdbc.update(
                    "insert into agendamento_projetado(agendamento_id, usuario_id, correlation_id, inicio, fim, status) "
                            + "values (?, ?, ?, ?, ?, 'CONFIRMADO') on conflict (agendamento_id) do update "
                            + "set status = 'CONFIRMADO', inicio = excluded.inicio, fim = excluded.fim, atualizado_em = now() "
                            + "where agendamento_projetado.status = 'PENDENTE'",
                    ag, usuario, correlationId, data(e, "inicio"), data(e, "fim"));
            default -> {
                String status = "AgendamentoCancelado".equals(e.type()) ? "CANCELADO" : "EXPIRADO";
                jdbc.update("insert into agendamento_projetado(agendamento_id, usuario_id, correlation_id, status) "
                        + "values (?, ?, ?, ?) on conflict (agendamento_id) do update "
                        + "set status = excluded.status, atualizado_em = now() "
                        + "where agendamento_projetado.status in ('PENDENTE', 'CONFIRMADO')",
                        ag, usuario, correlationId, status);
            }
        }
        return true;
    }
}
