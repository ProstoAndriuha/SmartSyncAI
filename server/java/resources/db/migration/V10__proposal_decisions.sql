ALTER TABLE merge_proposal ADD COLUMN decided_revision bigint;
UPDATE merge_proposal SET decided_revision = applied_revision WHERE applied_revision IS NOT NULL;
