CREATE TABLE knowledge_conversations (
 id uuid PRIMARY KEY,title varchar(120) NOT NULL,revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(),updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE knowledge_answer_turns (
 id uuid PRIMARY KEY,conversation_id uuid NOT NULL REFERENCES knowledge_conversations(id),parent_turn_id uuid REFERENCES knowledge_answer_turns(id),
 request_key varchar(100) NOT NULL,
 question varchar(2000) NOT NULL,revision bigint NOT NULL DEFAULT 1,
 status varchar(16) NOT NULL CHECK(status IN ('queued','running','succeeded','failed','interrupted')),
 stage varchar(16) NOT NULL CHECK(stage IN ('plan','evidence','answer','complete')),
 provider varchar(40) NOT NULL DEFAULT 'codex_chatgpt',model varchar(160) NOT NULL,
 plan_attempts integer NOT NULL DEFAULT 0,answer_attempts integer NOT NULL DEFAULT 0,
 grant_limit integer NOT NULL DEFAULT 2,grant_remaining integer NOT NULL DEFAULT 2,grant_used integer NOT NULL DEFAULT 0,
 plan jsonb,evidence jsonb,answer jsonb,plan_output jsonb,answer_output jsonb,parent_context jsonb,
 lease_token uuid,lease_until timestamptz,error_code varchar(80),message varchar(800),
 created_at timestamptz NOT NULL DEFAULT now(),updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX knowledge_answer_queue ON knowledge_answer_turns(created_at,id) WHERE status='queued';
CREATE INDEX knowledge_answer_conversation ON knowledge_answer_turns(conversation_id,created_at,id);
