CREATE TABLE fragment(project text, path text, ordinal integer, content text NOT NULL, embedding vector(256) NOT NULL,
    PRIMARY KEY(project,path,ordinal));
