package br.furb.estacionamento.parking.dominio;

import br.furb.estacionamento.parking.infra.Log;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** RF-19 / RN-18: apaga registros técnicos antigos (outbox já publicada) uma vez por dia. */
@Component
public class LimpezaJob {

    private final JdbcTemplate jdbc;
    private final int retencaoTecnicaDias;

    public LimpezaJob(JdbcTemplate jdbc, @Value("${RETENCAO_TECNICA_DIAS:7}") int retencaoTecnicaDias) {
        this.jdbc = jdbc;
        this.retencaoTecnicaDias = retencaoTecnicaDias;
    }

    @Scheduled(cron = "${app.limpeza-cron:0 30 3 * * *}", zone = "America/Sao_Paulo")
    public void executar() {
        int n = jdbc.update("delete from outbox where publicado_em < now() - make_interval(days => ?)",
                retencaoTecnicaDias);
        Log.info("limpeza técnica diária", null, null, null, "outboxApagada", n, "retencaoDias", retencaoTecnicaDias);
    }
}
