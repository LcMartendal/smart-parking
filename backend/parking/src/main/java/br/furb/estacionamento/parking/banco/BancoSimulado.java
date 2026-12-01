package br.furb.estacionamento.parking.banco;

import br.furb.estacionamento.parking.infra.Log;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * R5: dependência instável. Latência e taxa de recusa vêm de variáveis de ambiente.
 * Idempotente pela chave (tabela transacao_banco): reenviar a mesma cobrança não cobra duas vezes.
 * A espera acontece fora de qualquer transação do banco de dados.
 */
@Component
public class BancoSimulado implements BancoAdapter {

    private final JdbcTemplate jdbc;
    private final long latenciaMin;
    private final long latenciaMax;
    private final double taxaFalha;

    public BancoSimulado(JdbcTemplate jdbc,
                         @Value("${BANCO_LATENCIA_MIN_MS:300}") long latenciaMin,
                         @Value("${BANCO_LATENCIA_MAX_MS:1500}") long latenciaMax,
                         @Value("${BANCO_TAXA_FALHA:0.0}") double taxaFalha) {
        this.jdbc = jdbc;
        this.latenciaMin = latenciaMin;
        this.latenciaMax = Math.max(latenciaMin, latenciaMax);
        this.taxaFalha = taxaFalha;
        Log.info("banco simulado configurado", null, null, null,
                "latenciaMinMs", latenciaMin, "latenciaMaxMs", this.latenciaMax, "taxaFalha", taxaFalha);
    }

    @Override
    public boolean cobrar(UUID chave, BigDecimal valor) throws InterruptedException {
        return executar("COBRANCA", chave, valor, true);
    }

    @Override
    public boolean estornar(UUID chave, BigDecimal valor) throws InterruptedException {
        return executar("ESTORNO", chave, valor, false);
    }

    private boolean executar(String tipo, UUID chave, BigDecimal valor, boolean podeRecusar)
            throws InterruptedException {
        Boolean ja = resultado(chave);
        if (ja != null) {
            return ja; // chamada repetida: mesmo resultado, sem nova cobrança
        }
        Thread.sleep(latenciaMin == latenciaMax ? latenciaMin
                : ThreadLocalRandom.current().nextLong(latenciaMin, latenciaMax + 1));
        boolean aprovada = !podeRecusar || ThreadLocalRandom.current().nextDouble() >= taxaFalha;
        jdbc.update("insert into transacao_banco(chave, tipo, valor, aprovada) values (?, ?, ?, ?) "
                + "on conflict (chave) do nothing", chave, tipo, valor, aprovada);
        return resultado(chave); // se outra chamada com a mesma chave gravou antes, vale a dela
    }

    private Boolean resultado(UUID chave) {
        List<Boolean> r = jdbc.queryForList("select aprovada from transacao_banco where chave = ?", Boolean.class, chave);
        return r.isEmpty() ? null : r.get(0);
    }
}
