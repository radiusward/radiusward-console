-- Active sessions' bulk actions: one row per run, its counts updated as it goes (notes/server-plan.md, C3)
CREATE TABLE bulk_coa_run (
    id           text PRIMARY KEY,
    actor        text NOT NULL,
    kind         text NOT NULL,        -- disconnect | change
    attributes   text,                 -- what a change sends
    filter       text NOT NULL,        -- the filter, in words
    virtual_server text,
    total        integer NOT NULL,
    sent         integer NOT NULL DEFAULT 0,
    ack          integer NOT NULL DEFAULT 0,
    nak          integer NOT NULL DEFAULT 0,
    no_answer    integer NOT NULL DEFAULT 0,
    gone         integer NOT NULL DEFAULT 0,
    state        text NOT NULL,        -- running | done | stopped
    started_at   timestamptz NOT NULL,
    updated_at   timestamptz NOT NULL,
    finished_at  timestamptz,
    note         text                  -- why it stopped early, when the servers refused it
);
CREATE INDEX bulk_coa_run_started ON bulk_coa_run (started_at DESC);
