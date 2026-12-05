CREATE TABLE merge_proposal(
    id text PRIMARY KEY,
    project text NOT NULL,
    path text NOT NULL,
    base text NOT NULL,
    local text NOT NULL,
    remote text NOT NULL,
    result text,
    explanation text NOT NULL,
    local_author text NOT NULL,
    remote_author text NOT NULL,
    created bigint NOT NULL,
    status text NOT NULL DEFAULT 'pending',
    decided_by text,
    decided_at bigint,
    applied_revision bigint,
    UNIQUE(project,path,base,local,remote,local_author)
);
CREATE INDEX merge_proposal_project ON merge_proposal(project,created DESC);

ALTER TABLE ai_merge ADD COLUMN policy integer NOT NULL DEFAULT 0;
