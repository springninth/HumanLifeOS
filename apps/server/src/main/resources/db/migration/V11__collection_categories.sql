CREATE TABLE collection_categories (
 code varchar(64) PRIMARY KEY,
 id uuid NOT NULL UNIQUE,
 label varchar(50) NOT NULL,
 sort_order integer NOT NULL DEFAULT 0,
 archived_at timestamptz,
 revision bigint NOT NULL DEFAULT 1,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(),
 CONSTRAINT collection_categories_label_readable CHECK (length(btrim(label)) > 0)
);

INSERT INTO collection_categories(code,id,label,sort_order) VALUES
 ('device','00000000-0000-4000-8000-000000000001','设备',10),
 ('box','00000000-0000-4000-8000-000000000002','包装盒',20),
 ('game','00000000-0000-4000-8000-000000000003','游戏',30),
 ('photo','00000000-0000-4000-8000-000000000004','照片',40),
 ('ticket','00000000-0000-4000-8000-000000000005','票据',50),
 ('trip','00000000-0000-4000-8000-000000000006','行程',60),
 ('other','00000000-0000-4000-8000-000000000007','其他',70);

CREATE UNIQUE INDEX collection_categories_active_label ON collection_categories(lower(label)) WHERE archived_at IS NULL;
ALTER TABLE collections DROP CONSTRAINT collections_kind_check;
ALTER TABLE collections ALTER COLUMN kind TYPE varchar(64);
ALTER TABLE collections ADD CONSTRAINT collections_kind_fkey FOREIGN KEY (kind) REFERENCES collection_categories(code);
