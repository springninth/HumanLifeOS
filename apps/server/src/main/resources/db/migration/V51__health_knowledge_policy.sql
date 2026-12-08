CREATE TABLE health_knowledge_policy (
  id uuid PRIMARY KEY CHECK (id = '00000000-0000-0000-0000-000000000051'::uuid),
  enabled boolean NOT NULL DEFAULT false,
  allow_sleep boolean NOT NULL DEFAULT true,
  allow_heart_rate boolean NOT NULL DEFAULT true,
  allow_activity boolean NOT NULL DEFAULT true,
  revision bigint NOT NULL DEFAULT 1,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO health_knowledge_policy(id) VALUES ('00000000-0000-0000-0000-000000000051');

CREATE VIEW health_knowledge_days AS
SELECT o.observed_date,
       o.observed_date::text AS id,
       '健康设备日摘要'::text AS title,
       concat_ws(' ',
         CASE WHEN bool_or(o.metric='sleep') THEN '睡眠' END,
         CASE WHEN bool_or(o.metric='heart_rate') THEN '心率' END,
         CASE WHEN bool_or(o.metric='daily_activity') THEN '活动 步数' END
       ) AS body,
       md5(p.allow_sleep::text||':'||p.allow_heart_rate::text||':'||p.allow_activity::text||':'||
           string_agg(o.id::text||':'||o.metric||':'||o.revision::text||':'||o.source_hash,
                     '|' ORDER BY o.id::text)) AS version
FROM health_observations o
CROSS JOIN health_knowledge_policy p
WHERE p.enabled AND (
  (o.metric='sleep' AND p.allow_sleep) OR
  (o.metric='heart_rate' AND p.allow_heart_rate) OR
  (o.metric='daily_activity' AND p.allow_activity)
)
GROUP BY o.observed_date,p.allow_sleep,p.allow_heart_rate,p.allow_activity;
