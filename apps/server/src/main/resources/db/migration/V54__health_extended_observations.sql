ALTER TABLE health_observations DROP CONSTRAINT health_observations_metric_check;
ALTER TABLE health_observations ADD CONSTRAINT health_observations_metric_check
  CHECK (metric IN ('sleep','heart_rate','daily_activity','spo2','stress','workouts'));

ALTER TABLE health_knowledge_policy
  ADD COLUMN allow_spo2 boolean NOT NULL DEFAULT false,
  ADD COLUMN allow_stress boolean NOT NULL DEFAULT false,
  ADD COLUMN allow_workouts boolean NOT NULL DEFAULT false;

CREATE OR REPLACE VIEW health_knowledge_days AS
SELECT o.observed_date,
       o.observed_date::text AS id,
       '健康设备日摘要'::text AS title,
       concat_ws(' ',
         CASE WHEN bool_or(o.metric='sleep') THEN '睡眠' END,
         CASE WHEN bool_or(o.metric='heart_rate') THEN '心率' END,
         CASE WHEN bool_or(o.metric='daily_activity') THEN '活动 步数' END,
         CASE WHEN bool_or(o.metric='spo2') THEN '血氧观测' END,
         CASE WHEN bool_or(o.metric='stress') THEN '压力分数观测' END,
         CASE WHEN bool_or(o.metric='workouts') THEN '专项运动记录' END
       ) AS body,
       md5(p.allow_sleep::text||':'||p.allow_heart_rate::text||':'||p.allow_activity::text||':'||
           p.allow_spo2::text||':'||p.allow_stress::text||':'||p.allow_workouts::text||':'||
           string_agg(o.id::text||':'||o.metric||':'||o.revision::text||':'||o.source_hash,
                     '|' ORDER BY o.id::text)) AS version
FROM health_observations o
CROSS JOIN health_knowledge_policy p
WHERE p.enabled AND (
  (o.metric='sleep' AND p.allow_sleep) OR
  (o.metric='heart_rate' AND p.allow_heart_rate) OR
  (o.metric='daily_activity' AND p.allow_activity) OR
  (o.metric='spo2' AND p.allow_spo2) OR
  (o.metric='stress' AND p.allow_stress) OR
  (o.metric='workouts' AND p.allow_workouts)
)
GROUP BY o.observed_date,p.allow_sleep,p.allow_heart_rate,p.allow_activity,
         p.allow_spo2,p.allow_stress,p.allow_workouts;
