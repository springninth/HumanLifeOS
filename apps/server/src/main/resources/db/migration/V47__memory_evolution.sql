ALTER TABLE memory_items
  ADD COLUMN observed_on date,
  ADD COLUMN observed_basis varchar(16) NOT NULL DEFAULT 'unknown'
    CHECK (observed_basis IN ('source_date','unknown')),
  ADD CONSTRAINT memory_observed_date_pair CHECK (
    (observed_on IS NULL AND observed_basis='unknown')
    OR (observed_on IS NOT NULL AND observed_basis='source_date')
  );

UPDATE memory_items m SET observed_on=c.occurred_on,observed_basis='source_date'
FROM captures c WHERE m.source_type='capture' AND m.source_id=c.id
  AND m.source_revision=c.revision AND c.deleted_at IS NULL AND c.occurred_on IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM memory_understanding_candidates x
    WHERE x.accepted_memory_id=m.id AND x.status='accepted'
      AND (x.source_type<>m.source_type OR x.source_id<>m.source_id OR x.source_revision<>m.source_revision));
UPDATE memory_items m SET observed_on=j.journal_date,observed_basis='source_date'
FROM journals j WHERE m.source_type='journal' AND m.source_id=j.id
  AND m.source_revision=j.revision AND j.journal_date IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM memory_understanding_candidates x
    WHERE x.accepted_memory_id=m.id AND x.status='accepted'
      AND (x.source_type<>m.source_type OR x.source_id<>m.source_id OR x.source_revision<>m.source_revision));
UPDATE memory_items m SET observed_on=s.document_date,observed_basis='source_date'
FROM source_documents s WHERE m.source_type='source' AND m.source_id=s.id
  AND m.source_revision=s.revision AND s.present AND s.document_date IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM memory_understanding_candidates x
    WHERE x.accepted_memory_id=m.id AND x.status='accepted'
      AND (x.source_type<>m.source_type OR x.source_id<>m.source_id OR x.source_revision<>m.source_revision));
UPDATE memory_items m SET observed_on=d.event_date,observed_basis='source_date'
FROM daily_events d WHERE m.source_type='daily_event' AND m.source_id=d.id
  AND m.source_revision=d.revision AND d.deleted_at IS NULL AND d.event_date IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM memory_understanding_candidates x
    WHERE x.accepted_memory_id=m.id AND x.status='accepted'
      AND (x.source_type<>m.source_type OR x.source_id<>m.source_id OR x.source_revision<>m.source_revision));

ALTER TABLE memory_understanding_candidates
  ADD COLUMN transition_direction varchar(16) NOT NULL DEFAULT 'successor'
    CHECK (transition_direction IN ('successor','predecessor'));
