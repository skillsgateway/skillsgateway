-- Per-marketplace and global-default MCP settings (GW_FACADE_0039). A row with a NULL marketplace_id
-- is the global default; no row means the built-in default (off). Additive: creates no rows.
CREATE TYPE mcp_setting AS ENUM ('endpoint', 'global');

CREATE TABLE mcp_settings (
    id             BIGSERIAL PRIMARY KEY,
    marketplace_id BIGINT NULL REFERENCES marketplaces (id) ON DELETE CASCADE,
    setting        mcp_setting NOT NULL,
    enabled        BOOLEAN NOT NULL,
    reason         TEXT NULL,
    updated_by     TEXT NOT NULL,
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE NULLS NOT DISTINCT (marketplace_id, setting)
);
