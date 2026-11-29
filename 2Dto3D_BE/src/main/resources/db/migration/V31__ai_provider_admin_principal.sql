-- Separate the privileged provider-state mutation capability from app_runtime.
DO $$
DECLARE
    admin_role pg_catalog.pg_roles%ROWTYPE;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_catalog.pg_roles WHERE rolname = 'app_runtime') THEN
        RAISE EXCEPTION 'Required role app_runtime is not provisioned' USING ERRCODE = '55000';
    END IF;
    SELECT * INTO admin_role FROM pg_catalog.pg_roles WHERE rolname = 'ai_provider_admin';
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Required role ai_provider_admin is not provisioned' USING ERRCODE = '55000';
    END IF;
    IF NOT admin_role.rolcanlogin OR admin_role.rolsuper OR admin_role.rolcreatedb
       OR admin_role.rolcreaterole OR admin_role.rolreplication OR admin_role.rolbypassrls
       OR admin_role.rolinherit THEN
        RAISE EXCEPTION 'ai_provider_admin must be LOGIN NOINHERIT and have no elevated role attributes'
            USING ERRCODE = '55000';
    END IF;
    IF pg_catalog.pg_has_role('app_runtime', 'ai_provider_admin', 'MEMBER')
       OR pg_catalog.pg_has_role('ai_provider_admin', 'app_runtime', 'MEMBER')
       OR pg_catalog.pg_has_role('ai_provider_admin', 'ai_provider_control_owner', 'MEMBER') THEN
        RAISE EXCEPTION 'Provider runtime/admin principals must not have role membership paths'
            USING ERRCODE = '55000';
    END IF;
    IF EXISTS (
        SELECT 1 FROM pg_catalog.pg_auth_members
         WHERE member = (SELECT oid FROM pg_catalog.pg_roles WHERE rolname = 'ai_provider_admin')
    ) THEN
        RAISE EXCEPTION 'ai_provider_admin must not be a member of any other role' USING ERRCODE = '55000';
    END IF;
END;
$$;

GRANT USAGE ON SCHEMA public TO ai_provider_admin;
SET ROLE ai_provider_control_owner;
REVOKE EXECUTE ON FUNCTION public.admin_set_ai_provider_operational_state(TEXT, BOOLEAN, BOOLEAN, INTEGER, BIGINT)
    FROM PUBLIC, app_runtime;
GRANT EXECUTE ON FUNCTION public.admin_set_ai_provider_operational_state(TEXT, BOOLEAN, BOOLEAN, INTEGER, BIGINT)
    TO ai_provider_admin;
RESET ROLE;

DO $$
BEGIN
    IF pg_catalog.has_function_privilege('app_runtime',
            'public.admin_set_ai_provider_operational_state(text,boolean,boolean,integer,bigint)', 'EXECUTE')
       OR NOT pg_catalog.has_function_privilege('ai_provider_admin',
            'public.admin_set_ai_provider_operational_state(text,boolean,boolean,integer,bigint)', 'EXECUTE')
       OR pg_catalog.has_table_privilege('app_runtime', 'public.ai_provider_operational_state', 'UPDATE')
       OR pg_catalog.has_any_column_privilege('app_runtime', 'public.ai_provider_operational_state', 'UPDATE')
       OR NOT pg_catalog.has_table_privilege('app_runtime', 'public.ai_provider_operational_state', 'SELECT')
       OR pg_catalog.has_schema_privilege('ai_provider_admin', 'public', 'CREATE')
       OR pg_catalog.has_table_privilege('ai_provider_admin', 'public.ai_provider_operational_state', 'SELECT')
       OR pg_catalog.has_table_privilege('ai_provider_admin', 'public.ai_provider_operational_state', 'INSERT')
       OR pg_catalog.has_table_privilege('ai_provider_admin', 'public.ai_provider_operational_state', 'UPDATE')
       OR pg_catalog.has_table_privilege('ai_provider_admin', 'public.ai_provider_operational_state', 'DELETE')
       OR pg_catalog.has_table_privilege('ai_provider_admin', 'public.ai_provider_operational_state', 'TRUNCATE')
       OR pg_catalog.has_table_privilege('ai_provider_admin', 'public.ai_provider_operational_state', 'REFERENCES')
       OR pg_catalog.has_table_privilege('ai_provider_admin', 'public.ai_provider_operational_state', 'TRIGGER')
       OR pg_catalog.has_any_column_privilege('ai_provider_admin', 'public.ai_provider_operational_state', 'INSERT')
       OR pg_catalog.has_any_column_privilege('ai_provider_admin', 'public.ai_provider_operational_state', 'UPDATE')
       OR pg_catalog.has_any_column_privilege('ai_provider_admin', 'public.ai_provider_operational_state', 'REFERENCES')
       OR EXISTS (SELECT 1 FROM pg_catalog.pg_class WHERE oid='public.ai_provider_operational_state'::regclass
                   AND relowner=(SELECT oid FROM pg_catalog.pg_roles WHERE rolname='ai_provider_admin'))
       OR EXISTS (SELECT 1 FROM pg_catalog.pg_proc
                   WHERE oid='public.admin_set_ai_provider_operational_state(text,boolean,boolean,integer,bigint)'::regprocedure
                     AND proowner=(SELECT oid FROM pg_catalog.pg_roles WHERE rolname='ai_provider_admin')) THEN
        RAISE EXCEPTION 'V31 provider-state effective privilege contract is incomplete' USING ERRCODE = '42501';
    END IF;
    IF EXISTS (
        SELECT 1
          FROM pg_catalog.pg_proc p
          CROSS JOIN LATERAL pg_catalog.aclexplode(COALESCE(p.proacl, pg_catalog.acldefault('f', p.proowner))) a
         WHERE p.oid = 'public.admin_set_ai_provider_operational_state(text,boolean,boolean,integer,bigint)'::regprocedure
           AND a.grantee = 0 AND a.privilege_type = 'EXECUTE'
    ) THEN
        RAISE EXCEPTION 'PUBLIC must not have provider-state mutation function EXECUTE' USING ERRCODE = '42501';
    END IF;
END;
$$;
