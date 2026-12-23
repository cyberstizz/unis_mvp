ALTER TABLE awards ALTER COLUMN genre_id DROP NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS ux_awards_one_overall_winner_per_slot
    ON awards (target_type, jurisdiction_id, interval_id, award_date)
    WHERE genre_id IS NULL;

UPDATE jurisdictions
SET voting_enabled = TRUE
WHERE parent_jurisdiction_id IS NULL
  AND name = 'Unis'
  AND voting_enabled = FALSE;

SELECT name, voting_enabled
FROM jurisdictions
WHERE voting_enabled = TRUE
ORDER BY depth NULLS FIRST, name;
