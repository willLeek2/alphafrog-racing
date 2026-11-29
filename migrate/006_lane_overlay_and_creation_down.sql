DROP TABLE IF EXISTS racing_lane_creation_audit;
DROP TABLE IF EXISTS racing_prompt_lane_overlay;

ALTER TABLE racing_experiment
    DROP CONSTRAINT IF EXISTS racing_experiment_lane_creation_fk;
ALTER TABLE racing_experiment
    DROP CONSTRAINT IF EXISTS racing_experiment_lane_identity_chk;
ALTER TABLE racing_experiment
    DROP COLUMN IF EXISTS caller_creation_id;
ALTER TABLE racing_experiment
    DROP COLUMN IF EXISTS lane_name;

DROP TABLE IF EXISTS racing_lane_creation;
