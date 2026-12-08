-- Tasks remain authoritative in tasks; this is the existing understanding provenance link.
ALTER TABLE understanding_record_links DROP CONSTRAINT understanding_record_links_target_type_check;
ALTER TABLE understanding_record_links ADD CONSTRAINT understanding_record_links_target_type_check
 CHECK(target_type IN ('event','finance_manual_record','finance_ledger_event','collection','task'));
