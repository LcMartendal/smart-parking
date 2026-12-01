package br.furb.estacionamento.control.dominio;

import br.furb.estacionamento.control.infra.Envelope;
import br.furb.estacionamento.control.infra.Envelope.MensagemInvalida;
import br.furb.estacionamento.control.infra.Log;
import br.furb.estacionamento.control.infra.Tentativas;
import com.rabbitmq.client.Channel;
import java.io.IOException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * Consome control.agendamentos (agendamento.criado/confirmado/cancelado/expirado).
 * A3: ack só depois do commit.
 * RN-16: mensagem inválida → nack com requeue e, na 3ª tentativa, DLQ ({@link Tentativas}).
 *        Erro transitório (banco fora, por exemplo) é repetido aqui dentro, com espera de 0,5 s a 30 s,
 *        e nunca manda uma mensagem boa para a DLQ.
 */
@Component
public class AgendamentosListener {

    private final Projecao projecao;

    public AgendamentosListener(Projecao projecao) {
        this.projecao = projecao;
    }

    @RabbitListener(queues = "${app.fila-agendamentos}", containerFactory = "manualFactory")
    public void receber(Message m, Channel canal) throws IOException {
        long tag = m.getMessageProperties().getDeliveryTag();
        Envelope e;
        try {
            e = Envelope.ler(m.getBody());
            Projecao.validar(e);
        } catch (MensagemInvalida inv) {
            Tentativas.rejeitar(canal, m, "mensagem inválida: " + inv.getMessage(), null, null);
            return;
        }
        long espera = 500;
        while (true) {
            try {
                if (projecao.aplicar(e)) {
                    Log.info("projeção atualizada", e.correlationId(), e.messageId(), e.type(),
                            "agendamentoId", e.texto("agendamentoId"), "versao", e.version());
                } else {
                    Log.info("duplicada, ignorada", e.correlationId(), e.messageId(), e.type());
                }
                Tentativas.concluir(m);
                canal.basicAck(tag, false);
                return;
            } catch (Exception ex) {
                if (!canal.isOpen()) {
                    return; // conexão caiu: a mensagem sem ack volta para a fila sozinha
                }
                Log.erro("erro transitório, nova tentativa em " + espera + " ms (RN-16): " + ex.getMessage(),
                        e.correlationId(), e.messageId(), e.type());
                try {
                    Thread.sleep(espera);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    canal.basicNack(tag, false, true); // encerrando: devolve sem contar tentativa
                    return;
                }
                espera = Math.min(espera * 2, 30_000);
            }
        }
    }
}
