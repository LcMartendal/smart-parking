package br.furb.estacionamento.parking.infra;

import java.net.URI;
import software.amazon.awssdk.auth.credentials.EnvironmentVariableCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueRequest;

/** Lê segredos do Secrets Manager (MiniStack), com retry até o Terraform ter criado. */
public final class Segredos {

    private Segredos() {}

    public static String env(String nome, String padrao) {
        String v = System.getenv(nome);
        return v == null || v.isBlank() ? padrao : v;
    }

    public static String obter(String nome) {
        long espera = 1000;
        for (int i = 1; i <= 60; i++) {
            try (SecretsManagerClient sm = SecretsManagerClient.builder()
                    .endpointOverride(URI.create(env("AWS_ENDPOINT_URL", "http://ministack:4566")))
                    .region(Region.of(env("AWS_DEFAULT_REGION", "sa-east-1")))
                    .credentialsProvider(EnvironmentVariableCredentialsProvider.create())
                    .httpClient(UrlConnectionHttpClient.create())
                    .build()) {
                return sm.getSecretValue(GetSecretValueRequest.builder().secretId(nome).build()).secretString();
            } catch (Exception e) {
                Log.info("segredo " + nome + " indisponível (" + e.getClass().getSimpleName() + "), tentativa " + i,
                        null, null, null);
                try {
                    Thread.sleep(espera);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ie);
                }
                espera = Math.min(espera * 2, 10_000);
            }
        }
        throw new IllegalStateException("não foi possível ler o segredo " + nome);
    }
}
