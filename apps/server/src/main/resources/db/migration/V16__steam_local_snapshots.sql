-- Local Steam metadata snapshots. One selected local profile per snapshot.
-- Cumulative playtime is not a daily gaming session.
CREATE TABLE steam_local_snapshots (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_name varchar(40) NOT NULL CHECK (account_name IN ('zijiang666','bigorange')),
    profile_key char(64) NOT NULL,
    content_digest char(64) NOT NULL,
    observed_at timestamptz NOT NULL,
    imported_at timestamptz NOT NULL DEFAULT now(),
    game_count integer NOT NULL CHECK (game_count >= 0),
    installed_count integer NOT NULL CHECK (installed_count >= 0),
    playtime_known_count integer NOT NULL CHECK (playtime_known_count >= 0),
    source_kind varchar(40) NOT NULL DEFAULT 'steam_local'
);

CREATE TABLE steam_local_games (
    snapshot_id bigint NOT NULL REFERENCES steam_local_snapshots(id) ON DELETE CASCADE,
    appid integer NOT NULL CHECK (appid > 0),
    name varchar(500) NOT NULL,
    installed boolean NOT NULL,
    playtime_forever_minutes bigint CHECK (playtime_forever_minutes >= 0),
    last_played_at timestamptz,
    PRIMARY KEY (snapshot_id, appid)
);

CREATE INDEX steam_local_snapshots_latest_idx ON steam_local_snapshots(id DESC);
