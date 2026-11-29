-- Durable, database-backed operational control for AI Studio providers.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_catalog.pg_roles WHERE rolname = 'ai_provider_control_owner') THEN
        RAISE EXCEPTION 'Required role ai_provider_control_owner is not provisioned' USING ERRCODE = '55000';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_catalog.pg_roles WHERE rolname = 'app_runtime') THEN
        RAISE EXCEPTION 'Required role app_runtime is not provisioned' USING ERRCODE = '55000';
    END IF;
    IF (SELECT rolcanlogin OR rolinherit OR rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls
          FROM pg_catalog.pg_roles WHERE rolname = 'ai_provider_control_owner') THEN
        RAISE EXCEPTION 'ai_provider_control_owner must be a restricted NOLOGIN NOINHERIT role' USING ERRCODE = '55000';
    END IF;
    IF pg_catalog.pg_has_role('app_runtime', 'ai_provider_control_owner', 'MEMBER') THEN
        RAISE EXCEPTION 'app_runtime must not be a member of ai_provider_control_owner' USING ERRCODE = '55000';
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_catalog.pg_class c
        JOIN pg_catalog.pg_namespace n ON n.oid=c.relnamespace
        WHERE n.nspname='public' AND c.relname='users' AND c.relkind='r'
    ) THEN
        RAISE EXCEPTION 'V28 requires public.users' USING ERRCODE = '55000';
    END IF;
END;
$$;

GRANT SELECT (user_id, role, status) ON TABLE public.users TO ai_provider_control_owner;
GRANT REFERENCES ON TABLE public.users TO ai_provider_control_owner;
GRANT USAGE, CREATE ON SCHEMA public TO ai_provider_control_owner;

SET ROLE ai_provider_control_owner;

CREATE TABLE public.ai_provider_operational_state (
    provider_key VARCHAR(24) PRIMARY KEY,
    dispatch_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    emergency_stopped BOOLEAN NOT NULL DEFAULT TRUE,
    updated_by_user_id INTEGER NULL REFERENCES public.users(user_id) ON DELETE SET NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_ai_provider_operational_state_provider
        CHECK (provider_key IN ('GPT_IMAGE', 'MESHY')),
    CONSTRAINT ck_ai_provider_operational_state_version CHECK (version >= 0)
);

INSERT INTO public.ai_provider_operational_state (provider_key)
VALUES ('GPT_IMAGE'), ('MESHY');

GRANT SELECT ON TABLE public.ai_provider_operational_state TO app_runtime;
GRANT SELECT, UPDATE (dispatch_enabled, emergency_stopped, updated_by_user_id, updated_at, version)
    ON TABLE public.ai_provider_operational_state TO ai_provider_control_owner;

CREATE FUNCTION public.admin_set_ai_provider_operational_state(
    p_provider_key TEXT,
    p_dispatch_enabled BOOLEAN,
    p_emergency_stopped BOOLEAN,
    p_actor_user_id INTEGER,
    p_expected_version BIGINT
)
RETURNS TABLE (
    provider_key VARCHAR,
    dispatch_enabled BOOLEAN,
    emergency_stopped BOOLEAN,
    updated_by_user_id INTEGER,
    updated_at TIMESTAMP WITH TIME ZONE,
    version BIGINT
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
SET lock_timeout = '1500ms'
AS $$
BEGIN
    IF p_provider_key IS NULL OR p_provider_key NOT IN ('GPT_IMAGE', 'MESHY')
       OR p_dispatch_enabled IS NULL OR p_emergency_stopped IS NULL
       OR p_actor_user_id IS NULL OR p_expected_version IS NULL OR p_expected_version < 0 THEN
        RAISE EXCEPTION 'Invalid provider operational state request' USING ERRCODE = '22023';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM public.users AS actor
         WHERE actor.user_id = p_actor_user_id
           AND actor.role = 'ADMIN'
           AND actor.status = 'ACTIVE'
    ) THEN
        RAISE EXCEPTION 'Active administrator actor is required' USING ERRCODE = '42501';
    END IF;

    RETURN QUERY
    UPDATE public.ai_provider_operational_state AS state
       SET dispatch_enabled = p_dispatch_enabled,
           emergency_stopped = p_emergency_stopped,
           updated_by_user_id = p_actor_user_id,
           updated_at = CURRENT_TIMESTAMP,
           version = state.version + 1
     WHERE state.provider_key = p_provider_key
       AND state.version = p_expected_version
    RETURNING state.provider_key, state.dispatch_enabled, state.emergency_stopped,
              state.updated_by_user_id, state.updated_at, state.version;
END;
$$;

REVOKE ALL ON TABLE public.ai_provider_operational_state FROM PUBLIC;
REVOKE ALL ON FUNCTION public.admin_set_ai_provider_operational_state(TEXT, BOOLEAN, BOOLEAN, INTEGER, BIGINT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.admin_set_ai_provider_operational_state(TEXT, BOOLEAN, BOOLEAN, INTEGER, BIGINT)
    TO app_runtime;

RESET ROLE;
REVOKE CREATE ON SCHEMA public FROM ai_provider_control_owner;

DO $$
BEGIN
    IF pg_catalog.has_table_privilege('app_runtime', 'public.ai_provider_operational_state', 'INSERT')
       OR pg_catalog.has_table_privilege('app_runtime', 'public.ai_provider_operational_state', 'UPDATE')
       OR pg_catalog.has_table_privilege('app_runtime', 'public.ai_provider_operational_state', 'DELETE')
       OR pg_catalog.has_table_privilege('app_runtime', 'public.ai_provider_operational_state', 'TRUNCATE')
       OR pg_catalog.has_schema_privilege('app_runtime', 'public', 'CREATE')
       OR pg_catalog.pg_has_role('app_runtime', 'ai_provider_control_owner', 'MEMBER') THEN
        RAISE EXCEPTION 'V28 would widen app_runtime provider-state privileges' USING ERRCODE = '42501';
    END IF;
    IF NOT pg_catalog.has_table_privilege('app_runtime', 'public.ai_provider_operational_state', 'SELECT')
       OR NOT pg_catalog.has_function_privilege('app_runtime',
            'public.admin_set_ai_provider_operational_state(text,boolean,boolean,integer,bigint)', 'EXECUTE') THEN
        RAISE EXCEPTION 'V28 provider-state read or mutation contract is incomplete' USING ERRCODE = '42501';
    END IF;
END;
$$;
