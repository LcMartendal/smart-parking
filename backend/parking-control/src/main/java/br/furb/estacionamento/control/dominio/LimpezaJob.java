package br.furb.estacionamento.control.dominio;

import br.furb.estacionamento.control.infra.Log;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class LimpezaJob {

    private final JdbcTemplate jdbc;
    private final int retencaoFotosDias;
    private final int retencaoTecnicaDias;

    public LimpezaJob(JdbcTemplate jdbc, @Value("${RETENCAO_FOTOS_DIAS:90}") int retencaoFotosDias,
                      @Value("${RETENCAO_TECNICA_DIAS:7}") int retencaoTecnicaDias) {
        this.jdbc = jdbc;
        this.retencaoFotosDias = retencaoFotosDias;
        this.retencaoTecnicaDias = retencaoTecnicaDias;
    }

    @Scheduled(cron = "${app.limpeza-cron:0 40 3 * * *}", zone = "America/Sao_Paulo")
    public void executar() {

        int sessoes = jdbc.update("delete from sessao where status = 'FECHADA' "
                + "and entrada_em < now() - make_interval(days => ?)", retencaoFotosDias);
        int notas = jdbc.update("delete from nota where criada_em < now() - make_interval(days => ?)", retencaoFotosDias);
        int outbox = jdbc.update("delete from outbox where publicado_em < now() - make_interval(days => ?)",
                retencaoTecnicaDias);
        int processadas = jdbc.update("delete from mensagem_processada where processada_em < now() "
                + "- make_interval(days => ?)", retencaoTecnicaDias);
        Log.info("limpeza diária", null, null, null, "sessoes", sessoes, "notas", notas, "outbox", outbox,
                "mensagensProcessadas", processadas);
    }
}
