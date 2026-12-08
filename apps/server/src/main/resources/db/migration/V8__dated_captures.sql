ALTER TABLE captures
 ADD COLUMN occurred_on date,
 ADD COLUMN date_basis varchar(20),
 ADD COLUMN source_label varchar(255),
 ADD CONSTRAINT captures_date_basis_check CHECK (date_basis IN ('user_supplied','source_date')),
 ADD CONSTRAINT captures_date_pair_check CHECK ((occurred_on IS NULL) = (date_basis IS NULL));

CREATE INDEX captures_occurred_on ON captures(occurred_on) WHERE deleted_at IS NULL;
