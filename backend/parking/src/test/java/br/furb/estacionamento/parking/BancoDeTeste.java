package br.furb.estacionamento.parking;

import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Banco de dados real para os testes de integração (scripts/testes.sh sobe um PostgreSQL só para isso).
 * Cada execução recria o schema "parking_teste" com as migrations do Flyway: o teste roda contra o
 * mesmo esquema da produção.
 */
public final class BancoDeTeste {

    public static final String SCHEMA = "parking_teste";
    public static final JdbcTemplate JDBC;
    public static final TransactionTemplate TX;

    static {
        String url = System.getenv("TESTE_DB_URL");
        DataSource ds = new DriverManagerDataSource(url + "?currentSchema=" + SCHEMA,
                System.getenv().getOrDefault("TESTE_DB_USER", "testes"),
                System.getenv().getOrDefault("TESTE_DB_PASSWORD", "testes"));
        Flyway flyway = Flyway.configure().dataSource(ds).schemas(SCHEMA).cleanDisabled(false).load();
        flyway.clean();
        flyway.migrate();
        JDBC = new JdbcTemplate(ds);
        TX = new TransactionTemplate(new DataSourceTransactionManager(ds));
    }

    private BancoDeTeste() {}
}
