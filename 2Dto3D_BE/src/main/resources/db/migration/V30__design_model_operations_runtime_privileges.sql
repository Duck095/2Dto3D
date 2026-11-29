-- V29 model operations update narrowly scoped result, metadata, accounting, and finalization fields.
-- Keep identity, ownership, source lineage, and operation input fields immutable to app_runtime.
GRANT UPDATE (
    provider_model,
    provider_task_expires_at,
    face_count,
    split_part_count,
    printability_state,
    printability_result,
    printability_artifact_sha256,
    printability_task_ref,
    printability_error_code
)
ON TABLE public.design_model_versions TO app_runtime;

GRANT UPDATE (provider_credits_consumed)
ON TABLE public.design_pipeline_jobs TO app_runtime;

GRANT UPDATE (
    final_model_version_id,
    final_design_finalized_at,
    final_design_idempotency_key,
    final_design_request_fingerprint
)
ON TABLE public.design_projects TO app_runtime;

DO $$
DECLARE
    required_privilege RECORD;
BEGIN
    FOR required_privilege IN
        SELECT * FROM (VALUES
            ('design_model_versions', 'provider_model'),
            ('design_model_versions', 'provider_task_expires_at'),
            ('design_model_versions', 'face_count'),
            ('design_model_versions', 'split_part_count'),
            ('design_model_versions', 'printability_state'),
            ('design_model_versions', 'printability_result'),
            ('design_model_versions', 'printability_artifact_sha256'),
            ('design_model_versions', 'printability_task_ref'),
            ('design_model_versions', 'printability_error_code'),
            ('design_pipeline_jobs', 'provider_credits_consumed'),
            ('design_projects', 'final_model_version_id'),
            ('design_projects', 'final_design_finalized_at'),
            ('design_projects', 'final_design_idempotency_key'),
            ('design_projects', 'final_design_request_fingerprint')
        ) AS expected(table_name, column_name)
    LOOP
        IF NOT has_column_privilege(
                'app_runtime',
                format('public.%I', required_privilege.table_name),
                required_privilege.column_name,
                'UPDATE') THEN
            RAISE EXCEPTION 'V30 failed to grant required app_runtime column update: %.%',
                required_privilege.table_name, required_privilege.column_name
                USING ERRCODE = '42501';
        END IF;
    END LOOP;

    IF EXISTS (
        SELECT 1
        FROM (VALUES ('design_model_versions'), ('design_pipeline_jobs'), ('design_projects')) AS target(table_name)
        WHERE has_table_privilege('app_runtime', format('public.%I', target.table_name), 'UPDATE')
           OR has_table_privilege('app_runtime', format('public.%I', target.table_name), 'DELETE')
           OR has_table_privilege('app_runtime', format('public.%I', target.table_name), 'TRUNCATE')
    ) THEN
        RAISE EXCEPTION 'V30 would widen app_runtime table-level privileges' USING ERRCODE = '42501';
    END IF;

    IF has_schema_privilege('app_runtime', 'public', 'CREATE')
       OR pg_has_role('app_runtime', 'admin3d_owner', 'MEMBER')
       OR EXISTS (SELECT 1 FROM pg_auth_members WHERE member = 'app_runtime'::regrole) THEN
        RAISE EXCEPTION 'V30 would widen app_runtime schema or role privileges' USING ERRCODE = '42501';
    END IF;
END $$;
