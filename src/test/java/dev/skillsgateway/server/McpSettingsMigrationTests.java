package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.reqstool.annotations.SVCs;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * V4 (MCP settings) applied to a database holding V3 rows: it is additive, so every row survives and
 * the new table starts empty, which is what makes every marketplace resolve to the default (GW_FACADE_0039).
 * The schema is built inside the suite's PostgreSQL and the real migration files run against it.
 */
class McpSettingsMigrationTests extends AbstractGatewayTest {

    @Autowired
    private DataSource dataSource;

    private Flyway flyway(String schema, String target) {
        return Flyway.configure()
                .dataSource(dataSource)
                .schemas(schema)
                .defaultSchema(schema)
                .createSchemas(true)
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0045"})
    void v4_adds_an_empty_settings_table_and_keeps_every_v3_row() throws Exception {
        String schema = "mig_mcp_" + Long.toString(System.nanoTime(), 36);
        try {
            flyway(schema, "3").migrate();
            try (Connection connection = dataSource.getConnection()) {
                connection.createStatement().execute("SET search_path TO " + schema);
                // Reset before the connection goes back to the pool, whatever happens below.
                try {
                    JdbcClient jdbc = JdbcClient.create(new SingleConnectionDataSource(connection, true));
                    jdbc.sql("INSERT INTO marketplaces (name, url, created_at) VALUES"
                                    + " ('alpha', 'https://forge.invalid/a.git', now()),"
                                    + " ('beta', 'https://forge.invalid/b.git', now())")
                            .update();
                    jdbc.sql("INSERT INTO vetting_chain_modes (marketplace_id, mode, updated_by, updated_at)"
                                    + " SELECT id, 'run-all', 'root', now() FROM marketplaces WHERE name = 'alpha'")
                            .update();
                    List<String> before = jdbc.sql("SELECT (to_jsonb(t))::text FROM marketplaces t ORDER BY id")
                            .query(String.class)
                            .list();

                    flyway(schema, "4").migrate();

                    assertThat(jdbc.sql("SELECT (to_jsonb(t))::text FROM marketplaces t ORDER BY id")
                                    .query(String.class)
                                    .list())
                            .isEqualTo(before);
                    assertThat(jdbc.sql("SELECT count(*) FROM vetting_chain_modes")
                                    .query(Long.class)
                                    .single())
                            .isEqualTo(1);
                    assertThat(jdbc.sql("SELECT count(*) FROM mcp_settings")
                                    .query(Long.class)
                                    .single())
                            .as("the migration creates no rows")
                            .isZero();

                    // One row per (scope, setting), the global scope included: NULLS NOT DISTINCT.
                    jdbc.sql("INSERT INTO mcp_settings (marketplace_id, setting, enabled, updated_by)"
                                    + " VALUES (NULL, 'endpoint', false, 'root')")
                            .update();
                    org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql(
                                            "INSERT INTO mcp_settings (marketplace_id, setting, enabled, updated_by)"
                                                    + " VALUES (NULL, 'endpoint', true, 'root')")
                                    .update())
                            .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
                } finally {
                    connection.createStatement().execute("RESET search_path");
                }
            }
        } finally {
            dropSchema(schema);
        }
    }

    private void dropSchema(String schema) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            connection.createStatement().execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }
}
