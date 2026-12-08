ALTER TABLE editor_record_links ALTER COLUMN target_id TYPE varchar(80) USING target_id::text;
ALTER TABLE editor_record_links DROP CONSTRAINT editor_record_links_target_type_check;
ALTER TABLE editor_record_links ADD CONSTRAINT editor_record_links_target_type_check
 CHECK(target_type IN ('finance_manual_record','finance_ledger_event','collection','project','task','steam'));
