CREATE TABLE day_narrative_drafts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    draft_date DATE NOT NULL UNIQUE,
    body TEXT NOT NULL,
    context_text TEXT NOT NULL,
    source_label TEXT NOT NULL CHECK (source_label IN ('规则提纲','人工编辑')),
    revision BIGINT NOT NULL DEFAULT 1,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
