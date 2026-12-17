package dev.skillsgateway.server.mcp;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Persistence for MCP settings (GW_FACADE_0039): one row per (scope, setting), upserted in place
 * with {@code NULLS NOT DISTINCT}, so history lives on the audit ledger and not in this table.
 */
@Repository
public class McpSettingsRepository {

    private final JdbcClient jdbc;

    public McpSettingsRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    McpSettingRow upsert(Long marketplaceId, McpSetting setting, boolean enabled, String reason, String updatedBy) {
        return jdbc.sql("INSERT INTO mcp_settings (marketplace_id, setting, enabled, reason, updated_by, updated_at)"
                        + " VALUES (:marketplaceId, :setting::mcp_setting, :enabled, :reason, :updatedBy, :now)"
                        + " ON CONFLICT (marketplace_id, setting) DO UPDATE"
                        + " SET enabled = :enabled, reason = :reason, updated_by = :updatedBy, updated_at = :now"
                        + " RETURNING *")
                .param("marketplaceId", marketplaceId)
                .param("setting", setting.wire())
                .param("enabled", enabled)
                .param("reason", reason)
                .param("updatedBy", updatedBy)
                .param("now", OffsetDateTime.now())
                .query(McpSettingsRepository::map)
                .single();
    }

    /** Removes a marketplace's override; answers whether a row went away. */
    boolean delete(long marketplaceId, McpSetting setting) {
        return jdbc.sql("DELETE FROM mcp_settings WHERE marketplace_id = :marketplaceId"
                                + " AND setting = :setting::mcp_setting")
                        .param("marketplaceId", marketplaceId)
                        .param("setting", setting.wire())
                        .update()
                > 0;
    }

    /** The rows that decide one marketplace: its own and the global defaults. */
    List<McpSettingRow> findFor(long marketplaceId) {
        return jdbc.sql("SELECT * FROM mcp_settings WHERE marketplace_id = :marketplaceId OR marketplace_id IS NULL")
                .param("marketplaceId", marketplaceId)
                .query(McpSettingsRepository::map)
                .list();
    }

    /**
     * One scope's row for one setting (a null marketplace id is the global default), locked until the surrounding transaction ends, so a change
     * decided from it cannot interleave with another change to the same row.
     */
    Optional<McpSettingRow> findForUpdate(Long marketplaceId, McpSetting setting) {
        return jdbc.sql("SELECT * FROM mcp_settings WHERE marketplace_id IS NOT DISTINCT FROM :marketplaceId"
                        + " AND setting = :setting::mcp_setting FOR UPDATE")
                .param("marketplaceId", marketplaceId, Types.BIGINT)
                .param("setting", setting.wire())
                .query(McpSettingsRepository::map)
                .optional();
    }

    List<McpSettingRow> findGlobal() {
        return jdbc.sql("SELECT * FROM mcp_settings WHERE marketplace_id IS NULL")
                .query(McpSettingsRepository::map)
                .list();
    }

    List<McpSettingRow> listAll() {
        return jdbc.sql("SELECT * FROM mcp_settings")
                .query(McpSettingsRepository::map)
                .list();
    }

    private static McpSettingRow map(ResultSet rs, int rowNum) throws SQLException {
        long marketplace = rs.getLong("marketplace_id");
        Long marketplaceId = rs.wasNull() ? null : marketplace;
        return new McpSettingRow(
                rs.getLong("id"),
                marketplaceId,
                McpSetting.of(rs.getString("setting")),
                rs.getBoolean("enabled"),
                rs.getString("reason"),
                rs.getString("updated_by"),
                rs.getObject("updated_at", OffsetDateTime.class).toInstant());
    }
}
