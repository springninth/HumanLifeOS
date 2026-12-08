-- Rebuildable document-reference index. All facts stay in their original tables.
CREATE TABLE editor_record_links (
 record_type varchar(20) NOT NULL CHECK(record_type IN ('capture','journal')),
 record_id uuid NOT NULL,
 reference_id uuid NOT NULL,
 target_type varchar(32) NOT NULL CHECK(target_type IN ('finance_manual_record','finance_ledger_event','collection')),
 target_id uuid NOT NULL,
 PRIMARY KEY(record_type,record_id,reference_id,target_type,target_id)
);
CREATE INDEX editor_record_links_target ON editor_record_links(target_type,target_id);
