-- V52 is already present in isolated test databases. Keep its checksum stable.
-- The reference version must change when the source day or any observed row changes.
CREATE OR REPLACE VIEW manictime_app_days AS
SELECT o.activity_date::text||':'||o.common_id::text AS id,
       o.activity_date,
       o.common_id,
       (array_agg(o.application ORDER BY o.hour_local DESC,o.report_id DESC,o.application))[1] AS title,
       sum(o.seconds)::bigint AS seconds,
       d.total_seconds AS total_day_seconds,
       d.source_version,
       md5(d.source_id||':'||d.source_version||':'||d.digest||':'||d.total_seconds::text||':'||
           string_agg(row_to_json(o)::text,'|' ORDER BY o.hour_local,o.report_id,o.application)) AS version,
       'ManicTime前台观测；不是注意力、人工活动或游戏时长。'::text AS body,
       d.source_id
FROM manictime_observations o
JOIN manictime_days d USING(activity_date)
GROUP BY o.activity_date,o.common_id,d.source_id,d.source_version,d.digest,d.total_seconds;
