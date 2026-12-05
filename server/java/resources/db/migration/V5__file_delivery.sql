CREATE TABLE file_delivery(
    code_hash text PRIMARY KEY,
    owner text NOT NULL REFERENCES account(name),
    name text NOT NULL,
    data bytea NOT NULL,
    bytes integer NOT NULL,
    expires bigint NOT NULL
);
CREATE INDEX file_delivery_owner ON file_delivery(owner);
CREATE INDEX file_delivery_expires ON file_delivery(expires);
