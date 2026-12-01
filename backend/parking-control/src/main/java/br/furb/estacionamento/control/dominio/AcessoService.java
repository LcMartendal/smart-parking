package br.furb.estacionamento.control.dominio;

import br.furb.estacionamento.control.infra.Armazenamento;
import br.furb.estacionamento.control.infra.Envelope;
import br.furb.estacionamento.control.infra.Log;
import br.furb.estacionamento.control.infra.Outbox;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** Catraca (RF-09..11), consultas (RF-12, RF-13, RF-17 como modelo de leitura) e limpeza manual (RF-14). */
@Service
public class AcessoService {

    private record Projetado(UUID id, UUID usuarioId, UUID correlationId, String status) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Outbox outbox;
    private final Armazenamento s3;
    private final ZoneId fuso;

    public AcessoService(JdbcTemplate jdbc, TransactionTemplate tx, Outbox outbox, Armazenamento s3,
                         @Value("${FUSO_LOCAL:America/Sao_Paulo}") String fuso) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.outbox = outbox;
        this.s3 = s3;
        this.fuso = ZoneId.of(fuso);
    }

    public LocalDate hoje() {
        return LocalDate.now(fuso); // o contêiner roda em UTC: "hoje" é o dia local
    }

    // ------------------------------------------------------------------ catraca

    private Projetado confirmado(UUID ag) {
        List<Projetado> r = jdbc.query("select agendamento_id, usuario_id, correlation_id, status "
                        + "from agendamento_projetado where agendamento_id = ?",
                (rs, i) -> new Projetado((UUID) rs.getObject(1), (UUID) rs.getObject(2), (UUID) rs.getObject(3),
                        rs.getString(4)), ag);
        if (r.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "agendamento desconhecido");
        }
        if (!"CONFIRMADO".equals(r.get(0).status())) { // RN-07 / RN-17: PENDENTE ainda não abre
            throw new ResponseStatusException(HttpStatus.CONFLICT, "agendamento não confirmado (" + r.get(0).status() + ")");
        }
        return r.get(0);
    }

    public static byte[] decodificarFoto(String b64) {
        if (b64 == null || b64.isBlank()) {
            return null;
        }
        if (b64.startsWith("data:") && b64.contains(",")) {
            b64 = b64.substring(b64.indexOf(',') + 1);
        }
        try {
            return Base64.getDecoder().decode(b64);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "foto não está em base64");
        }
    }

    /** RF-09 / RN-07. */
    public Map<String, Object> entrada(UUID ag, byte[] foto) {
        Projetado p = confirmado(ag);
        Integer aberta = jdbc.queryForObject(
                "select count(*) from sessao where agendamento_id = ? and status = 'ABERTA'", Integer.class, ag);
        if (aberta != null && aberta > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "já existe sessão aberta para este agendamento");
        }
        return abrirSessao(p, "QR", foto, null, null);
    }

    /** RF-11 / RN-11. */
    public Map<String, Object> aberturaManual(UUID ag, String motivo, UUID operador) {
        return abrirSessao(confirmado(ag), "OPERADOR", null, motivo, operador);
    }

    private Map<String, Object> abrirSessao(Projetado p, String origem, byte[] foto, String motivo, UUID operador) {
        UUID sessaoId = UUID.randomUUID();
        String fotoKey = null;
        String fotoStatus = "SEM_FOTO";
        if (foto != null) {
            fotoKey = "fotos/" + sessaoId + ".jpg";
            try {
                s3.gravar(fotoKey, foto);
                fotoStatus = "OK";
            } catch (Exception e) { // RN-10: a entrada segue e a nota fica pendente
                Log.erro("falha ao gravar foto: " + e.getClass().getSimpleName(), p.correlationId().toString(), null, null);
                fotoStatus = "PENDENTE_FOTO";
            }
        }
        Instant agora = Instant.now();
        UUID notaId = UUID.randomUUID();
        String chave = fotoKey;
        String status = fotoStatus;
        String mid;
        try {
            mid = tx.execute(s -> {
                // o índice único parcial garante uma sessão aberta por agendamento, mesmo em corrida (R2)
                jdbc.update("insert into sessao(id, agendamento_id, usuario_id, status, origem, motivo, operador_id, "
                        + "entrada_em) values (?, ?, ?, 'ABERTA', ?, ?, ?, ?)",
                        sessaoId, p.id(), p.usuarioId(), origem, motivo, operador, Timestamp.from(agora));
                jdbc.update("insert into nota(id, sessao_id, agendamento_id, usuario_id, foto_key, foto_status, criada_em) "
                        + "values (?, ?, ?, ?, ?, ?, ?)", notaId, sessaoId, p.id(), p.usuarioId(), chave, status,
                        Timestamp.from(agora));
                Map<String, Object> payload = new HashMap<>(); // motivo e fotoKey podem ser nulos
                payload.put("sessaoId", sessaoId.toString());
                payload.put("agendamentoId", p.id().toString());
                payload.put("usuarioId", p.usuarioId().toString());
                payload.put("origem", origem);
                payload.put("motivo", motivo);
                payload.put("fotoKey", chave);
                payload.put("registradaEm", Envelope.iso(agora));
                return outbox.gravar("EntradaRegistrada", "acesso.entrada-registrada", p.correlationId().toString(),
                        payload);
            });
        } catch (DuplicateKeyException e) {
            if ("OK".equals(fotoStatus)) { // a entrada concorrente perdeu: não deixa foto órfã no bucket
                try {
                    s3.apagar(List.of(fotoKey));
                } catch (Exception ignorada) {
                    Log.erro("foto órfã não apagada: " + fotoKey, p.correlationId().toString(), null, null);
                }
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "já existe sessão aberta para este agendamento");
        }
        Log.info("entrada registrada", p.correlationId().toString(), mid, "EntradaRegistrada",
                "origem", origem, "fotoStatus", fotoStatus);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("abrir", true);
        r.put("sessaoId", sessaoId.toString());
        r.put("notaId", notaId.toString());
        r.put("fotoStatus", fotoStatus);
        return r;
    }

    /** RF-10 / RN-08. */
    public Map<String, Object> saida(UUID ag) {
        Instant agora = Instant.now();
        Object[] r = tx.execute(s -> {
            List<Object[]> fechada = jdbc.query("update sessao set status = 'FECHADA', saida_em = ? "
                    + "where agendamento_id = ? and status = 'ABERTA' returning id, usuario_id",
                    (rs, i) -> new Object[] {rs.getObject(1), rs.getObject(2)}, Timestamp.from(agora), ag);
            if (fechada.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "não há sessão aberta para este agendamento");
            }
            List<UUID> cor = jdbc.queryForList(
                    "select correlation_id from agendamento_projetado where agendamento_id = ?", UUID.class, ag);
            String correlationId = cor.isEmpty() || cor.get(0) == null ? UUID.randomUUID().toString() : cor.get(0).toString();
            String mid = outbox.gravar("SaidaRegistrada", "acesso.saida-registrada", correlationId, Map.of(
                    "sessaoId", fechada.get(0)[0].toString(), "agendamentoId", ag.toString(),
                    "usuarioId", fechada.get(0)[1].toString(), "registradaEm", Envelope.iso(agora)));
            return new Object[] {fechada.get(0)[0], correlationId, mid};
        });
        Log.info("saída registrada", (String) r[1], (String) r[2], "SaidaRegistrada");
        return Map.of("abrir", true, "sessaoId", r[0].toString());
    }

    // ------------------------------------------------------------------ consultas

    private Timestamp[] intervalo(LocalDate dia) {
        return new Timestamp[] {Timestamp.from(dia.atStartOfDay(fuso).toInstant()),
                Timestamp.from(dia.plusDays(1).atStartOfDay(fuso).toInstant())};
    }

    private static String iso(Timestamp t) {
        return t == null ? null : Envelope.iso(t.toInstant());
    }

    /** RF-12. */
    public List<Map<String, Object>> acessosDoDia(LocalDate dia) {
        Timestamp[] d = intervalo(dia);
        return jdbc.query("select * from sessao where entrada_em >= ? and entrada_em < ? order by entrada_em",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("sessaoId", rs.getString("id"));
                    m.put("agendamentoId", rs.getString("agendamento_id"));
                    m.put("usuarioId", rs.getString("usuario_id"));
                    m.put("status", rs.getString("status"));
                    m.put("origem", rs.getString("origem"));
                    m.put("motivo", rs.getString("motivo"));
                    m.put("operadorId", rs.getString("operador_id"));
                    m.put("entradaEm", iso(rs.getTimestamp("entrada_em")));
                    m.put("saidaEm", iso(rs.getTimestamp("saida_em")));
                    return m;
                }, d[0], d[1]);
    }

    /**
     * RF-17 servido pelo modelo de leitura (CQRS): o Parking (lado de comando) não é consultado. A
     * resposta sai da projeção montada pelos eventos e já junta a última sessão da catraca.
     */
    public List<Map<String, Object>> agendamentosDoDia(LocalDate dia) {
        Timestamp[] d = intervalo(dia);
        return jdbc.query("select p.*, s.entrada_em, s.saida_em from agendamento_projetado p "
                        + "left join lateral (select entrada_em, saida_em from sessao where agendamento_id = p.agendamento_id "
                        + "  order by entrada_em desc limit 1) s on true "
                        + "where p.inicio >= ? and p.inicio < ? order by p.inicio",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getString("agendamento_id"));
                    m.put("usuarioId", rs.getString("usuario_id"));
                    m.put("status", rs.getString("status"));
                    m.put("inicio", iso(rs.getTimestamp("inicio")));
                    m.put("fim", iso(rs.getTimestamp("fim")));
                    m.put("entradaEm", iso(rs.getTimestamp("entrada_em")));
                    m.put("saidaEm", iso(rs.getTimestamp("saida_em")));
                    m.put("atualizadoEm", iso(rs.getTimestamp("atualizado_em")));
                    return m;
                }, d[0], d[1]);
    }

    /** RF-13: o usuário vê só as suas (usuarioId != null); operador e admin veem todas. */
    public List<Map<String, Object>> notas(UUID usuarioId) {
        String sql = "select * from nota" + (usuarioId == null ? "" : " where usuario_id = ?")
                + " order by criada_em desc limit 500";
        Object[] args = usuarioId == null ? new Object[0] : new Object[] {usuarioId};
        return jdbc.query(sql, (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            String id = rs.getString("id");
            m.put("id", id);
            m.put("sessaoId", rs.getString("sessao_id"));
            m.put("agendamentoId", rs.getString("agendamento_id"));
            m.put("usuarioId", rs.getString("usuario_id"));
            m.put("fotoStatus", rs.getString("foto_status"));
            m.put("criadaEm", iso(rs.getTimestamp("criada_em")));
            m.put("fotoUrl", rs.getString("foto_key") != null && "OK".equals(rs.getString("foto_status"))
                    ? "/api/notas/" + id + "/foto" : null);
            return m;
        }, args);
    }

    /** RF-13 / RF-20: 404 se a nota não é do usuário, não tem foto ou a foto já foi apagada pela Lambda. */
    public byte[] foto(UUID notaId, UUID usuarioId) {
        List<Map<String, Object>> r = jdbc.queryForList(
                "select usuario_id, foto_key, foto_status from nota where id = ?", notaId);
        if (r.isEmpty() || (usuarioId != null && !usuarioId.equals(r.get(0).get("usuario_id")))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "nota não encontrada");
        }
        String chave = (String) r.get(0).get("foto_key");
        byte[] conteudo = chave == null || !"OK".equals(r.get(0).get("foto_status")) ? null : s3.ler(chave);
        if (conteudo == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "nota sem foto");
        }
        return conteudo;
    }

    /** RF-14: apaga notas (e fotos no S3) criadas antes de `ate`. */
    public Map<String, Object> limparNotas(LocalDate ate) {
        Timestamp limite = intervalo(ate)[0];
        List<String> chaves = new ArrayList<>();
        Integer notas = tx.execute(s -> {
            List<String> apagadas = jdbc.query("delete from nota where criada_em < ? returning coalesce(foto_key, '')",
                    (rs, i) -> rs.getString(1), limite);
            apagadas.stream().filter(k -> !k.isEmpty()).forEach(chaves::add);
            return apagadas.size();
        });
        if (!chaves.isEmpty()) {
            s3.apagar(chaves);
        }
        Log.info("limpeza de notas até " + ate, null, null, null, "notas", notas, "fotos", chaves.size());
        return Map.of("notasApagadas", notas, "fotosApagadas", chaves.size());
    }
}
