CREATE TABLE racing_lane_creation (
    environment TEXT NOT NULL,
    lane_name TEXT NOT NULL,
    creation_id TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'CLOSED')),
    opened_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    closed_at TIMESTAMPTZ,
    PRIMARY KEY (environment, creation_id)
);

CREATE TABLE racing_prompt_lane_overlay (
    environment TEXT NOT NULL,
    lane_name TEXT NOT NULL,
    creation_id TEXT NOT NULL,
    business_key TEXT NOT NULL,
    revision BIGINT NOT NULL CHECK (revision > 0),
    set_environment TEXT NOT NULL,
    set_scope_instance_id TEXT NOT NULL,
    set_id UUID NOT NULL,
    set_version BIGINT NOT NULL CHECK (set_version > 0),
    lane_experiment_id TEXT,
    modified_by TEXT NOT NULL,
    modified_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (environment, lane_name, creation_id, business_key),
    FOREIGN KEY (environment, creation_id)
        REFERENCES racing_lane_creation (environment, creation_id),
    FOREIGN KEY (set_environment, set_scope_instance_id, set_id, set_version)
        REFERENCES racing_prompt_set_version (environment, scope_instance_id, set_id, version)
);

CREATE TABLE racing_lane_creation_audit (
    audit_id UUID PRIMARY KEY,
    environment TEXT NOT NULL,
    creation_id TEXT NOT NULL,
    action TEXT NOT NULL,
    actor TEXT NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    detail_json JSONB,
    FOREIGN KEY (environment, creation_id)
        REFERENCES racing_lane_creation (environment, creation_id)
);

ALTER TABLE racing_experiment
    ADD COLUMN lane_name TEXT,
    ADD COLUMN caller_creation_id TEXT;

ALTER TABLE racing_experiment
    ADD CONSTRAINT racing_experiment_lane_identity_chk
    CHECK (
        (caller_creation_id IS NULL AND lane_name IS NULL)
        OR (caller_creation_id IS NOT NULL AND lane_name IS NOT NULL)
    );

ALTER TABLE racing_experiment
    ADD CONSTRAINT racing_experiment_lane_creation_fk
    FOREIGN KEY (environment, caller_creation_id)
        REFERENCES racing_lane_creation (environment, creation_id);
