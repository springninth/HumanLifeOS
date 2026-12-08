ALTER TABLE day_analyses DROP CONSTRAINT day_analyses_source_label_check;
UPDATE day_analyses SET source_label = 'Codex · ChatGPT'
 WHERE source_label = 'Codex · ChatGPT Plus';
ALTER TABLE day_analyses ADD CONSTRAINT day_analyses_source_label_check
 CHECK (source_label IN ('ChatGPT 手动整理', 'Codex · ChatGPT'));
