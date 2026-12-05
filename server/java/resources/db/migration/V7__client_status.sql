CREATE TABLE client_status(
    project text NOT NULL,
    account text NOT NULL,
    version text NOT NULL,
    platform text NOT NULL,
    state text NOT NULL,
    seen bigint NOT NULL,
    PRIMARY KEY(project,account)
);
