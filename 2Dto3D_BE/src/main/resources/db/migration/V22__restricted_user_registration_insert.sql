-- Registration may create a customer row, but cannot choose account privileges.
REVOKE INSERT ON TABLE public.users FROM app_runtime;
GRANT INSERT (name, email, phone, password, created_at, updated_at)
    ON TABLE public.users TO app_runtime;

DO $$
BEGIN
    IF pg_catalog.has_table_privilege('app_runtime', 'public.users', 'INSERT')
            OR NOT pg_catalog.has_column_privilege('app_runtime', 'public.users', 'name', 'INSERT')
            OR NOT pg_catalog.has_column_privilege('app_runtime', 'public.users', 'email', 'INSERT')
            OR NOT pg_catalog.has_column_privilege('app_runtime', 'public.users', 'password', 'INSERT')
            OR pg_catalog.has_column_privilege('app_runtime', 'public.users', 'role', 'INSERT')
            OR pg_catalog.has_column_privilege('app_runtime', 'public.users', 'status', 'INSERT')
            OR pg_catalog.has_table_privilege('app_runtime', 'public.users', 'UPDATE')
            OR pg_catalog.has_column_privilege('app_runtime', 'public.users', 'role', 'UPDATE')
            OR pg_catalog.has_column_privilege('app_runtime', 'public.users', 'status', 'UPDATE')
            OR pg_catalog.has_table_privilege('app_runtime', 'public.users', 'DELETE')
            OR pg_catalog.has_sequence_privilege('app_runtime', 'public.users_user_id_seq', 'USAGE') THEN
        RAISE EXCEPTION 'app_runtime user-registration privileges exceed the restricted insert contract'
            USING ERRCODE = '55000';
    END IF;
END;
$$;
