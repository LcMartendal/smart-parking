package br.furb.estacionamento.parking.seguranca;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class Autenticacao {

    public record Usuario(UUID id, String perfil, String email) {
        public boolean ehOperador() {
            return "OPERADOR".equals(perfil) || "ADMIN".equals(perfil);
        }
    }

    private final String chaveJwt;

    public Autenticacao(@Value("${app.jwt-key}") String chaveJwt) {
        this.chaveJwt = chaveJwt;
    }

    public String emitir(UUID usuarioId, String perfil, String email) {
        Instant agora = Instant.now();
        return Jwt.assinar(Map.of(
                "sub", usuarioId.toString(),
                "perfil", perfil,
                "email", email,
                "iat", agora.getEpochSecond(),
                "exp", agora.plus(8, ChronoUnit.HOURS).getEpochSecond()), chaveJwt);
    }

    public Usuario exigir(String authorization, String... perfis) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "token ausente");
        }
        Usuario u;
        try {
            Map<String, Object> c = Jwt.verificar(authorization.substring(7), chaveJwt);
            u = new Usuario(UUID.fromString((String) c.get("sub")), (String) c.get("perfil"), (String) c.get("email"));
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "token inválido");
        }
        if (perfis.length > 0 && Arrays.stream(perfis).noneMatch(p -> p.equals(u.perfil()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "perfil sem permissão");
        }
        return u;
    }
}
