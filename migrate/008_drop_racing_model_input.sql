-- 删除模型输入表，并清理 owner_type 为 MODEL_INPUT 的提示引用行。
BEGIN;

DROP TABLE racing_model_input;

DELETE FROM racing_prompt_reference WHERE owner_type = 'MODEL_INPUT';

COMMIT;
