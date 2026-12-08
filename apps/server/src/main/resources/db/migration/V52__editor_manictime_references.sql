ALTER TABLE editor_record_links DROP CONSTRAINT editor_record_links_target_type_check;
ALTER TABLE editor_record_links ADD CONSTRAINT editor_record_links_target_type_check
 CHECK(target_type IN ('finance_manual_record','finance_ledger_event','collection','project','task','steam','manictime_app'));

CREATE VIEW manictime_app_days AS
SELECT o.activity_date::text||':'||o.common_id::text AS id,
       o.activity_date,
       o.common_id,
       (array_agg(o.application ORDER BY o.hour_local DESC,o.report_id DESC,o.application))[1] AS title,
       sum(o.seconds)::bigint AS seconds,
       d.total_seconds AS total_day_seconds,
       d.source_version,
       md5(d.digest||':'||o.common_id::text||':'||sum(o.seconds)::text||':'||
           string_agg(o.application,'|' ORDER BY o.hour_local,o.report_id,o.application)) AS version,
       'ManicTime前台观测；不是注意力、人工活动或游戏时长。'::text AS body
FROM manictime_observations o
JOIN manictime_days d USING(activity_date)
GROUP BY o.activity_date,o.common_id,d.total_seconds,d.source_version,d.digest;
