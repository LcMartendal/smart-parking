package br.furb.estacionamento.parking.web;

import br.furb.estacionamento.parking.dominio.AgendamentoService;
import br.furb.estacionamento.parking.dominio.UsuarioService;
import br.furb.estacionamento.parking.infra.RabbitConfig;
import br.furb.estacionamento.parking.seguranca.Autenticacao;
import br.furb.estacionamento.parking.seguranca.Autenticacao.Usuario;
import java.net.URI;
import java.net.InetAddress;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class ApiController {

    public record CadastroIn(String nome, String email, String senha) {}

    public record LoginIn(String email, String senha) {}

    public record AgendamentoIn(String inicio) {}

    public record JanelaIn(String inicio, int capacidade) {}

    private static final String AUTH = "Authorization";

    private final UsuarioService usuarios;
    private final AgendamentoService agendamentos;
    private final Autenticacao auth;
    private final JdbcTemplate jdbc;

    public ApiController(UsuarioService usuarios, AgendamentoService agendamentos, Autenticacao auth,
                         JdbcTemplate jdbc) {
        this.usuarios = usuarios;
        this.agendamentos = agendamentos;
        this.auth = auth;
        this.jdbc = jdbc;
    }

    private static Instant instante(String s) {
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException | NullPointerException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "data/hora inválida (ISO-8601, ex. 2026-11-25T15:00:00Z)");
        }
    }

    private static UUID id(String s) {
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "agendamento não encontrado");
        }
    }

    // --------------------------------------------------------------- auth (RF-01)

    @PostMapping("/api/auth/cadastro")
    public ResponseEntity<Map<String, Object>> cadastro(@RequestBody CadastroIn in) {
        return ResponseEntity.status(HttpStatus.CREATED).body(usuarios.cadastrar(in.nome(), in.email(), in.senha()));
    }

    @PostMapping("/api/auth/login")
    public Map<String, Object> login(@RequestBody LoginIn in) {
        return usuarios.login(in.email(), in.senha());
    }

    // --------------------------------------------------------------- agendamentos

    /** R3: responde 202 com o id e o Location; o cliente consulta o status depois. */
    @PostMapping("/api/agendamentos")
    public ResponseEntity<Map<String, Object>> criar(@RequestHeader(value = AUTH, required = false) String a,
                                                     @RequestBody AgendamentoIn in) {
        Usuario u = auth.exigir(a, "USUARIO");
        Map<String, Object> r = agendamentos.criar(u, instante(in.inicio()));
        return ResponseEntity.accepted().location(URI.create("/api/agendamentos/" + r.get("id"))).body(r);
    }

    @GetMapping("/api/agendamentos")
    public List<Map<String, Object>> meus(@RequestHeader(value = AUTH, required = false) String a) {
        return agendamentos.doUsuario(auth.exigir(a, "USUARIO"));
    }

    @GetMapping("/api/agendamentos/{id}")
    public Map<String, Object> um(@RequestHeader(value = AUTH, required = false) String a, @PathVariable String id) {
        return agendamentos.consultar(auth.exigir(a, "USUARIO", "OPERADOR", "ADMIN"), id(id));
    }

    @PostMapping("/api/agendamentos/{id}/cancelamento")
    public ResponseEntity<Map<String, Object>> cancelar(@RequestHeader(value = AUTH, required = false) String a,
                                                        @PathVariable String id) {
        Map<String, Object> r = agendamentos.cancelar(auth.exigir(a, "USUARIO"), id(id));
        return ResponseEntity.accepted().location(URI.create("/api/agendamentos/" + id)).body(r);
    }

    @GetMapping("/api/agendamentos/{id}/qr")
    public Map<String, Object> qr(@RequestHeader(value = AUTH, required = false) String a, @PathVariable String id) {
        return agendamentos.qr(auth.exigir(a, "USUARIO"), id(id));
    }

    // --------------------------------------------------------------- admin
    // A lista "agendamentos do dia" do operador fica no Parking Control (CQRS, lado de leitura).

    @PutMapping("/api/admin/janelas")
    public Map<String, Object> janela(@RequestHeader(value = AUTH, required = false) String a,
                                      @RequestBody JanelaIn in) {
        auth.exigir(a, "ADMIN");
        if (in.capacidade() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "capacidade inválida");
        }
        return agendamentos.definirCapacidade(instante(in.inicio()), in.capacidade());
    }

    @GetMapping("/api/admin/janelas")
    public Map<String, Object> verJanela(@RequestHeader(value = AUTH, required = false) String a,
                                         @RequestParam String inicio) {
        auth.exigir(a, "OPERADOR", "ADMIN");
        return agendamentos.janela(instante(inicio));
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
        Map<String, Object> corpo = Map.of("status", db, "db", db,
                "broker", RabbitConfig.BROKER_UP.get() ? "UP" : "DOWN",
                "service", "parking", "replica", InetAddress.getLocalHost().getHostName());
        return ResponseEntity.status("UP".equals(db) ? 200 : 503).body(corpo);
    }
}
