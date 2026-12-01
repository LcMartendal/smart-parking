package br.furb.estacionamento.parking.infra;

import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionListener;
import org.springframework.context.annotation.Configuration;

/**
 * O Parking só publica (outbox). R6: o CachingConnectionFactory do Spring AMQP reabre a conexão na
 * próxima publicação; este listener só mantém o estado do broker para o /health e para o log.
 */
@Configuration
public class RabbitConfig {

    public static final AtomicBoolean BROKER_UP = new AtomicBoolean(false);

    public RabbitConfig(CachingConnectionFactory cf) {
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
    }
}
