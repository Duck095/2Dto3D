-- Extend the existing versioned design pipeline for non-generation Meshy operations.
-- Adds durable post-processing lineage and operational eligibility evidence.
ALTER TABLE public.design_pipeline_jobs
    DROP CONSTRAINT ck_design_job_target,
    DROP CONSTRAINT design_pipeline_jobs_stage_check,
    ADD COLUMN source_model_version_id UUID,
    ADD COLUMN source_artifact_sha256 CHAR(64),
    ADD COLUMN operation_instructions TEXT,
    ADD COLUMN operation_options_json TEXT,
    ADD COLUMN operation_style_image_artifact_key VARCHAR(512),
    ADD COLUMN operation_style_image_mime_type VARCHAR(64),
    ADD COLUMN provider_credit_cost BIGINT NOT NULL DEFAULT 0 CHECK (provider_credit_cost >= 0),
    ADD COLUMN provider_credits_consumed BIGINT CHECK (provider_credits_consumed IS NULL OR provider_credits_consumed >= 0),
    ADD CONSTRAINT ck_design_job_stage CHECK (stage IN (
        'REFERENCE_IMAGE', 'MODEL_MESH', 'ANALYZE_PRINTABILITY', 'RETEXTURE', 'SPLIT', 'REPAIR'
    )),
    ADD CONSTRAINT ck_design_job_target CHECK (
        (stage = 'REFERENCE_IMAGE' AND model_version_id IS NULL AND source_model_version_id IS NULL)
        OR (stage = 'MODEL_MESH' AND model_version_id IS NOT NULL AND source_model_version_id IS NULL)
        OR (stage = 'ANALYZE_PRINTABILITY' AND model_version_id IS NOT NULL
            AND source_model_version_id = model_version_id AND provider_credit_cost = 0)
        OR (stage IN ('RETEXTURE', 'SPLIT', 'REPAIR') AND model_version_id IS NOT NULL
            AND source_model_version_id IS NOT NULL AND source_model_version_id <> model_version_id
            AND provider_credit_cost = 10)
    ),
    ADD CONSTRAINT ck_design_job_source_artifact_hash CHECK (
        (stage IN ('ANALYZE_PRINTABILITY', 'RETEXTURE', 'SPLIT', 'REPAIR')
            AND source_artifact_sha256 IS NOT NULL AND source_artifact_sha256 ~ '^[0-9a-f]{64}$')
        OR (stage IN ('REFERENCE_IMAGE', 'MODEL_MESH') AND source_artifact_sha256 IS NULL)
    ),
    ADD CONSTRAINT fk_design_job_source_model
        FOREIGN KEY (source_model_version_id, project_id, owner_user_id)
        REFERENCES public.design_model_versions (model_version_id, project_id, owner_user_id) ON DELETE RESTRICT;

ALTER TABLE public.design_model_versions
    ADD COLUMN operation_type VARCHAR(24) NOT NULL DEFAULT 'MODEL_MESH'
        CHECK (operation_type IN ('MODEL_MESH', 'RETEXTURE', 'SPLIT', 'REPAIR')),
    ADD COLUMN provider_model VARCHAR(32),
    ADD COLUMN provider_task_expires_at TIMESTAMPTZ,
    ADD COLUMN face_count BIGINT CHECK (face_count IS NULL OR face_count >= 0),
    ADD COLUMN split_part_count INTEGER CHECK (split_part_count IS NULL OR split_part_count >= 0),
    ADD COLUMN printability_state VARCHAR(24)
        CHECK (printability_state IS NULL OR printability_state IN ('CHECKING', 'PASS', 'NEEDS_FIX', 'FAIL', 'UNAVAILABLE')),
    ADD COLUMN printability_result JSONB,
    ADD COLUMN printability_artifact_sha256 CHAR(64)
        CHECK (printability_artifact_sha256 IS NULL OR printability_artifact_sha256 ~ '^[0-9a-f]{64}$'),
    ADD COLUMN printability_task_ref VARCHAR(256),
    ADD COLUMN printability_error_code VARCHAR(64),
    ADD CONSTRAINT ck_design_model_printability_evidence CHECK (
        printability_result IS NULL OR printability_artifact_sha256 IS NOT NULL
    );

ALTER TABLE public.design_projects
    ADD COLUMN final_model_version_id UUID,
    ADD COLUMN final_design_finalized_at TIMESTAMPTZ,
    ADD COLUMN final_design_idempotency_key VARCHAR(128),
    ADD COLUMN final_design_request_fingerprint CHAR(64)
        CHECK (final_design_request_fingerprint IS NULL OR final_design_request_fingerprint ~ '^[0-9a-f]{64}$'),
    ADD CONSTRAINT fk_design_project_final_model
        FOREIGN KEY (final_model_version_id, project_id, owner_user_id)
        REFERENCES public.design_model_versions (model_version_id, project_id, owner_user_id) ON DELETE RESTRICT,
    ADD CONSTRAINT ck_design_project_finalization CHECK (
        (final_model_version_id IS NULL AND final_design_finalized_at IS NULL
            AND final_design_idempotency_key IS NULL AND final_design_request_fingerprint IS NULL)
        OR (final_model_version_id IS NOT NULL AND final_design_finalized_at IS NOT NULL
            AND final_design_idempotency_key IS NOT NULL AND final_design_request_fingerprint IS NOT NULL)
    );

CREATE INDEX ix_design_pipeline_operation_admin
    ON public.design_pipeline_jobs (stage, status, created_at DESC)
    WHERE stage IN ('ANALYZE_PRINTABILITY', 'RETEXTURE', 'SPLIT', 'REPAIR');

