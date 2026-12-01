package br.furb.estacionamento.parking;

import br.furb.estacionamento.parking.infra.Segredos;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class ParkingApplication {

    public static void main(String[] args) {
        // Segredos vêm do Secrets Manager (MiniStack) antes de o Spring criar o DataSource.
        System.setProperty("spring.datasource.password",
                Segredos.obter(Segredos.env("SECRET_DB_PASSWORD", "estacionamento/parking-db-password")));
        System.setProperty("app.jwt-key", Segredos.obter(Segredos.env("SECRET_JWT_KEY", "estacionamento/jwt-key")));
        System.setProperty("app.qr-key", Segredos.obter(Segredos.env("SECRET_QR_KEY", "estacionamento/qr-key")));
        SpringApplication.run(ParkingApplication.class, args);
    }
}
