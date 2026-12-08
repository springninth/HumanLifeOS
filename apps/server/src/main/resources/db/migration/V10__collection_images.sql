CREATE TABLE collection_images (
 id uuid PRIMARY KEY,
 collection_id uuid NOT NULL REFERENCES collections(id),
 filename varchar(255) NOT NULL,
 content_type varchar(30) NOT NULL,
 content bytea NOT NULL,
 bytes bigint NOT NULL CHECK (bytes > 0 AND bytes <= 12582912),
 sha256 char(64) NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now(),
 deleted_at timestamptz
);
CREATE UNIQUE INDEX collection_images_active_content ON collection_images(collection_id,sha256) WHERE deleted_at IS NULL;
CREATE INDEX collection_images_active_list ON collection_images(collection_id,created_at,id) WHERE deleted_at IS NULL;
