package br.furb.estacionamento.control.dominio;

import br.furb.estacionamento.control.infra.Envelope;
import br.furb.estacionamento.control.infra.Envelope.MensagemInvalida;
import br.furb.estacionamento.control.infra.Log;
import br.furb.estacionamento.control.infra.Tentativas;
import br.furb.estacionamento.control.infra.Trace;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.Context;
import com.rabbitmq.client.Channel;
import java.io.IOException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

@Component
public class AgendamentosListener {

    private final Projecao projecao;

    public AgendamentosListener(Projecao projecao) {
        this.projecao = projecao;
    }

    @RabbitListener(queues = "${app.fila-agendamentos}", containerFactory = "manualFactory")
    public void receber(Message m, Channel canal) throws IOException {
        Object tp = m.getMessageProperties().getHeader("traceparent");
        Span span = Trace.tracer().spanBuilder("consumir agendamento")
                .setParent(Trace.contexto(tp == null ? null : tp.toString()))
                .setSpanKind(SpanKind.CONSUMER)
                .startSpan();
        try (Scope s = span.storeInContext(Context.current()).makeCurrent()) {
            processar(m, canal);
        } finally {
            span.end();
        }
    }

    private void processar(Message m, Channel canal) throws IOException {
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
                    return;
                }
                Log.erro("erro transitório, nova tentativa em " + espera + " ms (RN-16): " + ex.getMessage(),
                        e.correlationId(), e.messageId(), e.type());
                try {
                    Thread.sleep(espera);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    canal.basicNack(tag, false, true);
                    return;
                }
                espera = Math.min(espera * 2, 30_000);
            }
        }
    }
}
