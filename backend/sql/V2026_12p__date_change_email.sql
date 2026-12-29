-- One email saying the January 1 opening has moved (DateChangeEmailScheduler).
-- Marks who has had it, so nobody gets it twice. Safe to run more than once.
ALTER TABLE users ADD COLUMN IF NOT EXISTS date_email_sent_at TIMESTAMPTZ;
