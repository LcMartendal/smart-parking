package br.furb.estacionamento.control;

import br.furb.estacionamento.control.infra.Segredos;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class ControlApplication {

    public static void main(String[] args) {
        // Segredos vêm do Secrets Manager (MiniStack) antes de o Spring criar o DataSource.
        System.setProperty("spring.datasource.password",
                Segredos.obter(Segredos.env("SECRET_DB_PASSWORD", "estacionamento/control-db-password")));
        System.setProperty("app.jwt-key", Segredos.obter(Segredos.env("SECRET_JWT_KEY", "estacionamento/jwt-key")));
        System.setProperty("app.qr-key", Segredos.obter(Segredos.env("SECRET_QR_KEY", "estacionamento/qr-key")));
        System.setProperty("app.device-key",
                Segredos.obter(Segredos.env("SECRET_DEVICE_KEY", "estacionamento/device-key")));
        SpringApplication.run(ControlApplication.class, args);
    }
}
