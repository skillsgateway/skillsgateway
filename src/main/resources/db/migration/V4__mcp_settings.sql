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

-- The ledger trim's test for a later MCP delivery of the same commit to the same identity
-- (GW_RETENTION_0012). Partial on the delivering events, which no row carries before this version.
CREATE INDEX idx_fetch_log_mcp_delivery ON fetch_log (principal, marketplace, sha, id DESC)
    WHERE event IN ('mcp-list', 'mcp-get', 'mcp-load', 'mcp-read', 'mcp-directory');

-- Which machine credential registered a subscriber, so revoking the credential can disable it.
-- NULL on every existing row: who created those was not recorded.
ALTER TABLE webhook_subscribers ADD COLUMN created_by_token BIGINT;

-- A withdrawal made by removing a marketplace is not one a successor of the name inherits.
ALTER TABLE snapshots ADD COLUMN revoked_by_removal BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE snapshots SET revoked_by_removal = TRUE WHERE violation LIKE 'marketplace removed: %';

-- What each virtual catalog revision carried, so the affected-identities report can name who
-- received a commit through the catalog. Revisions built before this migration are not listed.
CREATE TABLE catalog_constituents (
    catalog_sha TEXT NOT NULL,
    marketplace_id BIGINT NOT NULL REFERENCES marketplaces (id) ON DELETE CASCADE,
    sha TEXT NOT NULL,
    PRIMARY KEY (catalog_sha, marketplace_id)
);
CREATE INDEX idx_catalog_constituents_commit ON catalog_constituents (marketplace_id, sha);

-- Which colliding plugin names a name-collision waiver accepted; NULL for waivers made before this
-- column, which keep covering whatever they covered.
ALTER TABLE vetting_waivers ADD COLUMN accepted_collisions TEXT;

-- The ledger trim counts what a sink has been delivered, not what was queued for it: how far the
-- sink's batches run without a skip, and where each queued batch starts.
ALTER TABLE audit_sinks ADD COLUMN exported_position BIGINT NOT NULL DEFAULT 0;
UPDATE audit_sinks SET exported_position = cursor_position;
ALTER TABLE webhook_deliveries ADD COLUMN audit_after BIGINT;

-- Whose a principal name is at an issuer, so stored roles do not follow a reassigned name.
CREATE TABLE principal_bindings (
    principal TEXT NOT NULL,
    issuer TEXT NOT NULL,
    subject TEXT NOT NULL,
    bound_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (principal, issuer)
);

-- The commit IDs the gateway served in place of the approved upstream commit (GW_FACADE_0045), oldest
-- first, so that a client holding any of them can be told the snapshot's state. Filled for what is
-- already published by the rewrite at the first start.
ALTER TABLE snapshots ADD COLUMN served_shas TEXT[] NOT NULL DEFAULT '{}';
