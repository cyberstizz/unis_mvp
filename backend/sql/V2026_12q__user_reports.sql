-- V2026_12q__user_reports.sql
--
-- The reports queue (admin -> Moderation -> Reports).
--
--   user_reports   one row for each time a member reports another. It stays
--                  "open" until someone on staff marks it "handled".
--
-- Reports made before this went only to the audit log (moderation_actions).
-- The last statement copies those in as open reports.
--
-- Run once in the Supabase SQL editor before deploying the backend.
-- Safe to run twice.

CREATE TABLE IF NOT EXISTS user_reports (
    report_id        UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    reporter_id      UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    reported_user_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    reason           TEXT,
    status           TEXT NOT NULL DEFAULT 'open' CHECK (status IN ('open', 'handled')),
    note             TEXT,
    handled_by       UUID REFERENCES users(user_id) ON DELETE SET NULL,
    handled_at       TIMESTAMPTZ,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_user_reports_status ON user_reports (status, created_at DESC);

-- Only the backend reads this table, never the public Supabase API.
ALTER TABLE user_reports ENABLE ROW LEVEL SECURITY;

INSERT INTO user_reports (report_id, reporter_id, reported_user_id, reason, created_at)
SELECT ma.action_id, ma.performed_by, ma.target_id, ma.reason, ma.created_at
  FROM moderation_actions ma
  JOIN users u ON u.user_id = ma.target_id
 WHERE ma.action_type = 'message_report' AND ma.target_type = 'user'
ON CONFLICT (report_id) DO NOTHING;
