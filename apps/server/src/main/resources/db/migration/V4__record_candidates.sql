CREATE TABLE record_candidates (
    id uuid PRIMARY KEY,
    source_type varchar(20) NOT NULL CHECK(source_type IN ('source','capture')),
    source_id uuid NOT NULL,
    source_revision bigint NOT NULL,
    quote_start integer NOT NULL,
    quote_end integer NOT NULL,
    quote text NOT NULL,
    classification varchar(20) NOT NULL CHECK(classification IN ('purchase','plan','negated','refund','uncertain')),
    suggested_title varchar(200) NOT NULL,
    suggested_amount numeric(14,2),
    suggested_date date,
    extractor_version varchar(60) NOT NULL,
    status varchar(20) NOT NULL DEFAULT 'pending' CHECK(status IN ('pending','accepted','dismissed')),
    accepted_collection_id uuid UNIQUE REFERENCES collections(id),
    revision bigint NOT NULL DEFAULT 1,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(source_type,source_id,source_revision,quote_start,extractor_version)
);
CREATE INDEX candidate_source ON record_candidates(source_type,source_id);
