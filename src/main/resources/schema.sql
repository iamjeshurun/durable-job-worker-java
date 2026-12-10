CREATE TABLE IF NOT EXISTS jobs(
 id uuid PRIMARY KEY, operation_id uuid UNIQUE NOT NULL, payload jsonb NOT NULL,
 state text NOT NULL DEFAULT 'queued', lease_owner text, lease_expires_at timestamptz,
 fence bigint NOT NULL DEFAULT 0, attempts integer NOT NULL DEFAULT 0, result jsonb
);
CREATE INDEX IF NOT EXISTS jobs_claim ON jobs(state,lease_expires_at,id);
ALTER TABLE jobs ADD COLUMN IF NOT EXISTS updated_at timestamptz NOT NULL DEFAULT now();
