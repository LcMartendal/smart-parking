package br.furb.estacionamento.parking.dominio;

import br.furb.estacionamento.parking.infra.Log;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class ExpiracaoJob {

    private final AgendamentoService servico;

    public ExpiracaoJob(AgendamentoService servico) {
        this.servico = servico;
    }

    @Scheduled(fixedDelayString = "${app.expiracao-intervalo-ms:2000}")
    public void executar() {
        try {
            servico.expirarVencidos();
        } catch (Exception e) {
            Log.erro("job de expiração falhou: " + e.getMessage(), null, null, null);
        }
    }
}
