package br.furb.estacionamento.parking.seguranca;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import br.furb.estacionamento.parking.dominio.Regras;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Testes unitários: nada de banco, broker ou rede. */
class JwtTest {

    private static long agora() {
        return Instant.now().getEpochSecond();
    }

    @Test
    void assinaEVerifica() {
        String t = Jwt.assinar(Map.of("sub", "abc", "perfil", "USUARIO", "exp", agora() + 60), "chave");
        assertEquals("abc", Jwt.verificar(t, "chave").get("sub"));
    }

    @Test
    void recusaAssinaturaDeOutraChave() {
        String t = Jwt.assinar(Map.of("sub", "abc", "exp", agora() + 60), "chave");
        assertThrows(IllegalArgumentException.class, () -> Jwt.verificar(t, "outra"));
    }

    @Test
    void recusaTokenAlterado() {
        String t = Jwt.assinar(Map.of("sub", "abc", "perfil", "USUARIO", "exp", agora() + 60), "chave");
        String[] p = t.split("\\.");
        String admin = Jwt.assinar(Map.of("sub", "abc", "perfil", "ADMIN", "exp", agora() + 60), "x").split("\\.")[1];
        assertThrows(IllegalArgumentException.class, () -> Jwt.verificar(p[0] + "." + admin + "." + p[2], "chave"));
    }

    @Test
    void recusaExpirado() {
        String t = Jwt.assinar(Map.of("sub", "abc", "exp", agora() - 1), "chave");
        assertThrows(IllegalArgumentException.class, () -> Jwt.verificar(t, "chave"));
    }

    @Test
    void recusaMalformado() {
        assertThrows(IllegalArgumentException.class, () -> Jwt.verificar("nao.e.jwt", "chave"));
        assertThrows(IllegalArgumentException.class, () -> Jwt.verificar("um-pedaco-so", "chave"));
    }

    @Test
    void prazoEmSegundosSubstituiOsMinutos() {
        Regras padrao = new Regras(50, 60, 90, "", 30, new BigDecimal("0.5"), BigDecimal.TEN);
        Regras f7 = new Regras(50, 60, 90, "10", 30, new BigDecimal("0.5"), BigDecimal.TEN);
        assertEquals(Duration.ofMinutes(90), padrao.prazoPagamento);
        assertEquals(Duration.ofSeconds(10), f7.prazoPagamento);
    }
}
