-- Grant app_runtime only the application operations required by the AI Studio design pipeline.
DO $$
DECLARE
    design_table TEXT;
BEGIN
    FOREACH design_table IN ARRAY ARRAY[
        'design_projects', 'design_project_inputs', 'design_reference_sets',
        'design_reference_set_versions', 'design_reference_image_versions', 'design_reference_set_views',
        'design_model_versions', 'design_reference_approvals', 'design_model_approvals',
        'design_pipeline_jobs', 'design_usage_budget_windows', 'design_usage_reservations'
    ] LOOP
        IF NOT EXISTS (
            SELECT 1
              FROM pg_catalog.pg_class c
              JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
             WHERE n.nspname = 'public' AND c.relname = design_table
               AND c.relkind = 'r' AND c.relowner = current_user::regrole
        ) THEN
            RAISE EXCEPTION 'V23 requires the migration identity to own public.%', design_table USING ERRCODE = '42501';
        END IF;
    END LOOP;
END;
$$;

REVOKE ALL PRIVILEGES ON TABLE
    public.design_projects,
    public.design_project_inputs,
    public.design_reference_sets,
    public.design_reference_set_versions,
    public.design_reference_image_versions,
    public.design_reference_set_views,
    public.design_model_versions,
    public.design_reference_approvals,
    public.design_model_approvals,
    public.design_pipeline_jobs,
    public.design_usage_budget_windows,
    public.design_usage_reservations
FROM app_runtime, PUBLIC;

-- Column ACLs are separate from table ACLs; clear legacy column grants on this exact table set too.
DO $$
DECLARE
    column_grant RECORD;
BEGIN
    FOR column_grant IN
        SELECT table_name, column_name
          FROM information_schema.columns
         WHERE table_schema = 'public'
           AND table_name IN (
                'design_projects', 'design_project_inputs', 'design_reference_sets',
                'design_reference_set_versions', 'design_reference_image_versions', 'design_reference_set_views',
                'design_model_versions', 'design_reference_approvals', 'design_model_approvals',
                'design_pipeline_jobs', 'design_usage_budget_windows', 'design_usage_reservations'
           )
    LOOP
        EXECUTE format('REVOKE ALL (%I) ON TABLE public.%I FROM app_runtime, PUBLIC',
            column_grant.column_name, column_grant.table_name);
    END LOOP;
END;
$$;

GRANT SELECT, INSERT ON TABLE
    public.design_projects,
    public.design_project_inputs,
    public.design_reference_sets,
    public.design_reference_set_versions,
    public.design_reference_image_versions,
    public.design_reference_set_views,
    public.design_model_versions,
    public.design_reference_approvals,
    public.design_model_approvals,
    public.design_pipeline_jobs,
    public.design_usage_budget_windows,
    public.design_usage_reservations
TO app_runtime;

-- Dynamic entity updates include only changed mutable fields; immutable columns remain denied.
GRANT UPDATE (status, updated_at, row_version)
    ON TABLE public.design_projects TO app_runtime;
GRANT UPDATE (status)
    ON TABLE public.design_reference_set_versions TO app_runtime;
GRANT UPDATE (status, artifact_key, mime_type, byte_size, sha256, provider_task_ref)
    ON TABLE public.design_model_versions TO app_runtime;
GRANT UPDATE (status, provider_task_ref, attempt_count, lease_until, next_attempt_at, safe_error_code, updated_at)
    ON TABLE public.design_pipeline_jobs TO app_runtime;
GRANT UPDATE (reserved_units, settled_units, updated_at)
    ON TABLE public.design_usage_budget_windows TO app_runtime;
GRANT UPDATE (settled_units, status, provider_usage_reference, settled_at)
    ON TABLE public.design_usage_reservations TO app_runtime;

DO $$
DECLARE
    design_table TEXT;
    expected_update RECORD;
BEGIN
    IF EXISTS (
        SELECT 1 FROM pg_catalog.pg_roles
         WHERE rolname = 'app_runtime'
           AND (rolsuper OR rolcreaterole OR rolcreatedb OR rolbypassrls)
    ) THEN
        RAISE EXCEPTION 'V23 requires app_runtime to remain a restricted non-owner role' USING ERRCODE = '42501';
    END IF;
    IF pg_catalog.has_schema_privilege('app_runtime', 'public', 'CREATE')
       OR pg_catalog.pg_has_role('app_runtime', current_user, 'MEMBER')
       OR pg_catalog.pg_has_role('app_runtime', 'admin3d_owner', 'MEMBER')
       OR pg_catalog.pg_has_role('app_runtime', 'admin3d_lock_owner', 'MEMBER')
       OR pg_catalog.pg_has_role('app_runtime', 'admin3d_command_owner', 'MEMBER')
       OR pg_catalog.pg_has_role('app_runtime', 'payos_trust_owner', 'MEMBER') THEN
        RAISE EXCEPTION 'V23 would widen app_runtime role or schema privileges' USING ERRCODE = '42501';
    END IF;
    IF EXISTS (
        SELECT 1 FROM pg_catalog.pg_auth_members
         WHERE member = 'app_runtime'::regrole
    ) THEN
        RAISE EXCEPTION 'V23 requires app_runtime to have no inherited role memberships' USING ERRCODE = '42501';
    END IF;

    FOREACH design_table IN ARRAY ARRAY[
        'design_projects', 'design_project_inputs', 'design_reference_sets',
        'design_reference_set_versions', 'design_reference_image_versions', 'design_reference_set_views',
        'design_model_versions', 'design_reference_approvals', 'design_model_approvals',
        'design_pipeline_jobs', 'design_usage_budget_windows', 'design_usage_reservations'
    ] LOOP
        IF NOT pg_catalog.has_table_privilege('app_runtime', 'public.' || design_table, 'SELECT')
           OR NOT pg_catalog.has_table_privilege('app_runtime', 'public.' || design_table, 'INSERT')
           OR pg_catalog.has_table_privilege('app_runtime', 'public.' || design_table, 'UPDATE')
           OR pg_catalog.has_table_privilege('app_runtime', 'public.' || design_table, 'DELETE')
           OR pg_catalog.has_table_privilege('app_runtime', 'public.' || design_table, 'TRUNCATE') THEN
            RAISE EXCEPTION 'V23 privilege contract failed for public.%', design_table USING ERRCODE = '42501';
        END IF;
    END LOOP;

    FOR expected_update IN
        SELECT * FROM (VALUES
            ('design_projects', 'status'), ('design_projects', 'updated_at'), ('design_projects', 'row_version'),
            ('design_reference_set_versions', 'status'),
            ('design_model_versions', 'status'), ('design_model_versions', 'artifact_key'),
            ('design_model_versions', 'mime_type'), ('design_model_versions', 'byte_size'),
            ('design_model_versions', 'sha256'), ('design_model_versions', 'provider_task_ref'),
            ('design_pipeline_jobs', 'status'), ('design_pipeline_jobs', 'provider_task_ref'),
            ('design_pipeline_jobs', 'attempt_count'), ('design_pipeline_jobs', 'lease_until'),
            ('design_pipeline_jobs', 'next_attempt_at'), ('design_pipeline_jobs', 'safe_error_code'),
            ('design_pipeline_jobs', 'updated_at'),
            ('design_usage_budget_windows', 'reserved_units'), ('design_usage_budget_windows', 'settled_units'),
            ('design_usage_budget_windows', 'updated_at'),
            ('design_usage_reservations', 'settled_units'), ('design_usage_reservations', 'status'),
            ('design_usage_reservations', 'provider_usage_reference'), ('design_usage_reservations', 'settled_at')
        ) AS allowed(table_name, column_name)
    LOOP
        IF NOT pg_catalog.has_column_privilege('app_runtime', 'public.' || expected_update.table_name,
                                                expected_update.column_name, 'UPDATE') THEN
            RAISE EXCEPTION 'V23 is missing UPDATE on public.%.%', expected_update.table_name,
                expected_update.column_name USING ERRCODE = '42501';
        END IF;
    END LOOP;

    IF EXISTS (
        SELECT 1
          FROM information_schema.role_table_grants
         WHERE table_schema = 'public'
           AND table_name IN (
                'design_projects', 'design_project_inputs', 'design_reference_sets',
                'design_reference_set_versions', 'design_reference_image_versions', 'design_reference_set_views',
                'design_model_versions', 'design_reference_approvals', 'design_model_approvals',
                'design_pipeline_jobs', 'design_usage_budget_windows', 'design_usage_reservations'
           )
           AND grantee = 'PUBLIC'
    ) THEN
        RAISE EXCEPTION 'V23 must not grant design-table privileges to PUBLIC' USING ERRCODE = '42501';
    END IF;
    IF EXISTS (
        SELECT 1
          FROM information_schema.column_privileges
         WHERE table_schema = 'public'
           AND table_name IN (
                'design_projects', 'design_project_inputs', 'design_reference_sets',
                'design_reference_set_versions', 'design_reference_image_versions', 'design_reference_set_views',
                'design_model_versions', 'design_reference_approvals', 'design_model_approvals',
                'design_pipeline_jobs', 'design_usage_budget_windows', 'design_usage_reservations'
           )
           AND grantee = 'PUBLIC'
    ) THEN
        RAISE EXCEPTION 'V23 must not grant design-column privileges to PUBLIC' USING ERRCODE = '42501';
    END IF;

    IF pg_catalog.has_table_privilege('app_runtime', 'public.users', 'INSERT')
       OR pg_catalog.has_column_privilege('app_runtime', 'public.users', 'role', 'INSERT')
       OR pg_catalog.has_table_privilege('app_runtime', 'public.payos_payment_links', 'SELECT') THEN
        RAISE EXCEPTION 'V23 would violate existing V20/V22 restricted runtime boundaries' USING ERRCODE = '42501';
    END IF;
END;
$$;
