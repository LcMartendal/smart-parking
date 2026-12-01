package br.furb.estacionamento.parking.seguranca;

import br.furb.estacionamento.parking.infra.Envelope;
import com.fasterxml.jackson.core.type.TypeReference;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** JWT HS256 mínimo (sem dependência externa), compatível com PyJWT e com o Notification. */
public final class Jwt {

    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder D64 = Base64.getUrlDecoder();
    private static final String CABECALHO = B64.encodeToString(
            "{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));

    private Jwt() {}

    public static String assinar(Map<String, Object> claims, String chave) {
        try {
            String corpo = B64.encodeToString(Envelope.JSON.writeValueAsBytes(claims));
            String base = CABECALHO + "." + corpo;
            return base + "." + B64.encodeToString(hmac(base, chave));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Retorna as claims ou lança IllegalArgumentException se assinatura ou exp forem inválidas. */
    public static Map<String, Object> verificar(String token, String chave) {
        String[] partes = token.split("\\.");
        if (partes.length != 3) {
            throw new IllegalArgumentException("token malformado");
        }
        byte[] esperado = hmac(partes[0] + "." + partes[1], chave);
        if (!MessageDigest.isEqual(esperado, D64.decode(partes[2]))) {
            throw new IllegalArgumentException("assinatura inválida");
        }
        try {
            Map<String, Object> claims = Envelope.JSON.readValue(D64.decode(partes[1]), new TypeReference<>() {});
            Object exp = claims.get("exp");
            if (!(exp instanceof Number n) || n.longValue() < Instant.now().getEpochSecond()) {
                throw new IllegalArgumentException("token expirado");
            }
            return claims;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("claims inválidas");
        }
    }

    private static byte[] hmac(String dados, String chave) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(chave.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(dados.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
