package br.furb.estacionamento.control.seguranca;

import br.furb.estacionamento.control.infra.Envelope;
import com.fasterxml.jackson.core.type.TypeReference;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Verificação de JWT HS256 (login e QR), no mesmo formato emitido pelo Parking. */
public final class Jwt {

    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder D64 = Base64.getUrlDecoder();
    private static final String CABECALHO = B64.encodeToString(
            "{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));

    public static class Expirado extends IllegalArgumentException {
        public Expirado() {
            super("token expirado");
        }
    }

    private Jwt() {}

    /** Usado só nos testes, para gerar tokens no formato do Parking. */
    public static String assinar(Map<String, Object> claims, String chave) {
        try {
            String base = CABECALHO + "." + B64.encodeToString(Envelope.JSON.writeValueAsBytes(claims));
            return base + "." + B64.encodeToString(hmac(base, chave));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static Map<String, Object> verificar(String token, String chave) {
        return verificar(token, chave, true);
    }

    /**
     * Retorna as claims ou lança IllegalArgumentException (assinatura, formato, nbf) ou {@link Expirado}.
     * checarValidade=false ignora o exp (a saída aceita QR vencido), mas ainda confere o nbf.
     */
    public static Map<String, Object> verificar(String token, String chave, boolean checarValidade) {
        String[] partes = token == null ? new String[0] : token.split("\\.");
        if (partes.length != 3) {
            throw new IllegalArgumentException("token malformado");
        }
        byte[] assinatura;
        try {
            assinatura = D64.decode(partes[2]);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("token malformado");
        }
        if (!MessageDigest.isEqual(hmac(partes[0] + "." + partes[1], chave), assinatura)) {
            throw new IllegalArgumentException("assinatura inválida");
        }
        Map<String, Object> claims;
        try {
            claims = Envelope.JSON.readValue(D64.decode(partes[1]), new TypeReference<>() {});
        } catch (Exception e) {
            throw new IllegalArgumentException("claims inválidas");
        }
        long agora = Instant.now().getEpochSecond();
        if (claims.get("nbf") instanceof Number nbf && agora < nbf.longValue()) {
            throw new IllegalArgumentException("token ainda não vale");
        }
        Object exp = claims.get("exp");
        if (!(exp instanceof Number)) {
            throw new IllegalArgumentException("token sem exp");
        }
        if (checarValidade && ((Number) exp).longValue() < agora) {
            throw new Expirado();
        }
        return claims;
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
