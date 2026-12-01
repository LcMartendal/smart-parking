package br.furb.estacionamento.parking.dominio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.furb.estacionamento.parking.BancoDeTeste;
import br.furb.estacionamento.parking.banco.BancoSimulado;
import br.furb.estacionamento.parking.infra.Outbox;
import br.furb.estacionamento.parking.seguranca.Autenticacao.Usuario;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** Testes de integração da saga e do pagamento interno contra um PostgreSQL real. */
@EnabledIfEnvironmentVariable(named = "TESTE_DB_URL", matches = ".+")
class AgendamentoServiceIT {

    private static final JdbcTemplate jdbc = BancoDeTeste.JDBC;
    private static final TransactionTemplate tx = BancoDeTeste.TX;

    private final Regras regras = new Regras(50, 60, 90, "", 30, new BigDecimal("0.5"), new BigDecimal("10.00"));
    private final AgendamentoService servico = new AgendamentoService(jdbc, new Outbox(jdbc), regras, "chave-qr");
    private Usuario usuario;

    @BeforeEach
    void usuario() {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into usuario(id, nome, email, senha_hash, perfil) values (?, 'Teste', ?, 'x', 'USUARIO')",
                id, id + "@teste.com");
        usuario = new Usuario(id, "USUARIO", id + "@teste.com");
    }

    /** Uma janela futura que nenhum outro teste usa. */
    private static Instant janelaNova() {
        return Instant.now().truncatedTo(ChronoUnit.HOURS)
                .plus(1000 + Math.floorMod(UUID.randomUUID().getMostSignificantBits(), 100_000L), ChronoUnit.HOURS);
    }

    private UUID criar(Instant inicio) {
        return UUID.fromString((String) tx.execute(s -> servico.criar(usuario, inicio)).get("id"));
    }

    private UUID cobranca(UUID agendamento) {
        return jdbc.queryForObject("select id from cobranca where agendamento_id = ?", UUID.class, agendamento);
    }

    private String status(UUID agendamento) {
        return jdbc.queryForObject("select status from agendamento where id = ?", String.class, agendamento);
    }

    private String statusCobranca(UUID agendamento) {
        return jdbc.queryForObject("select status from cobranca where agendamento_id = ?", String.class, agendamento);
    }

    private int ocupadas(Instant inicio) {
        return jdbc.queryForObject("select ocupadas from janela where inicio = ?", Integer.class,
                java.sql.Timestamp.from(inicio));
    }

    private int eventos(String tipo, UUID agendamento) {
        return jdbc.queryForObject("select count(*) from outbox where tipo = ? and envelope->'payload'->>'agendamentoId' = ?",
                Integer.class, tipo, agendamento.toString());
    }

    /** Simula o worker entregando a cobrança ao banco. */
    private void entregar(UUID agendamento) {
        jdbc.update("update cobranca set status = 'ENVIADA_AO_BANCO', enviada_em = now() where agendamento_id = ?",
                agendamento);
    }

    private void confirmar(UUID ag) {
        entregar(ag);
        tx.executeWithoutResult(s -> servico.aplicarCobranca(cobranca(ag), true));
    }

    @Test
    void criarReservaVagaCobrancaPendenteEPublicaAgendamentoCriado() {
        Instant inicio = janelaNova();
        UUID ag = criar(inicio);
        assertEquals("AGUARDANDO_PAGAMENTO", status(ag));
        assertEquals("PENDENTE", statusCobranca(ag));
        assertEquals(1, ocupadas(inicio));
        assertEquals(1, eventos("AgendamentoCriado", ag));
    }

    @Test
    void r2SemVendaDuplaSobConcorrencia() throws Exception {
        Instant inicio = janelaNova();
        tx.execute(s -> servico.definirCapacidade(inicio, 10));
        AtomicInteger aceitos = new AtomicInteger();
        AtomicInteger lotados = new AtomicInteger();
        CountDownLatch largada = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(30);
        for (int i = 0; i < 30; i++) {
            pool.submit(() -> {
                largada.await();
                try {
                    criar(inicio);
                    aceitos.incrementAndGet();
                } catch (ResponseStatusException e) {
                    lotados.incrementAndGet();
                }
                return null;
            });
        }
        largada.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS));
        assertEquals(10, aceitos.get());
        assertEquals(20, lotados.get());
        assertEquals(10, ocupadas(inicio));
    }

    @Test
    void cobrancaAprovadaConfirmaEPublicaV2UmaVezSo() {
        UUID ag = criar(janelaNova());
        confirmar(ag);
        assertEquals("CONFIRMADO", status(ag));
        assertEquals("APROVADA", statusCobranca(ag));
        assertEquals(1, eventos("AgendamentoConfirmado", ag));
        assertEquals("2", jdbc.queryForObject("select envelope->>'version' from outbox where tipo = 'AgendamentoConfirmado' "
                + "and envelope->'payload'->>'agendamentoId' = ?", String.class, ag.toString()));
        // reaplicar o mesmo resultado (recuperação) não tem efeito
        tx.executeWithoutResult(s -> servico.aplicarCobranca(cobranca(ag), true));
        assertEquals(1, eventos("AgendamentoConfirmado", ag));
    }

    @Test
    void f1CobrancaRecusadaCancelaLiberaVagaEPublicaCancelado() {
        Instant inicio = janelaNova();
        UUID ag = criar(inicio);
        entregar(ag);
        tx.executeWithoutResult(s -> servico.aplicarCobranca(cobranca(ag), false));
        assertEquals("CANCELADO", status(ag));
        assertEquals("RECUSADA", statusCobranca(ag));
        assertEquals(0, ocupadas(inicio));
        assertEquals("PAGAMENTO_RECUSADO", jdbc.queryForObject("select envelope->'payload'->>'motivo' from outbox "
                + "where tipo = 'AgendamentoCancelado' and envelope->'payload'->>'agendamentoId' = ?", String.class,
                ag.toString()));
    }

    @Test
    void f7AprovacaoDepoisDaExpiracaoViraEstornoIntegral() throws Exception {
        Instant inicio = janelaNova();
        UUID ag = criar(inicio);
        entregar(ag);
        jdbc.update("update agendamento set expira_em = now() - interval '1 second' where id = ?", ag);
        tx.execute(s -> servico.expirarVencidos());
        assertEquals("EXPIRADO", status(ag));
        assertEquals(0, ocupadas(inicio));
        assertEquals(1, eventos("AgendamentoExpirado", ag));

        tx.executeWithoutResult(s -> servico.aplicarCobranca(cobranca(ag), true)); // aprovação chega atrasada
        assertEquals("ESTORNO_PENDENTE", statusCobranca(ag));
        assertEquals("EXPIRACAO_TARDIA", jdbc.queryForObject(
                "select motivo_estorno from cobranca where agendamento_id = ?", String.class, ag));

        CobrancaWorker worker = new CobrancaWorker(jdbc, tx, new BancoSimulado(jdbc, 0, 0, 0.0), servico, 120);
        CobrancaWorker.Tarefa estorno = tx.execute(s -> worker.pegarLote()).stream()
                .filter(t -> t.id().equals(cobranca(ag))).findFirst().orElseThrow();
        assertEquals(0, new BigDecimal("10.00").compareTo(estorno.valor()));
        worker.processar(estorno);
        assertEquals("ESTORNADA", statusCobranca(ag));
        assertEquals("EXPIRADO", status(ag)); // não confirma depois de expirado
    }

    @Test
    void cancelamentoNoPrazoDevolve100PorCento() {
        Instant inicio = janelaNova();
        UUID ag = criar(inicio);
        confirmar(ag);
        Map<String, Object> r = tx.execute(s -> servico.cancelar(usuario, ag));
        assertEquals(0, BigDecimal.ONE.compareTo((BigDecimal) r.get("percentualReembolso")));
        assertEquals("CANCELAMENTO_SOLICITADO", status(ag));
        assertEquals("ESTORNO_PENDENTE", statusCobranca(ag));
        tx.executeWithoutResult(s -> servico.aplicarEstorno(cobranca(ag)));
        assertEquals("CANCELADO", status(ag));
        assertEquals("ESTORNADA", statusCobranca(ag));
        assertEquals(0, ocupadas(inicio));
    }

    @Test
    void cancelamentoTardioDevolve50PorCento() {
        UUID ag = criar(janelaNova());
        confirmar(ag);
        jdbc.update("update agendamento set confirmado_em = now() - interval '31 minutes' where id = ?", ag);
        Map<String, Object> r = tx.execute(s -> servico.cancelar(usuario, ag));
        assertEquals(0, new BigDecimal("0.5").compareTo((BigDecimal) r.get("percentualReembolso")));
        assertEquals(0, new BigDecimal("5.00").compareTo(jdbc.queryForObject(
                "select valor_estorno from cobranca where agendamento_id = ?", BigDecimal.class, ag)));
    }

    @Test
    void qrValeSoDentroDaJanela() throws Exception {
        Instant inicio = janelaNova();
        UUID ag = criar(inicio);
        confirmar(ag);
        String qr = (String) servico.qr(usuario, ag).get("qr");
        Map<?, ?> claims = br.furb.estacionamento.parking.infra.Envelope.JSON.readValue(
                java.util.Base64.getUrlDecoder().decode(qr.split("\\.")[1]), Map.class);
        assertEquals(inicio.getEpochSecond(), ((Number) claims.get("nbf")).longValue());
        assertEquals(inicio.plus(60, ChronoUnit.MINUTES).getEpochSecond(), ((Number) claims.get("exp")).longValue());
    }

    @Test
    void bancoSimuladoEhIdempotentePelaChave() throws Exception {
        BancoSimulado sempreRecusa = new BancoSimulado(jdbc, 0, 0, 1.0);
        UUID chave = UUID.randomUUID();
        assertFalse(sempreRecusa.cobrar(chave, BigDecimal.TEN));
        // mesma chave num banco que aprovaria tudo: devolve o resultado gravado, sem cobrar de novo
        assertFalse(new BancoSimulado(jdbc, 0, 0, 0.0).cobrar(chave, BigDecimal.TEN));
        assertEquals(1, jdbc.queryForObject("select count(*) from transacao_banco where chave = ?", Integer.class, chave));
    }

    @Test
    void r2DoisWorkersNuncaPegamAMesmaCobranca() throws Exception {
        for (int i = 0; i < 6; i++) {
            criar(janelaNova());
        }
        CobrancaWorker worker = new CobrancaWorker(jdbc, tx, new BancoSimulado(jdbc, 0, 0, 0.0), servico, 120);
        Set<UUID> vistos = ConcurrentHashMap.newKeySet();
        AtomicInteger repetidos = new AtomicInteger();
        CountDownLatch primeiroPegou = new CountDownLatch(1);
        CountDownLatch segundoTerminou = new CountDownLatch(1);
        Thread a = Thread.ofVirtual().start(() -> tx.executeWithoutResult(s -> {
            worker.pegarLote().forEach(t -> vistos.add(t.id()));
            primeiroPegou.countDown();
            try {
                segundoTerminou.await(30, TimeUnit.SECONDS); // segura os locks enquanto o outro tenta
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        primeiroPegou.await(30, TimeUnit.SECONDS);
        List<CobrancaWorker.Tarefa> segundo = tx.execute(s -> worker.pegarLote());
        segundo.forEach(t -> {
            if (!vistos.add(t.id())) {
                repetidos.incrementAndGet();
            }
        });
        segundoTerminou.countDown();
        a.join();
        assertEquals(0, repetidos.get(), "SKIP LOCKED: nenhuma cobrança nos dois lotes");
    }
}
