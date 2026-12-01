package br.furb.estacionamento.control.infra;

import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * A3: ack manual depois do commit, prefetch configurável.
 * R6: o container do Spring AMQP reconecta sozinho (recoveryInterval) e não morre se a fila
 * ainda não existe.
 */
@Configuration
public class RabbitConfig {

    public static final AtomicBoolean BROKER_UP = new AtomicBoolean(false);

    @Bean
    public SimpleRabbitListenerContainerFactory manualFactory(
            CachingConnectionFactory cf,
            @Value("${app.prefetch:10}") int prefetch,
            @Value("${app.consumidores:1}") int consumidores) {
        cf.addConnectionListener(new ConnectionListener() {
            @Override
            public void onCreate(Connection connection) {
                BROKER_UP.set(true);
                Log.info("conectado ao RabbitMQ", null, null, null);
            }

            @Override
            public void onClose(Connection connection) {
                BROKER_UP.set(false);
                Log.erro("conexão com o RabbitMQ fechada", null, null, null);
            }

            @Override
            public void onShutDown(com.rabbitmq.client.ShutdownSignalException signal) {
                BROKER_UP.set(false);
                Log.erro("conexão com o RabbitMQ perdida; reconectando", null, null, null);
            }
        });
        SimpleRabbitListenerContainerFactory f = new SimpleRabbitListenerContainerFactory();
        f.setConnectionFactory(cf);
        f.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        f.setPrefetchCount(prefetch);
        f.setConcurrentConsumers(consumidores);
        f.setMaxConcurrentConsumers(consumidores);
        f.setMissingQueuesFatal(false);
        f.setRecoveryInterval(2000L);
        f.setDefaultRequeueRejected(true);
        return f;
    }
}
