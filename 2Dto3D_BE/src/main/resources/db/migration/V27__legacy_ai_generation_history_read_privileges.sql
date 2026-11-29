-- Legacy history uses narrow scalar projections; the job entity contains provider and user data.
DO $$
DECLARE
    column_name text;
BEGIN
    IF (SELECT relowner FROM pg_class WHERE oid = 'public.ai_generation_jobs'::regclass)
            = 'app_runtime'::regrole THEN
        RAISE EXCEPTION 'app_runtime must not own ai_generation_jobs';
    END IF;
    IF EXISTS (SELECT 1 FROM pg_auth_members WHERE member = 'app_runtime'::regrole) THEN
        RAISE EXCEPTION 'app_runtime must not inherit privileges through role membership';
    END IF;

    REVOKE ALL PRIVILEGES ON TABLE public.ai_generation_jobs FROM app_runtime, PUBLIC;
    FOR column_name IN
        SELECT attname
          FROM pg_attribute
         WHERE attrelid = 'public.ai_generation_jobs'::regclass
           AND attnum > 0 AND NOT attisdropped
    LOOP
        EXECUTE format('REVOKE ALL (%I) ON TABLE public.ai_generation_jobs FROM app_runtime, PUBLIC', column_name);
    END LOOP;
    REVOKE ALL PRIVILEGES ON TABLE public.ai_generation_sessions FROM app_runtime, PUBLIC;
    FOR column_name IN
        SELECT attname
          FROM pg_attribute
         WHERE attrelid = 'public.ai_generation_sessions'::regclass
           AND attnum > 0 AND NOT attisdropped
    LOOP
        EXECUTE format('REVOKE ALL (%I) ON TABLE public.ai_generation_sessions FROM app_runtime, PUBLIC', column_name);
    END LOOP;
END $$;

GRANT SELECT (generation_job_id, user_id, status, created_at, updated_at, finished_at,
              error_code, error_message, result_model_id, retry_of, result_artifact_key)
ON TABLE public.ai_generation_jobs TO app_runtime;

DO $$
BEGIN
    IF has_table_privilege('app_runtime', 'public.ai_generation_jobs', 'SELECT')
       OR has_table_privilege('app_runtime', 'public.ai_generation_jobs', 'INSERT')
       OR has_table_privilege('app_runtime', 'public.ai_generation_jobs', 'UPDATE')
       OR has_table_privilege('app_runtime', 'public.ai_generation_jobs', 'DELETE')
       OR has_table_privilege('app_runtime', 'public.ai_generation_jobs', 'TRUNCATE') THEN
        RAISE EXCEPTION 'app_runtime must not have table-level or write privileges on ai_generation_jobs';
    END IF;
    IF NOT has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'generation_job_id', 'SELECT')
       OR NOT has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'user_id', 'SELECT')
       OR NOT has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'status', 'SELECT')
       OR NOT has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'created_at', 'SELECT')
       OR NOT has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'updated_at', 'SELECT')
       OR NOT has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'finished_at', 'SELECT')
       OR NOT has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'error_code', 'SELECT')
       OR NOT has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'error_message', 'SELECT')
       OR NOT has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'result_model_id', 'SELECT')
       OR NOT has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'retry_of', 'SELECT')
       OR NOT has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'result_artifact_key', 'SELECT') THEN
        RAISE EXCEPTION 'required ai_generation_jobs projection column grant is missing';
    END IF;
    IF has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'prompt', 'SELECT')
       OR has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'request_hash', 'SELECT')
       OR has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'idempotency_key', 'SELECT')
       OR has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'provider_reference', 'SELECT')
       OR has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'input_artifact_key', 'SELECT')
       OR has_column_privilege('app_runtime', 'public.ai_generation_jobs', 'processing_lease_owner', 'SELECT') THEN
        RAISE EXCEPTION 'protected ai_generation_jobs columns must remain unreadable';
    END IF;
    IF has_table_privilege('app_runtime', 'public.ai_generation_sessions', 'SELECT')
       OR has_table_privilege('app_runtime', 'public.ai_generation_sessions', 'INSERT')
       OR has_table_privilege('app_runtime', 'public.ai_generation_sessions', 'UPDATE')
       OR has_table_privilege('app_runtime', 'public.ai_generation_sessions', 'DELETE')
       OR has_table_privilege('app_runtime', 'public.ai_generation_sessions', 'TRUNCATE') THEN
        RAISE EXCEPTION 'app_runtime must not have ai_generation_sessions privileges';
    END IF;
    IF EXISTS (
        SELECT 1
          FROM pg_attribute
         WHERE attrelid = 'public.ai_generation_sessions'::regclass
           AND attnum > 0 AND NOT attisdropped
           AND (has_column_privilege('app_runtime', 'public.ai_generation_sessions', attname, 'SELECT')
             OR has_column_privilege('app_runtime', 'public.ai_generation_sessions', attname, 'INSERT')
             OR has_column_privilege('app_runtime', 'public.ai_generation_sessions', attname, 'UPDATE'))
    ) THEN
        RAISE EXCEPTION 'app_runtime must not have ai_generation_sessions column privileges';
    END IF;
    IF EXISTS (
        SELECT 1 FROM information_schema.column_privileges
         WHERE table_schema = 'public' AND table_name = 'ai_generation_sessions' AND grantee = 'PUBLIC'
    ) OR EXISTS (
        SELECT 1 FROM information_schema.role_table_grants
         WHERE table_schema = 'public' AND table_name = 'ai_generation_sessions' AND grantee = 'PUBLIC'
    ) THEN
        RAISE EXCEPTION 'PUBLIC must not have ai_generation_sessions privileges';
    END IF;
END $$;
