package br.furb.estacionamento.parking.dominio;

import br.furb.estacionamento.parking.banco.BancoAdapter;
import br.furb.estacionamento.parking.infra.Log;
import br.furb.estacionamento.parking.infra.Trace;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.Context;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class CobrancaWorker {

    record Tarefa(UUID id, String status, BigDecimal valor, String traceparent) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final BancoAdapter banco;
    private final AgendamentoService agendamentos;
    private final int recuperacaoSeg;
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();

    public CobrancaWorker(JdbcTemplate jdbc, TransactionTemplate tx, BancoAdapter banco,
                          AgendamentoService agendamentos,
                          @Value("${RECUPERACAO_COBRANCA_SEGUNDOS:120}") int recuperacaoSeg) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.banco = banco;
        this.agendamentos = agendamentos;
        this.recuperacaoSeg = recuperacaoSeg;
    }

    @Scheduled(fixedDelayString = "${app.cobranca-intervalo-ms:1000}")
    public void executar() {
        List<Tarefa> lote;
        try {
            lote = tx.execute(s -> pegarLote());
        } catch (Exception e) {
            Log.erro("worker de cobrança: falha ao pegar o lote (" + e.getMessage() + ")", null, null, null);
            return;
        }
        for (Tarefa t : lote) {
            threads.submit(() -> processar(t));
        }
    }

    List<Tarefa> pegarLote() {
        List<Tarefa> lote = jdbc.query("select id, status, coalesce(valor_estorno, valor) as valor, traceparent "
                + "from cobranca "
                + "where status = 'PENDENTE' "
                + "   or (status in ('ENVIADA_AO_BANCO', 'ESTORNO_PENDENTE') "
                + "       and (enviada_em is null or enviada_em < now() - make_interval(secs => ?))) "
                + "order by atualizada_em limit 20 for update skip locked",
                (rs, i) -> new Tarefa((UUID) rs.getObject("id"), rs.getString("status"), rs.getBigDecimal("valor"),
                        rs.getString("traceparent")),
                recuperacaoSeg);
        for (Tarefa t : lote) {
            jdbc.update("update cobranca set status = case when status = 'PENDENTE' then 'ENVIADA_AO_BANCO' "
                    + "else status end, enviada_em = now() where id = ?", t.id());
        }
        return lote;
    }

    void processar(Tarefa t) {
        Span span = Trace.tracer().spanBuilder("cobrança " + t.status().toLowerCase())
                .setParent(Trace.contexto(t.traceparent())).startSpan();
        try (Scope s = span.storeInContext(Context.current()).makeCurrent()) {
            processarComContexto(t);
        } finally {
            span.end();
        }
    }

    private void processarComContexto(Tarefa t) {
        try {
            if ("ESTORNO_PENDENTE".equals(t.status())) {

                UUID chave = UUID.nameUUIDFromBytes(("estorno:" + t.id()).getBytes(StandardCharsets.UTF_8));
                banco.estornar(chave, t.valor());
                agendamentos.aplicarEstorno(t.id());
            } else {
                agendamentos.aplicarCobranca(t.id(), banco.cobrar(t.id(), t.valor()));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {

            Log.erro("worker de cobrança: falha na cobrança " + t.id() + " (" + e.getMessage() + ")", null, null, null);
        }
    }
}
