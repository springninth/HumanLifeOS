CREATE TABLE memory_focus_notes (
    id UUID PRIMARY KEY,
    body VARCHAR(1000) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT memory_focus_notes_body_readable CHECK (btrim(body) <> '')
);

CREATE INDEX memory_focus_notes_newest_idx
    ON memory_focus_notes(created_at DESC, id DESC);
