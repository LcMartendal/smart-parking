package br.furb.estacionamento.parking.dominio;

import java.math.BigDecimal;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Regras de negócio configuráveis por variável de ambiente (doc 01, seção 6). */
@Component
public class Regras {

    public final int vagasPorJanela;
    public final Duration duracaoJanela;
    public final Duration prazoPagamento;
    public final Duration janelaCancelamento;
    public final BigDecimal percentualTardio;
    public final BigDecimal tarifa;

    public Regras(@Value("${VAGAS_POR_JANELA:50}") int vagasPorJanela,
                  @Value("${JANELA_AGENDAMENTO_MIN:60}") int janelaMin,
                  @Value("${PRAZO_PAGAMENTO_MIN:90}") int prazoMin,
                  @Value("${PRAZO_PAGAMENTO_SEG:}") String prazoSeg,
                  @Value("${CANCELAMENTO_JANELA_MIN:30}") int cancelamentoMin,
                  @Value("${CANCELAMENTO_PERCENTUAL_TARDIO:0.5}") BigDecimal percentualTardio,
                  @Value("${TARIFA:10.00}") BigDecimal tarifa) {
        this.vagasPorJanela = vagasPorJanela;
        this.duracaoJanela = Duration.ofMinutes(janelaMin);
        // A1: PRAZO_PAGAMENTO_SEG, se definida, substitui PRAZO_PAGAMENTO_MIN
        this.prazoPagamento = prazoSeg == null || prazoSeg.isBlank()
                ? Duration.ofMinutes(prazoMin)
                : Duration.ofSeconds(Long.parseLong(prazoSeg.trim()));
        this.janelaCancelamento = Duration.ofMinutes(cancelamentoMin);
        this.percentualTardio = percentualTardio;
        this.tarifa = tarifa;
    }
}
