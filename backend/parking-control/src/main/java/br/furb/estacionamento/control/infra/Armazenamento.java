package br.furb.estacionamento.control.infra;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.EnvironmentVariableCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.S3Exception;

/** Fotos das entradas no S3 (MiniStack). Endereçamento por caminho, como o MiniStack espera. */
@Component
public class Armazenamento {

    private final S3Client s3;
    private final String bucket;

    public Armazenamento(@Value("${app.bucket}") String bucket) {
        this.bucket = bucket;
        this.s3 = S3Client.builder()
                .endpointOverride(URI.create(Segredos.env("AWS_ENDPOINT_URL", "http://ministack:4566")))
                .region(Region.of(Segredos.env("AWS_DEFAULT_REGION", "sa-east-1")))
                .credentialsProvider(EnvironmentVariableCredentialsProvider.create())
                .forcePathStyle(true)
                .httpClient(UrlConnectionHttpClient.builder()
                        .connectionTimeout(Duration.ofSeconds(3)).socketTimeout(Duration.ofSeconds(5)).build())
                .build();
    }

    public void gravar(String chave, byte[] conteudo) {
        s3.putObject(b -> b.bucket(bucket).key(chave).contentType("image/jpeg"), RequestBody.fromBytes(conteudo));
    }

    /** RF-20: null quando o objeto não existe mais (apagado pela Lambda de limpeza). */
    public byte[] ler(String chave) {
        try {
            return s3.getObjectAsBytes(b -> b.bucket(bucket).key(chave)).asByteArray();
        } catch (S3Exception e) { // NoSuchKey ou 404 genérico, conforme o emulador
            if (e instanceof NoSuchKeyException || e.statusCode() == 404) {
                return null;
            }
            throw e;
        }
    }

    public void apagar(List<String> chaves) {
        for (int i = 0; i < chaves.size(); i += 1000) {
            List<ObjectIdentifier> lote = chaves.subList(i, Math.min(i + 1000, chaves.size())).stream()
                    .map(k -> ObjectIdentifier.builder().key(k).build()).toList();
            s3.deleteObjects(b -> b.bucket(bucket).delete(Delete.builder().objects(lote).build()));
        }
    }
}
