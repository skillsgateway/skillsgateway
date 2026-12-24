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
