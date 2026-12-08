-- External ManicTime foreground application observations, grouped by local day.
-- These rows are source snapshots, not human attention or diary evidence.
CREATE TABLE manictime_days (
    activity_date date PRIMARY KEY,
    source_id varchar(100) NOT NULL,
    source_version varchar(100) NOT NULL,
    digest char(64) NOT NULL,
    total_seconds integer NOT NULL CHECK (total_seconds BETWEEN 0 AND 86400),
    imported_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE manictime_observations (
    activity_date date NOT NULL REFERENCES manictime_days(activity_date) ON DELETE CASCADE,
    report_id integer NOT NULL,
    hour_local timestamp without time zone NOT NULL,
    common_id integer NOT NULL,
    application varchar(200) NOT NULL CHECK (length(btrim(application)) > 0),
    seconds integer NOT NULL CHECK (seconds BETWEEN 0 AND 3600),
    PRIMARY KEY (activity_date, report_id, hour_local, common_id),
    CHECK (hour_local::date = activity_date),
    CHECK (date_trunc('hour', hour_local) = hour_local)
);

CREATE INDEX manictime_observations_day_hour_idx ON manictime_observations(activity_date, hour_local);
