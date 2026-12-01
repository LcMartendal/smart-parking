package br.furb.estacionamento.parking.dominio;

import br.furb.estacionamento.parking.banco.BancoAdapter;
import br.furb.estacionamento.parking.infra.Log;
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

/**
 * PRD v5 2/3, seção 8.1. A cada segundo:
 * 1. Numa transação curta, pega até 20 cobranças com SELECT ... FOR UPDATE SKIP LOCKED e marca como
 *    entregues ao banco (R2: duas threads ou réplicas nunca pegam a mesma cobrança).
 * 2. Fala com o banco fora de transação, numa thread virtual por cobrança (o banco pode demorar).
 * 3. Aplica o resultado numa transação própria (AgendamentoService).
 * Recuperação: uma cobrança entregue há mais de RECUPERACAO_COBRANCA_SEGUNDOS volta ao lote; o banco é
 * idempotente pela chave, então o reenvio não cobra duas vezes.
 */
@Component
public class CobrancaWorker {

    record Tarefa(UUID id, String status, BigDecimal valor) {}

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
        List<Tarefa> lote = jdbc.query("select id, status, coalesce(valor_estorno, valor) as valor from cobranca "
                + "where status = 'PENDENTE' "
                + "   or (status in ('ENVIADA_AO_BANCO', 'ESTORNO_PENDENTE') "
                + "       and (enviada_em is null or enviada_em < now() - make_interval(secs => ?))) "
                + "order by atualizada_em limit 20 for update skip locked",
                (rs, i) -> new Tarefa((UUID) rs.getObject("id"), rs.getString("status"), rs.getBigDecimal("valor")),
                recuperacaoSeg);
        for (Tarefa t : lote) {
            jdbc.update("update cobranca set status = case when status = 'PENDENTE' then 'ENVIADA_AO_BANCO' "
                    + "else status end, enviada_em = now() where id = ?", t.id());
        }
        return lote;
    }

    void processar(Tarefa t) {
        try {
            if ("ESTORNO_PENDENTE".equals(t.status())) {
                // chave derivada da cobrança: nunca se confunde com a chave da cobrança
                UUID chave = UUID.nameUUIDFromBytes(("estorno:" + t.id()).getBytes(StandardCharsets.UTF_8));
                banco.estornar(chave, t.valor());
                agendamentos.aplicarEstorno(t.id());
            } else {
                agendamentos.aplicarCobranca(t.id(), banco.cobrar(t.id(), t.valor()));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            // não derruba o worker: a cobrança volta ao lote pela recuperação
            Log.erro("worker de cobrança: falha na cobrança " + t.id() + " (" + e.getMessage() + ")", null, null, null);
        }
    }
}
