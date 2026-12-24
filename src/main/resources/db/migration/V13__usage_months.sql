-- Each user's use per finished month (UTC), summed by the console from radiusward's sessions in the background, so the
-- Usage page reads a month as one row per user instead of every session that started in it. The sink keeps no such
-- sums: keeping them as it writes cost it a third of its write rate (radiusward's schema version 13).
CREATE TABLE usage_month (
    month           date NOT NULL, -- its first day
    virtual_server  text NOT NULL,
    user_name       text NOT NULL,
    sessions        bigint NOT NULL,
    seconds         bigint NOT NULL,
    output_octets   bigint NOT NULL,
    input_octets    bigint NOT NULL,
    PRIMARY KEY (month, virtual_server, user_name)
);

-- Which months are summed, and when: a month is read from usage_month only once it is listed here.
CREATE TABLE usage_month_summed (
    month      date PRIMARY KEY,
    summed_at  timestamptz NOT NULL,
    users      integer NOT NULL
);
