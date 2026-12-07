-- V2026_12g: the "Unis is open" email (LaunchEmailScheduler).
-- Run once in Supabase → SQL Editor, BEFORE turning the email on.

-- When this member was sent the launch email (NULL = not yet). Each member
-- gets it once.
ALTER TABLE users ADD COLUMN IF NOT EXISTS launch_email_sent_at TIMESTAMPTZ;
