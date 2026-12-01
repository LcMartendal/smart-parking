package br.furb.estacionamento.control.seguranca;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** JWT de usuário (emitido pelo Parking), QR assinado e chave de dispositivo da catraca. */
@Component
public class Autenticacao {

    public record Usuario(UUID id, String perfil) {
        public boolean ehUsuario() {
            return "USUARIO".equals(perfil);
        }
    }

    private final String chaveJwt;
    private final String chaveQr;
    private final byte[] chaveDispositivo;

    public Autenticacao(@Value("${app.jwt-key}") String chaveJwt, @Value("${app.qr-key}") String chaveQr,
                        @Value("${app.device-key}") String chaveDispositivo) {
        this.chaveJwt = chaveJwt;
        this.chaveQr = chaveQr;
        this.chaveDispositivo = chaveDispositivo.getBytes(StandardCharsets.UTF_8);
    }

    public Usuario exigir(String authorization, String... perfis) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "token ausente");
        }
        Usuario u;
        try {
            Map<String, Object> c = Jwt.verificar(authorization.substring(7), chaveJwt);
            u = new Usuario(UUID.fromString((String) c.get("sub")), (String) c.get("perfil"));
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "token inválido");
        }
        if (perfis.length > 0 && Arrays.stream(perfis).noneMatch(p -> p.equals(u.perfil()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "perfil sem permissão");
        }
        return u;
    }

    /** Catraca: comparação em tempo constante. */
    public void exigirDispositivo(String chave) {
        if (chave == null || !MessageDigest.isEqual(chave.getBytes(StandardCharsets.UTF_8), chaveDispositivo)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "chave de dispositivo inválida");
        }
    }

    /** Valida o QR emitido pelo Parking. Retorna o id do agendamento. */
    public UUID lerQr(String qr, boolean checarValidade) {
        try {
            return UUID.fromString((String) Jwt.verificar(qr, chaveQr, checarValidade).get("sub"));
        } catch (Jwt.Expirado e) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "QR expirado");
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "QR inválido");
        }
    }
}
