package br.furb.estacionamento.control.web;

import br.furb.estacionamento.control.dominio.AcessoService;
import br.furb.estacionamento.control.infra.RabbitConfig;
import br.furb.estacionamento.control.seguranca.Autenticacao;
import br.furb.estacionamento.control.seguranca.Autenticacao.Usuario;
import java.net.InetAddress;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class ApiController {

    public record EntradaIn(String qr, String foto) {}

    public record SaidaIn(String qr) {}

    public record AberturaIn(String agendamentoId, String motivo) {}

    private static final String AUTH = "Authorization";

    private final AcessoService acessos;
    private final Autenticacao auth;
    private final JdbcTemplate jdbc;

    public ApiController(AcessoService acessos, Autenticacao auth, JdbcTemplate jdbc) {
        this.acessos = acessos;
        this.auth = auth;
        this.jdbc = jdbc;
    }

    private static UUID uuid(String s, HttpStatus seInvalido, String msg) {
        try {
            return UUID.fromString(s);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(seInvalido, msg);
        }
    }

    private LocalDate dia(String s) {
        if (s == null || s.isBlank()) {
            return acessos.hoje();
        }
        try {
            return LocalDate.parse(s);
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "dia inválido (ex. 2026-11-25)");
        }
    }

    // --------------------------------------------------------------- catraca (dispositivo)

    @PostMapping("/api/catraca/entrada")
    public Map<String, Object> entrada(@RequestHeader(value = "X-Device-Key", required = false) String chave,
                                       @RequestBody EntradaIn in) {
        auth.exigirDispositivo(chave);
        UUID ag = auth.lerQr(in.qr(), true);
        return acessos.entrada(ag, AcessoService.decodificarFoto(in.foto()));
    }

    @PostMapping("/api/catraca/saida")
    public Map<String, Object> saida(@RequestHeader(value = "X-Device-Key", required = false) String chave,
                                     @RequestBody SaidaIn in) {
        auth.exigirDispositivo(chave);
        // a saída aceita QR vencido: o carro pode sair depois do fim da janela
        return acessos.saida(auth.lerQr(in.qr(), false));
    }

    // --------------------------------------------------------------- operador

    @PostMapping("/api/operador/abertura-manual")
    public Map<String, Object> aberturaManual(@RequestHeader(value = AUTH, required = false) String a,
                                              @RequestBody AberturaIn in) {
        Usuario u = auth.exigir(a, "OPERADOR", "ADMIN");
        if (in.motivo() == null || in.motivo().trim().length() < 3) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "motivo obrigatório (mínimo 3 caracteres)");
        }
        UUID ag = uuid(in.agendamentoId(), HttpStatus.BAD_REQUEST, "agendamentoId inválido");
        return acessos.aberturaManual(ag, in.motivo().trim(), u.id());
    }

    @GetMapping("/api/acessos")
    public List<Map<String, Object>> acessos(@RequestHeader(value = AUTH, required = false) String a,
                                             @RequestParam(required = false) String dia) {
        auth.exigir(a, "OPERADOR", "ADMIN");
        return acessos.acessosDoDia(dia(dia));
    }

    /** CQRS: consulta servida pelo modelo de leitura (projeção), não pelo Parking. */
    @GetMapping("/api/operador/agendamentos")
    public List<Map<String, Object>> agendamentosDoDia(@RequestHeader(value = AUTH, required = false) String a,
                                                       @RequestParam(required = false) String dia) {
        auth.exigir(a, "OPERADOR", "ADMIN");
        return acessos.agendamentosDoDia(dia(dia));
    }

    // --------------------------------------------------------------- notas

    @GetMapping("/api/notas")
    public List<Map<String, Object>> notas(@RequestHeader(value = AUTH, required = false) String a) {
        Usuario u = auth.exigir(a, "USUARIO", "OPERADOR", "ADMIN");
        return acessos.notas(u.ehUsuario() ? u.id() : null);
    }

    @GetMapping("/api/notas/{id}/foto")
    public ResponseEntity<byte[]> foto(@RequestHeader(value = AUTH, required = false) String a,
                                       @PathVariable String id) {
        Usuario u = auth.exigir(a, "USUARIO", "OPERADOR", "ADMIN");
        byte[] foto = acessos.foto(uuid(id, HttpStatus.NOT_FOUND, "nota não encontrada"), u.ehUsuario() ? u.id() : null);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).body(foto);
    }

    @PostMapping("/api/admin/notas/limpeza")
    public Map<String, Object> limpeza(@RequestHeader(value = AUTH, required = false) String a,
                                       @RequestParam String ate) {
        auth.exigir(a, "ADMIN");
        return acessos.limparNotas(dia(ate));
    }

    // --------------------------------------------------------------- health

    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() throws Exception {
        String db;
        try {
            jdbc.queryForObject("select 1", Integer.class);
            db = "UP";
        } catch (Exception e) {
            db = "DOWN";
        }
        // broker fora não derruba o health: o serviço continua atendendo e a outbox acumula (F6)
        Map<String, Object> corpo = Map.of("status", db, "db", db,
                "broker", RabbitConfig.BROKER_UP.get() ? "UP" : "DOWN",
                "service", "parking-control", "replica", InetAddress.getLocalHost().getHostName());
        return ResponseEntity.status("UP".equals(db) ? 200 : 503).body(corpo);
    }
}
