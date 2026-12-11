-- 恢复 racing_model_input 表结构；已删除的 MODEL_INPUT 引用行无法从本脚本还原。
BEGIN;

CREATE TABLE racing_model_input (
    record_id UUID PRIMARY KEY,
    service_principal TEXT NOT NULL,
    environment TEXT NOT NULL,
    scope_instance_id TEXT NOT NULL,
    owner_namespace TEXT NOT NULL,
    owner_kind TEXT NOT NULL,
    owner_scope_instance_id TEXT NOT NULL,
    root_id TEXT NOT NULL,
    current_run_id TEXT NOT NULL,
    logical_call_id UUID NOT NULL,
    attempt_id UUID NOT NULL,
    endpoint_name TEXT NOT NULL,
    -- TEXT保留实际发送正文的原始字节表示。
    body_json TEXT NOT NULL,
    utf8_length BIGINT NOT NULL CHECK (utf8_length >= 0),
    body_sha256 TEXT NOT NULL CHECK (body_sha256 ~ '^[0-9a-f]{64}$'),
    context_json JSONB NOT NULL CHECK (jsonb_typeof(context_json) = 'object'),
    sources_json JSONB NOT NULL CHECK (jsonb_typeof(sources_json) = 'array'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (utf8_length = octet_length(convert_to(body_json, 'UTF8'))),
    UNIQUE (service_principal, attempt_id)
);

CREATE INDEX racing_model_input_root ON racing_model_input
    (environment, scope_instance_id, owner_namespace, owner_kind,
     owner_scope_instance_id, root_id, created_at);
CREATE INDEX racing_model_input_logical_call ON racing_model_input
    (service_principal, logical_call_id, created_at);

COMMIT;
