-- 撤销反馈软删列，并恢复 usage_id 全表唯一约束。
-- 先去掉已删除行，避免同一 usage_id 多行导致恢复唯一约束失败。
BEGIN;

DELETE FROM racing_experiment_result_feedback
WHERE deleted_at IS NOT NULL;

DROP INDEX IF EXISTS racing_experiment_result_feedback_alive;

ALTER TABLE racing_experiment_result_feedback
    DROP COLUMN deleted_at,
    DROP COLUMN deleted_by;

ALTER TABLE racing_experiment_result_feedback
    ADD CONSTRAINT racing_experiment_result_feedback_usage_id_key UNIQUE (usage_id);

COMMIT;
