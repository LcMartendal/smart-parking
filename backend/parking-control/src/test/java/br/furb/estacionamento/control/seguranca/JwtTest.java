package br.furb.estacionamento.control.seguranca;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Testes unitários do QR e da chave de dispositivo (RN-07). Sem banco. */
class JwtTest {

    private final Autenticacao auth = new Autenticacao("chave-jwt", "chave-qr", "chave-catraca");

    private static long agora() {
        return Instant.now().getEpochSecond();
    }

    private static String qr(UUID ag, long nbf, long exp, String chave) {
        return Jwt.assinar(Map.of("sub", ag.toString(), "nbf", nbf, "exp", exp), chave);
    }

    @Test
    void qrDentroDaJanelaVale() {
        UUID ag = UUID.randomUUID();
        assertEquals(ag, auth.lerQr(qr(ag, agora() - 60, agora() + 60, "chave-qr"), true));
    }

    @Test
    void qrAntesDoInicioDaJanelaEhRecusado() {
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> auth.lerQr(qr(UUID.randomUUID(), agora() + 3600, agora() + 7200, "chave-qr"), true));
        assertEquals(HttpStatus.FORBIDDEN, e.getStatusCode());
    }

    @Test
    void qrVencidoNaoEntraMasSai() {
        UUID ag = UUID.randomUUID();
        String vencido = qr(ag, agora() - 7200, agora() - 10, "chave-qr");
        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> auth.lerQr(vencido, true));
        assertEquals("QR expirado", e.getReason());
        assertEquals(ag, auth.lerQr(vencido, false)); // a saída aceita QR vencido
    }

    @Test
    void qrAssinadoComOutraChaveOuComAChaveDeLoginEhRecusado() {
        UUID ag = UUID.randomUUID();
        assertThrows(ResponseStatusException.class, () -> auth.lerQr(qr(ag, agora(), agora() + 60, "outra"), true));
        assertThrows(ResponseStatusException.class, () -> auth.lerQr(qr(ag, agora(), agora() + 60, "chave-jwt"), true));
    }

    @Test
    void chaveDeDispositivo() {
        auth.exigirDispositivo("chave-catraca");
        assertThrows(ResponseStatusException.class, () -> auth.exigirDispositivo("errada"));
        assertThrows(ResponseStatusException.class, () -> auth.exigirDispositivo(null));
    }

    @Test
    void perfilDoLogin() {
        String token = Jwt.assinar(Map.of("sub", UUID.randomUUID().toString(), "perfil", "USUARIO",
                "exp", agora() + 60), "chave-jwt");
        assertEquals("USUARIO", auth.exigir("Bearer " + token).perfil());
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> auth.exigir("Bearer " + token, "OPERADOR"));
        assertEquals(HttpStatus.FORBIDDEN, e.getStatusCode());
        assertThrows(ResponseStatusException.class, () -> auth.exigir(null));
    }
}
