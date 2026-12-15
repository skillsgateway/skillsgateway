package dev.skillsgateway.server.mcp;

import java.time.Instant;

/** One stored MCP setting; a null {@code marketplaceId} is the global default. */
record McpSettingRow(
        long id,
        Long marketplaceId,
        McpSetting setting,
        boolean enabled,
        String reason,
        String updatedBy,
        Instant updatedAt) {}
