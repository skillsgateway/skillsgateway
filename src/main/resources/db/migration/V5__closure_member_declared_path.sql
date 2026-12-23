-- The subdirectory a git-subdir source names (GW_INGEST_0077.4), apart from the clone URL so the
-- blast-radius query by clone_url stays exact. Additive and nullable: every existing row is valid as
-- it stands and stays NULL, which is right for every github member. A member written while an
-- operator had git-subdir enabled before this version keeps its "<url> <path>" declared_source and a
-- NULL path, unrepaired: that snapshot grafted the whole repository, and its record says so.
ALTER TABLE snapshot_closure_members ADD COLUMN declared_path TEXT;
