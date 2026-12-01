package br.furb.estacionamento.control.dominio;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.furb.estacionamento.control.BancoDeTeste;
import br.furb.estacionamento.control.Eventos;
import br.furb.estacionamento.control.infra.Armazenamento;
import br.furb.estacionamento.control.infra.Envelope;
import br.furb.estacionamento.control.infra.Outbox;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Testes de integração do Parking Control contra PostgreSQL e S3 (MiniStack) reais:
 * pré-autorização, idempotência, ordenação, catraca, foto, notas, CQRS e limpeza.
 */
@EnabledIfEnvironmentVariable(named = "TESTE_DB_URL", matches = ".+")
class ControlIT {

    private static final JdbcTemplate jdbc = BancoDeTeste.JDBC;
    private static final TransactionTemplate tx = BancoDeTeste.TX;
    private static final byte[] FOTO = "foto-de-teste-jpeg".getBytes();
    private static final ZoneId FUSO = ZoneId.of("America/Sao_Paulo");

    private final Outbox outbox = new Outbox(jdbc);
    private final Projecao projecao = new Projecao(jdbc, outbox);
    private final Armazenamento s3 = new Armazenamento(System.getenv().getOrDefault("BUCKET_COMPROVANTES",
            "estacionamento-comprovantes"));
    private final AcessoService acessos = new AcessoService(jdbc, tx, outbox, s3, "America/Sao_Paulo");

    private boolean aplicar(Envelope e) {
        return Boolean.TRUE.equals(tx.execute(s -> projecao.aplicar(e)));
    }

    private String status(UUID ag) {
        return jdbc.queryForObject("select status from agendamento_projetado where agendamento_id = ?", String.class, ag);
    }

    private UUID confirmado() {
        UUID ag = UUID.randomUUID();
        UUID u = UUID.randomUUID();
        aplicar(Eventos.evento("AgendamentoCriado", ag, u));
        aplicar(Eventos.evento("AgendamentoConfirmado", ag, u));
        return ag;
    }

    private int eventos(String tipo, UUID ag) {
        return jdbc.queryForObject("select count(*) from outbox where tipo = ? and envelope->'payload'->>'agendamentoId' = ?",
                Integer.class, tipo, ag.toString());
    }

    // ------------------------------------------------------------------ pré-autorização (RN-17)

    @Test
    void criadoViraPendenteEConfirmadoLiberaAEntrada() {
        UUID ag = UUID.randomUUID();
        UUID u = UUID.randomUUID();
        aplicar(Eventos.evento("AgendamentoCriado", ag, u));
        assertEquals("PENDENTE", status(ag));
        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> acessos.entrada(ag, null));
        assertEquals(HttpStatus.CONFLICT, e.getStatusCode()); // PENDENTE não abre a catraca
        aplicar(Eventos.evento("AgendamentoConfirmado", ag, u));
        assertEquals("CONFIRMADO", status(ag));
    }

    @Test
    void f1CompensacaoDesfazAPreAutorizacao() {
        UUID ag = UUID.randomUUID();
        UUID u = UUID.randomUUID();
        aplicar(Eventos.evento("AgendamentoCriado", ag, u));
        aplicar(Eventos.evento("AgendamentoCancelado", ag, u));
        assertEquals("CANCELADO", status(ag));
        UUID ag2 = UUID.randomUUID();
        aplicar(Eventos.evento("AgendamentoCriado", ag2, u));
        aplicar(Eventos.evento("AgendamentoExpirado", ag2, u));
        assertEquals("EXPIRADO", status(ag2));
    }

    @Test
    void r1MesmaMensagemDuasVezesUmEfeito() {
        Envelope e = Eventos.evento("AgendamentoCriado", UUID.randomUUID(), UUID.randomUUID());
        assertTrue(aplicar(e));
        assertFalse(aplicar(e));
        assertEquals(1, jdbc.queryForObject("select count(*) from mensagem_processada where message_id = ?::uuid",
                Integer.class, e.messageId()));
    }

    @Test
    void ordenacaoEstadoTerminalNuncaVoltaAConfirmado() {
        UUID ag = UUID.randomUUID();
        UUID u = UUID.randomUUID();
        aplicar(Eventos.evento("AgendamentoCancelado", ag, u));
        aplicar(Eventos.evento("AgendamentoConfirmado", ag, u)); // chegou fora de ordem
        aplicar(Eventos.evento("AgendamentoCriado", ag, u));
        assertEquals("CANCELADO", status(ag));
    }

    @Test
    void confirmadoAntesDoCriadoNasceConfirmado() {
        UUID ag = UUID.randomUUID();
        UUID u = UUID.randomUUID();
        aplicar(Eventos.evento("AgendamentoConfirmado", ag, u));
        aplicar(Eventos.evento("AgendamentoCriado", ag, u));
        assertEquals("CONFIRMADO", status(ag));
    }

    // ------------------------------------------------------------------ catraca

    @Test
    void entradaComFotoNoS3NotaEEventoDepoisSaida() {
        UUID ag = confirmado();
        Map<String, Object> r = acessos.entrada(ag, FOTO);
        assertEquals("OK", r.get("fotoStatus"));
        assertEquals(1, eventos("EntradaRegistrada", ag));
        String chave = jdbc.queryForObject("select foto_key from nota where id = ?::uuid", String.class, r.get("notaId"));
        assertArrayEquals(FOTO, s3.ler(chave));
        assertTrue(chave.startsWith("fotos/")); // prefixo que a Lambda de limpeza varre

        // RN-07: segunda entrada com sessão aberta é recusada
        assertEquals(HttpStatus.CONFLICT,
                assertThrows(ResponseStatusException.class, () -> acessos.entrada(ag, null)).getStatusCode());

        acessos.saida(ag);
        assertEquals(1, eventos("SaidaRegistrada", ag));
        // RN-08: sem sessão aberta não há saída
        assertEquals(HttpStatus.CONFLICT,
                assertThrows(ResponseStatusException.class, () -> acessos.saida(ag)).getStatusCode());
    }

    @Test
    void rf20FotoApagadaPelaLambdaRespondeNotFound() {
        UUID ag = confirmado();
        UUID usuario = jdbc.queryForObject("select usuario_id from agendamento_projetado where agendamento_id = ?",
                UUID.class, ag);
        UUID nota = UUID.fromString((String) acessos.entrada(ag, FOTO).get("notaId"));
        assertArrayEquals(FOTO, acessos.foto(nota, usuario));
        // outro usuário não vê a foto
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> acessos.foto(nota, UUID.randomUUID())).getStatusCode());
        s3.apagar(List.of(jdbc.queryForObject("select foto_key from nota where id = ?", String.class, nota)));
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> acessos.foto(nota, null)).getStatusCode());
    }

    @Test
    void rn10FalhaNaFotoNaoImpedeAEntrada() {
        UUID ag = confirmado();
        AcessoService semBucket = new AcessoService(jdbc, tx, outbox, new Armazenamento("bucket-que-nao-existe"),
                "America/Sao_Paulo");
        assertEquals("PENDENTE_FOTO", semBucket.entrada(ag, FOTO).get("fotoStatus"));
    }

    @Test
    void aberturaManualRegistraMotivoEOperador() {
        UUID ag = confirmado();
        UUID operador = UUID.randomUUID();
        acessos.aberturaManual(ag, "QR ilegível", operador);
        Map<String, Object> s = jdbc.queryForMap("select origem, motivo, operador_id from sessao where agendamento_id = ?", ag);
        assertEquals("OPERADOR", s.get("origem"));
        assertEquals("QR ilegível", s.get("motivo"));
        assertEquals(operador, s.get("operador_id"));
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> acessos.aberturaManual(UUID.randomUUID(), "sem agendamento", operador)).getStatusCode());
    }

    // ------------------------------------------------------------------ consultas e limpeza

    @Test
    void cqrsAgendamentosDoDiaJuntaProjecaoESessao() {
        UUID ag = confirmado();
        acessos.entrada(ag, null);
        LocalDate dia = jdbc.queryForObject("select inicio from agendamento_projetado where agendamento_id = ?",
                java.sql.Timestamp.class, ag).toInstant().atZone(FUSO).toLocalDate();
        Map<String, Object> linha = acessos.agendamentosDoDia(dia).stream()
                .filter(m -> ag.toString().equals(m.get("id"))).findFirst().orElseThrow();
        assertEquals("CONFIRMADO", linha.get("status"));
        assertNotNull(linha.get("entradaEm"));
        assertNull(linha.get("saidaEm"));
        assertTrue(acessos.acessosDoDia(LocalDate.now(FUSO)).stream().anyMatch(m -> ag.toString().equals(m.get("agendamentoId"))));
    }

    @Test
    void limpezaManualApagaNotasEFotosAntigas() {
        UUID ag = confirmado();
        UUID nota = UUID.fromString((String) acessos.entrada(ag, FOTO).get("notaId"));
        String chave = jdbc.queryForObject("select foto_key from nota where id = ?", String.class, nota);
        jdbc.update("update nota set criada_em = now() - interval '200 days' where id = ?", nota);
        Map<String, Object> r = acessos.limparNotas(LocalDate.now(FUSO).minusDays(100));
        assertTrue((Integer) r.get("notasApagadas") >= 1);
        assertEquals(0, jdbc.queryForObject("select count(*) from nota where id = ?", Integer.class, nota));
        assertNull(s3.ler(chave));
    }

    @Test
    void notasDoUsuarioSoAsDele() {
        UUID ag = confirmado();
        UUID usuario = jdbc.queryForObject("select usuario_id from agendamento_projetado where agendamento_id = ?",
                UUID.class, ag);
        acessos.entrada(ag, null);
        assertTrue(acessos.notas(usuario).stream().allMatch(n -> usuario.toString().equals(n.get("usuarioId"))));
        assertEquals(1, acessos.notas(usuario).size());
    }
}
