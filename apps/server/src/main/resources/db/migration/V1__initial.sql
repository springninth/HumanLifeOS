CREATE TABLE change_clock (id integer PRIMARY KEY CHECK (id=1), value bigint NOT NULL);
INSERT INTO change_clock VALUES (1,0);
CREATE TABLE captures (
 id uuid PRIMARY KEY, content text NOT NULL CHECK(length(content) BETWEEN 1 AND 20000),
 original_content text NOT NULL, revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(), deleted_at timestamptz
);
CREATE TABLE projects (
 id uuid PRIMARY KEY, title varchar(200) NOT NULL, description text NOT NULL DEFAULT '',
 status varchar(20) NOT NULL CHECK(status IN ('active','paused','archived')),
 revision bigint NOT NULL DEFAULT 1, created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE tasks (
 id uuid PRIMARY KEY, title varchar(200) NOT NULL, notes text NOT NULL DEFAULT '',
 project_id uuid REFERENCES projects(id), status varchar(20) NOT NULL CHECK(status IN ('todo','doing','done')),
 planned_date date, completed_at timestamptz, revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE journals (
 id uuid PRIMARY KEY, journal_date date NOT NULL UNIQUE, body text NOT NULL CHECK(length(body)<=50000),
 revision bigint NOT NULL DEFAULT 1, created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE changes (
 cursor bigint PRIMARY KEY, object_type varchar(30) NOT NULL, object_id uuid NOT NULL,
 revision bigint NOT NULL, action varchar(30) NOT NULL, operation_id varchar(100) NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE revisions (
 object_type varchar(30) NOT NULL, object_id uuid NOT NULL, revision bigint NOT NULL,
 snapshot text NOT NULL, created_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(object_type,object_id,revision)
);
CREATE TABLE operations (
 id varchar(100) PRIMARY KEY, request_hash varchar(64) NOT NULL, response text NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE jobs (
 id uuid PRIMARY KEY, object_id uuid NOT NULL REFERENCES captures(id), source_revision bigint NOT NULL,
 kind varchar(50) NOT NULL, status varchar(30) NOT NULL DEFAULT 'blocked',
 reason varchar(100) NOT NULL DEFAULT 'AI_NOT_CONFIGURED', created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(object_id,source_revision,kind)
);
CREATE INDEX captures_created ON captures(created_at DESC,id);
CREATE INDEX tasks_project ON tasks(project_id);
CREATE INDEX changes_object ON changes(object_type,object_id,cursor);
