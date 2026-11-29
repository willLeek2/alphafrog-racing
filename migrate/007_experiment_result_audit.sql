-- 反馈改为软删除：去掉 usage_id 全表唯一约束，增加删除时间与操作者，未删除行保持唯一。
ALTER TABLE racing_experiment_result_feedback
    DROP CONSTRAINT racing_experiment_result_feedback_usage_id_key;

ALTER TABLE racing_experiment_result_feedback
    ADD COLUMN deleted_at TIMESTAMPTZ,
    ADD COLUMN deleted_by TEXT;

CREATE UNIQUE INDEX racing_experiment_result_feedback_alive
    ON racing_experiment_result_feedback (usage_id)
    WHERE deleted_at IS NULL;
