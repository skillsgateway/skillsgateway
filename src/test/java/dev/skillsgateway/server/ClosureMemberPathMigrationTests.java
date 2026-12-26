package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.reqstool.annotations.SVCs;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * V5 (a closure member's declared path, GW_INGEST_0077.4) applied to a database holding V4 rows: it
 * is additive and nullable, so an existing member row survives unchanged with no path, including
 * one a pre-V5 gateway wrote for a git-subdir source with its path folded into the declared source,
 * which is deliberately left as it was. The schema is built inside the suite's PostgreSQL and the
 * real migration files run against it.
 */
class ClosureMemberPathMigrationTests extends AbstractGatewayTest {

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
    @SVCs({"SVC_GW_INGEST_0077.4"})
    void v5_adds_a_null_path_to_every_v4_member_and_accepts_a_git_subdir_member() throws Exception {
        String schema = "mig_path_" + Long.toString(System.nanoTime(), 36);
        try {
            flyway(schema, "4").migrate();
            try (Connection connection = dataSource.getConnection()) {
                connection.createStatement().execute("SET search_path TO " + schema);
                try {
                    JdbcClient jdbc = JdbcClient.create(new SingleConnectionDataSource(connection, true));
                    jdbc.sql("INSERT INTO marketplaces (name, url, created_at) VALUES"
                                    + " ('alpha', 'https://forge.invalid/a.git', now())")
                            .update();
                    jdbc.sql("INSERT INTO snapshots (marketplace_id, sha, upstream_sha, state, created_at)"
                                    + " SELECT id, 'c0', 'u0', 'held', now() FROM marketplaces")
                            .update();
                    jdbc.sql("INSERT INTO snapshot_closures (snapshot_id, digest, upstream_sha, transformer_version,"
                                    + " created_at) SELECT id, 'd0', 'u0', '1', now() FROM snapshots")
                            .update();
                    String member = "INSERT INTO snapshot_closure_members (closure_id, plugin_name, source_type,"
                            + " declared_source, clone_url, resolved_sha, tree_sha, graft_path, object_count,"
                            + " inflated_bytes) SELECT id, :name, :type, :declared, :url, 'r0', 't0', :graft, 1, 1"
                            + " FROM snapshot_closures";
                    jdbc.sql(member)
                            .param("name", "tools")
                            .param("type", "github")
                            .param("declared", "acme/tools")
                            .param("url", "https://forge.invalid/acme/tools")
                            .param("graft", "_plugins/tools")
                            .update();
                    // What a pre-V5 gateway recorded for a git-subdir source it grafted whole.
                    jdbc.sql(member)
                            .param("name", "mono")
                            .param("type", "git-subdir")
                            .param("declared", "https://forge.invalid/mono.git plugin")
                            .param("url", "https://forge.invalid/mono.git")
                            .param("graft", "_plugins/mono")
                            .update();
                    String rows = "SELECT (to_jsonb(m) - 'declared_path')::text FROM snapshot_closure_members m"
                            + " ORDER BY id";
                    var before = jdbc.sql(rows).query(String.class).list();

                    flyway(schema, "5").migrate();

                    assertThat(jdbc.sql(rows).query(String.class).list()).isEqualTo(before);
                    assertThat(jdbc.sql("SELECT count(*) FROM snapshot_closure_members WHERE declared_path IS NULL")
                                    .query(Long.class)
                                    .single())
                            .isEqualTo(2);
                    assertThat(jdbc.sql("SELECT declared_source FROM snapshot_closure_members WHERE plugin_name"
                                            + " = 'mono'")
                                    .query(String.class)
                                    .single())
                            .as("the pre-V5 record is left saying what happened")
                            .isEqualTo("https://forge.invalid/mono.git plugin");

                    jdbc.sql("INSERT INTO snapshot_closure_members (closure_id, plugin_name, source_type,"
                                    + " declared_source, declared_path, clone_url, resolved_sha, tree_sha, graft_path,"
                                    + " object_count, inflated_bytes) SELECT id, 'sub', 'git-subdir',"
                                    + " 'https://forge.invalid/mono.git', 'plugin', 'https://forge.invalid/mono.git',"
                                    + " 'r1', 't1', '_plugins/sub', 1, 1 FROM snapshot_closures")
                            .update();
                    assertThat(jdbc.sql("SELECT declared_path FROM snapshot_closure_members WHERE plugin_name = 'sub'")
                                    .query(String.class)
                                    .single())
                            .isEqualTo("plugin");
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
