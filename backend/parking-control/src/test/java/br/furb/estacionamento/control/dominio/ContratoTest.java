package br.furb.estacionamento.control.dominio;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import br.furb.estacionamento.control.Eventos;
import br.furb.estacionamento.control.infra.Envelope;
import br.furb.estacionamento.control.infra.Envelope.MensagemInvalida;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** Testes unitários: validação de contrato (F4, versionamento) e decodificação da foto. Sem banco. */
class ContratoTest {

    private final UUID ag = UUID.randomUUID();
    private final UUID u = UUID.randomUUID();

    @Test
    void aceitaOsQuatroTiposDeAgendamento() {
        for (String t : new String[] {"AgendamentoCriado", "AgendamentoConfirmado", "AgendamentoCancelado",
                "AgendamentoExpirado"}) {
            assertDoesNotThrow(() -> Projecao.validar(Eventos.evento(t, ag, u)), t);
        }
    }

    @Test
    void leitorToleranteAceitaV2ComCampoNovo() {
        ObjectNode v2 = Eventos.envelope("AgendamentoConfirmado", 2, ag, u);
        ((ObjectNode) v2.get("payload")).put("valor", 10.0);
        Envelope e = Eventos.ler(v2);
        assertDoesNotThrow(() -> Projecao.validar(e));
        assertEquals(2, e.version());
    }

    @Test
    void recusaVersaoZeroTipoDesconhecidoECampoFaltando() {
        assertThrows(MensagemInvalida.class, () -> Projecao.validar(Eventos.ler(Eventos.envelope("AgendamentoCriado", 0, ag, u))));
        assertThrows(MensagemInvalida.class, () -> Projecao.validar(Eventos.ler(Eventos.envelope("Outro", 1, ag, u))));
        ObjectNode semUsuario = Eventos.envelope("AgendamentoCriado", 1, ag, u);
        ((ObjectNode) semUsuario.get("payload")).remove("usuarioId");
        assertThrows(MensagemInvalida.class, () -> Projecao.validar(Eventos.ler(semUsuario)));
        ObjectNode dataRuim = Eventos.envelope("AgendamentoCriado", 1, ag, u);
        ((ObjectNode) dataRuim.get("payload")).put("inicio", "amanhã");
        assertThrows(MensagemInvalida.class, () -> Projecao.validar(Eventos.ler(dataRuim)));
    }

    @Test
    void recusaJsonQuebradoEEnvelopeIncompleto() {
        assertThrows(MensagemInvalida.class, () -> Envelope.ler("{nao e json".getBytes()));
        assertThrows(MensagemInvalida.class, () -> Envelope.ler("{\"messageId\":\"x\"}".getBytes()));
        ObjectNode extra = Eventos.envelope("AgendamentoExpirado", 1, ag, u);
        extra.put("campoExtra", 1);
        assertThrows(MensagemInvalida.class, () -> Eventos.ler(extra));
    }

    @Test
    void decodificaFotoComESemPrefixoDataUrl() {
        byte[] foto = {1, 2, 3};
        String b64 = Base64.getEncoder().encodeToString(foto);
        assertArrayEquals(foto, AcessoService.decodificarFoto(b64));
        assertArrayEquals(foto, AcessoService.decodificarFoto("data:image/jpeg;base64," + b64));
        assertNull(AcessoService.decodificarFoto(null));
        assertThrows(ResponseStatusException.class, () -> AcessoService.decodificarFoto("isso não é base64!"));
    }
}
