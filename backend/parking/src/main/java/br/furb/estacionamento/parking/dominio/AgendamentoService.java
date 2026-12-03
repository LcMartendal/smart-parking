package br.furb.estacionamento.parking.dominio;

import br.furb.estacionamento.parking.infra.Envelope;
import br.furb.estacionamento.parking.infra.Log;
import br.furb.estacionamento.parking.infra.Outbox;
import br.furb.estacionamento.parking.infra.Trace;
import br.furb.estacionamento.parking.seguranca.Autenticacao.Usuario;
import br.furb.estacionamento.parking.seguranca.Jwt;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AgendamentoService {

    public record Agendamento(UUID id, UUID usuarioId, UUID correlationId, Instant inicio, Instant fim, String status,
                              BigDecimal valor, Instant criadoEm, Instant expiraEm, Instant confirmadoEm,
                              Instant canceladoEm, String motivo, BigDecimal percentualReembolso, int versao) {

        Map<String, Object> json() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id.toString());
            m.put("usuarioId", usuarioId.toString());
            m.put("correlationId", correlationId.toString());
            m.put("inicio", Envelope.iso(inicio));
            m.put("fim", Envelope.iso(fim));
            m.put("status", status);
            m.put("valor", valor);
            m.put("criadoEm", Envelope.iso(criadoEm));
            m.put("expiraEm", Envelope.iso(expiraEm));
            m.put("confirmadoEm", Envelope.iso(confirmadoEm));
            m.put("canceladoEm", Envelope.iso(canceladoEm));
            m.put("motivo", motivo);
            m.put("percentualReembolso", percentualReembolso);
            m.put("versao", versao);
            return m;
        }
    }

    private static final String COLUNAS = "id, usuario_id, correlation_id, inicio, fim, status, valor, criado_em, "
            + "expira_em, confirmado_em, cancelado_em, motivo, percentual_reembolso, versao";

    private final JdbcTemplate jdbc;
    private final Outbox outbox;
    private final Regras regras;
    private final String chaveQr;

    public AgendamentoService(JdbcTemplate jdbc, Outbox outbox, Regras regras,
                              @Value("${app.qr-key}") String chaveQr) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.regras = regras;
        this.chaveQr = chaveQr;
    }

    private static Instant instante(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    private static Agendamento mapear(ResultSet rs, int i) throws SQLException {
        return new Agendamento((UUID) rs.getObject("id"), (UUID) rs.getObject("usuario_id"),
                (UUID) rs.getObject("correlation_id"), instante(rs, "inicio"), instante(rs, "fim"),
                rs.getString("status"), rs.getBigDecimal("valor"), instante(rs, "criado_em"),
                instante(rs, "expira_em"), instante(rs, "confirmado_em"), instante(rs, "cancelado_em"),
                rs.getString("motivo"), rs.getBigDecimal("percentual_reembolso"), rs.getInt("versao"));
    }

    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }

    @Transactional
    public Map<String, Object> criar(Usuario u, Instant inicio) {
        if (inicio.truncatedTo(ChronoUnit.HOURS).compareTo(inicio) != 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "o início deve ser uma hora cheia");
        }
        if (!inicio.isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "a janela já começou");
        }
        jdbc.update("insert into janela(inicio, capacidade, ocupadas) values (?, ?, 0) on conflict do nothing",
                ts(inicio), regras.vagasPorJanela);
        int reservou = jdbc.update(
                "update janela set ocupadas = ocupadas + 1 where inicio = ? and ocupadas < capacidade", ts(inicio));
        if (reservou == 0) {

            Log.info("reserva recusada: janela lotada", UUID.randomUUID().toString(), null, "AgendamentoCriado",
                    "usuarioId", u.id(), "inicio", inicio);
            throw new ResponseStatusException(HttpStatus.CONFLICT, "janela lotada");
        }
        UUID id = UUID.randomUUID();
        UUID correlationId = UUID.randomUUID();
        Instant agora = Instant.now();
        Instant expira = agora.plus(regras.prazoPagamento);
        Instant fim = inicio.plus(regras.duracaoJanela);
        jdbc.update("insert into agendamento(id, usuario_id, correlation_id, inicio, fim, status, valor, criado_em, "
                        + "expira_em) values (?, ?, ?, ?, ?, 'AGUARDANDO_PAGAMENTO', ?, ?, ?)",
                id, u.id(), correlationId, ts(inicio), ts(fim), regras.tarifa, ts(agora), ts(expira));

        jdbc.update("insert into cobranca(id, agendamento_id, valor, status, traceparent) "
                        + "values (?, ?, ?, 'PENDENTE', ?)",
                UUID.randomUUID(), id, regras.tarifa, Trace.traceparentAtual());
        String mid = outbox.gravar("AgendamentoCriado", "agendamento.criado", correlationId.toString(),
                Map.of("agendamentoId", id.toString(), "usuarioId", u.id().toString(),
                        "inicio", Envelope.iso(inicio), "fim", Envelope.iso(fim), "expiraEm", Envelope.iso(expira)));
        Log.info("agendamento criado, cobrança pendente", correlationId.toString(), mid, "AgendamentoCriado",
                "agendamentoId", id, "inicio", inicio);
        return Map.of("id", id.toString(), "status", "AGUARDANDO_PAGAMENTO", "expiraEm", Envelope.iso(expira));
    }

    public Agendamento buscar(UUID id) {
        List<Agendamento> r = jdbc.query("select " + COLUNAS + " from agendamento where id = ?",
                AgendamentoService::mapear, id);
        if (r.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "agendamento não encontrado");
        }
        return r.get(0);
    }

    public Map<String, Object> consultar(Usuario u, UUID id) {
        Agendamento a = buscar(id);
        if (!u.ehOperador() && !a.usuarioId().equals(u.id())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "agendamento não encontrado");
        }
        return a.json();
    }

    public List<Map<String, Object>> doUsuario(Usuario u) {
        return jdbc.query("select " + COLUNAS + " from agendamento where usuario_id = ? order by inicio desc limit 200",
                AgendamentoService::mapear, u.id()).stream().map(Agendamento::json).toList();
    }

    public Map<String, Object> qr(Usuario u, UUID id) {
        Agendamento a = buscar(id);
        if (!a.usuarioId().equals(u.id())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "agendamento não encontrado");
        }
        if (!"CONFIRMADO".equals(a.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "agendamento não confirmado (" + a.status() + ")");
        }
        String token = Jwt.assinar(Map.of(
                "sub", a.id().toString(),
                "usuarioId", a.usuarioId().toString(),
                "jti", UUID.randomUUID().toString(),
                "iat", Instant.now().getEpochSecond(),
                "nbf", a.inicio().getEpochSecond(),
                "exp", a.fim().getEpochSecond()), chaveQr);
        return Map.of("agendamentoId", a.id().toString(), "qr", token, "validoAte", Envelope.iso(a.fim()));
    }

    @Transactional
    public Map<String, Object> cancelar(Usuario u, UUID id) {
        Agendamento a = buscar(id);
        if (!a.usuarioId().equals(u.id())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "agendamento não encontrado");
        }
        if (!"CONFIRMADO".equals(a.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "só agendamento confirmado pode ser cancelado ("
                    + a.status() + ")");
        }
        Instant agora = Instant.now();
        if (!agora.isBefore(a.inicio())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "a janela já começou (D-05)");
        }
        boolean noPrazo = !agora.isAfter(a.confirmadoEm().plus(regras.janelaCancelamento));
        BigDecimal pct = noPrazo ? BigDecimal.ONE : regras.percentualTardio;
        String motivo = noPrazo ? "CANCELAMENTO_JANELA" : "CANCELAMENTO_TARDIO";
        BigDecimal valor = a.valor().multiply(pct).setScale(2, RoundingMode.HALF_UP);

        if (valor.signum() == 0) {
            int n = jdbc.update("update agendamento set status = 'CANCELADO', cancelado_em = now(), motivo = ?, "
                    + "percentual_reembolso = 0, versao = versao + 1 where id = ? and status = 'CONFIRMADO' and versao = ?",
                    motivo, id, a.versao());
            exigirUma(n);
            liberarVaga(a.inicio());
            publicarCancelado(a, motivo, BigDecimal.ZERO);
            return Map.of("id", id.toString(), "status", "CANCELADO", "percentualReembolso", 0);
        }

        int n = jdbc.update("update agendamento set status = 'CANCELAMENTO_SOLICITADO', motivo = ?, "
                + "percentual_reembolso = ?, versao = versao + 1 where id = ? and status = 'CONFIRMADO' and versao = ?",
                motivo, pct, id, a.versao());
        exigirUma(n);
        pedirEstorno(id, valor, motivo);
        Log.info("cancelamento solicitado, estorno pendente", a.correlationId().toString(), null, null,
                "agendamentoId", id, "percentual", pct);
        return Map.of("id", id.toString(), "status", "CANCELAMENTO_SOLICITADO", "percentualReembolso", pct,
                "valorReembolso", valor);
    }

    private static void exigirUma(int n) {
        if (n != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "o agendamento mudou; tente de novo");
        }
    }

    @Transactional
    public Map<String, Object> definirCapacidade(Instant inicio, int capacidade) {
        try {
            jdbc.update("insert into janela(inicio, capacidade, ocupadas) values (?, ?, 0) "
                    + "on conflict (inicio) do update set capacidade = excluded.capacidade", ts(inicio), capacidade);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "capacidade menor que as vagas já ocupadas");
        }
        return janela(inicio);
    }

    public Map<String, Object> janela(Instant inicio) {
        List<Map<String, Object>> r = jdbc.queryForList(
                "select capacidade, ocupadas from janela where inicio = ?", ts(inicio));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("inicio", Envelope.iso(inicio));
        m.put("capacidade", r.isEmpty() ? regras.vagasPorJanela : r.get(0).get("capacidade"));
        m.put("ocupadas", r.isEmpty() ? 0 : r.get(0).get("ocupadas"));
        return m;
    }

    @Transactional
    public void aplicarCobranca(UUID cobrancaId, boolean aprovada) {
        List<UUID> r = jdbc.queryForList("update cobranca set status = ?, atualizada_em = now() "
                + "where id = ? and status = 'ENVIADA_AO_BANCO' returning agendamento_id", UUID.class,
                aprovada ? "APROVADA" : "RECUSADA", cobrancaId);
        if (r.isEmpty()) {
            return;
        }
        UUID id = r.get(0);
        if (aprovada) {
            int n = jdbc.update("update agendamento set status = 'CONFIRMADO', confirmado_em = now(), pagamento_id = ?, "
                    + "versao = versao + 1 where id = ? and status = 'AGUARDANDO_PAGAMENTO'", cobrancaId, id);
            Agendamento a = buscar(id);
            if (n == 1) {

                String mid = outbox.gravar("AgendamentoConfirmado", 2, "agendamento.confirmado",
                        a.correlationId().toString(),
                        Map.of("agendamentoId", id.toString(), "usuarioId", a.usuarioId().toString(),
                                "inicio", Envelope.iso(a.inicio()), "fim", Envelope.iso(a.fim()),
                                "confirmadoEm", Envelope.iso(a.confirmadoEm()), "valor", a.valor()));
                Log.info("cobrança aprovada, agendamento confirmado", a.correlationId().toString(), mid,
                        "AgendamentoConfirmado", "agendamentoId", id);
            } else {

                pedirEstorno(id, a.valor(), "EXPIRACAO_TARDIA");
                Log.info("aprovação tardia: agendamento em " + a.status() + ", estorno integral solicitado",
                        a.correlationId().toString(), null, null, "agendamentoId", id);
            }
            return;
        }
        int n = jdbc.update("update agendamento set status = 'CANCELADO', cancelado_em = now(), "
                + "motivo = 'PAGAMENTO_RECUSADO', percentual_reembolso = 0, versao = versao + 1 "
                + "where id = ? and status = 'AGUARDANDO_PAGAMENTO'", id);
        Agendamento a = buscar(id);
        if (n == 1) {
            liberarVaga(a.inicio());
            publicarCancelado(a, "PAGAMENTO_RECUSADO", BigDecimal.ZERO);
            Log.info("cobrança recusada: agendamento cancelado e vaga liberada", a.correlationId().toString(), null,
                    null, "agendamentoId", id);
        } else {
            Log.info("recusa sem efeito, agendamento em " + a.status(), a.correlationId().toString(), null, null,
                    "agendamentoId", id);
        }
    }

    @Transactional
    public void aplicarEstorno(UUID cobrancaId) {
        List<UUID> r = jdbc.queryForList("update cobranca set status = 'ESTORNADA', atualizada_em = now() "
                + "where id = ? and status = 'ESTORNO_PENDENTE' returning agendamento_id", UUID.class, cobrancaId);
        if (r.isEmpty()) {
            return;
        }
        UUID id = r.get(0);
        int n = jdbc.update("update agendamento set status = 'CANCELADO', cancelado_em = now(), versao = versao + 1 "
                + "where id = ? and status = 'CANCELAMENTO_SOLICITADO'", id);
        Agendamento a = buscar(id);
        if (n == 1) {
            liberarVaga(a.inicio());
            publicarCancelado(a, a.motivo(), a.percentualReembolso());
            Log.info("estorno concluído: agendamento cancelado e vaga liberada", a.correlationId().toString(), null,
                    null, "agendamentoId", id);
        } else {
            Log.info("estorno concluído (agendamento em " + a.status() + ")", a.correlationId().toString(), null,
                    null, "agendamentoId", id);
        }
    }

    @Transactional
    public int expirarVencidos() {
        List<Agendamento> vencidos = jdbc.query("update agendamento set status = 'EXPIRADO', cancelado_em = now(), "
                + "motivo = 'PRAZO_PAGAMENTO', versao = versao + 1 "
                + "where status = 'AGUARDANDO_PAGAMENTO' and expira_em < now() returning " + COLUNAS,
                AgendamentoService::mapear);
        for (Agendamento a : vencidos) {
            liberarVaga(a.inicio());
            String mid = outbox.gravar("AgendamentoExpirado", "agendamento.expirado", a.correlationId().toString(),
                    Map.of("agendamentoId", a.id().toString(), "usuarioId", a.usuarioId().toString()));
            Log.info("agendamento expirado sem pagamento, vaga liberada", a.correlationId().toString(), mid,
                    "AgendamentoExpirado", "agendamentoId", a.id());
        }
        return vencidos.size();
    }

    private void pedirEstorno(UUID agendamentoId, BigDecimal valor, String motivo) {
        jdbc.update("update cobranca set status = 'ESTORNO_PENDENTE', valor_estorno = ?, motivo_estorno = ?, "
                + "enviada_em = null, atualizada_em = now() where agendamento_id = ? and status = 'APROVADA'",
                valor, motivo, agendamentoId);
    }

    private void liberarVaga(Instant inicio) {
        jdbc.update("update janela set ocupadas = ocupadas - 1 where inicio = ? and ocupadas > 0", ts(inicio));
    }

    private void publicarCancelado(Agendamento a, String motivo, BigDecimal pct) {
        outbox.gravar("AgendamentoCancelado", "agendamento.cancelado", a.correlationId().toString(),
                Map.of("agendamentoId", a.id().toString(), "usuarioId", a.usuarioId().toString(),
                        "motivo", motivo == null ? "CANCELADO" : motivo,
                        "percentualReembolso", pct == null ? BigDecimal.ZERO : pct));
    }
}
