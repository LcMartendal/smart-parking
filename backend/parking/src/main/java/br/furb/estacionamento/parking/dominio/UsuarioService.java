package br.furb.estacionamento.parking.dominio;

import br.furb.estacionamento.parking.infra.Log;
import br.furb.estacionamento.parking.seguranca.Autenticacao;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class UsuarioService implements ApplicationRunner {

    private final JdbcTemplate jdbc;
    private final Autenticacao auth;
    private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder();
    private final Map<String, String[]> iniciais;

    public UsuarioService(JdbcTemplate jdbc, Autenticacao auth,
                          @Value("${ADMIN_EMAIL:admin@estacionamento.local}") String adminEmail,
                          @Value("${ADMIN_SENHA:admin}") String adminSenha,
                          @Value("${OPERADOR_EMAIL:operador@estacionamento.local}") String opEmail,
                          @Value("${OPERADOR_SENHA:operador}") String opSenha) {
        this.jdbc = jdbc;
        this.auth = auth;
        this.iniciais = Map.of("ADMIN", new String[] {adminEmail, adminSenha},
                "OPERADOR", new String[] {opEmail, opSenha});
    }

    /** Cria o admin e o operador iniciais, se ainda não existirem. */
    @Override
    public void run(ApplicationArguments args) {
        iniciais.forEach((perfil, cred) -> {
            int n = jdbc.update("insert into usuario(id, nome, email, senha_hash, perfil) values (?, ?, ?, ?, ?) "
                    + "on conflict (email) do nothing", UUID.randomUUID(), perfil.toLowerCase(), cred[0],
                    bcrypt.encode(cred[1]), perfil);
            if (n == 1) {
                Log.info("usuário inicial criado", null, null, null, "perfil", perfil);
            }
        });
    }

    public Map<String, Object> cadastrar(String nome, String email, String senha) {
        if (email == null || !email.contains("@") || senha == null || senha.length() < 6) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "e-mail inválido ou senha com menos de 6 caracteres");
        }
        UUID id = UUID.randomUUID();
        try {
            jdbc.update("insert into usuario(id, nome, email, senha_hash, perfil) values (?, ?, ?, ?, 'USUARIO')",
                    id, nome == null ? email : nome, email.toLowerCase(), bcrypt.encode(senha));
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "e-mail já cadastrado");
        }
        return Map.of("id", id.toString(), "email", email.toLowerCase(), "perfil", "USUARIO");
    }

    public Map<String, Object> login(String email, String senha) {
        List<Map<String, Object>> r = jdbc.queryForList(
                "select id, senha_hash, perfil, nome from usuario where email = ?", email == null ? "" : email.toLowerCase());
        if (r.isEmpty() || senha == null || !bcrypt.matches(senha, (String) r.get(0).get("senha_hash"))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "e-mail ou senha inválidos");
        }
        UUID id = (UUID) r.get(0).get("id");
        String perfil = (String) r.get(0).get("perfil");
        return Map.of("token", auth.emitir(id, perfil, email.toLowerCase()), "usuarioId", id.toString(),
                "perfil", perfil, "nome", r.get(0).get("nome"));
    }
}
