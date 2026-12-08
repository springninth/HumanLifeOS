ALTER TABLE day_analyses DROP CONSTRAINT day_analyses_source_label_check;
ALTER TABLE day_analyses ADD CONSTRAINT day_analyses_source_label_check CHECK (source_label IN ('ChatGPT 手动整理','Codex · ChatGPT','API · 兼容通道','Antigravity · Google'));
ALTER TABLE range_analyses DROP CONSTRAINT range_analyses_source_label_check;
ALTER TABLE range_analyses ADD CONSTRAINT range_analyses_source_label_check CHECK (source_label IN ('ChatGPT 手动整理','Codex · ChatGPT','API · 兼容通道','Antigravity · Google'));
