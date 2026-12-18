CREATE TABLE IF NOT EXISTS app.gateway_routing_policy (
    id text PRIMARY KEY,
    data jsonb NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE app.traces ADD COLUMN IF NOT EXISTS traffic_plane TEXT;
ALTER TABLE app.traces ADD COLUMN IF NOT EXISTS routing_pool TEXT;
ALTER TABLE app.traces ADD COLUMN IF NOT EXISTS requested_pool TEXT;
ALTER TABLE app.traces ADD COLUMN IF NOT EXISTS cross_pool_fallback BOOLEAN;
ALTER TABLE app.traces ADD COLUMN IF NOT EXISTS fallback_reason TEXT;

ALTER TABLE app.spans ADD COLUMN IF NOT EXISTS traffic_plane TEXT;
ALTER TABLE app.spans ADD COLUMN IF NOT EXISTS routing_pool TEXT;
ALTER TABLE app.spans ADD COLUMN IF NOT EXISTS requested_pool TEXT;
ALTER TABLE app.spans ADD COLUMN IF NOT EXISTS cross_pool_fallback BOOLEAN;
ALTER TABLE app.spans ADD COLUMN IF NOT EXISTS fallback_reason TEXT;

CREATE INDEX IF NOT EXISTS traces_plane_pool_started_idx
    ON app.traces (traffic_plane, routing_pool, started_at DESC);

CREATE INDEX IF NOT EXISTS traces_cross_pool_started_idx
    ON app.traces (started_at DESC)
    WHERE cross_pool_fallback = true;
