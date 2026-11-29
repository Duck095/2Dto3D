-- Authenticated order reads require the runtime to load an order and its items.
-- Ownership checks remain in OrderServiceImpl; the database role receives read-only access.
REVOKE ALL PRIVILEGES ON TABLE public.orders, public.order_items FROM PUBLIC;

DO $$
DECLARE
    column_grant RECORD;
BEGIN
    FOR column_grant IN
        SELECT table_name, column_name
          FROM information_schema.columns
         WHERE table_schema = 'public'
           AND table_name IN ('orders', 'order_items')
    LOOP
        EXECUTE format('REVOKE ALL (%I) ON TABLE public.%I FROM PUBLIC',
            column_grant.column_name, column_grant.table_name);
    END LOOP;
END;
$$;

GRANT SELECT ON TABLE public.orders, public.order_items TO app_runtime;

DO $$
BEGIN
    IF NOT has_table_privilege('app_runtime', 'public.orders', 'SELECT')
       OR NOT has_table_privilege('app_runtime', 'public.order_items', 'SELECT')
       OR has_table_privilege('app_runtime', 'public.orders', 'INSERT')
       OR has_table_privilege('app_runtime', 'public.orders', 'UPDATE')
       OR has_table_privilege('app_runtime', 'public.orders', 'DELETE')
       OR has_table_privilege('app_runtime', 'public.order_items', 'INSERT')
       OR has_table_privilege('app_runtime', 'public.order_items', 'UPDATE')
       OR has_table_privilege('app_runtime', 'public.order_items', 'DELETE') THEN
        RAISE EXCEPTION 'V32 order read privilege contract is incomplete or grants mutation access'
            USING ERRCODE = '42501';
    END IF;

    IF EXISTS (
        SELECT 1
          FROM information_schema.role_table_grants
         WHERE table_schema = 'public'
           AND table_name IN ('orders', 'order_items')
           AND grantee = 'PUBLIC'
           AND privilege_type = 'SELECT'
    ) OR EXISTS (
        SELECT 1
          FROM information_schema.column_privileges
         WHERE table_schema = 'public'
           AND table_name IN ('orders', 'order_items')
           AND grantee = 'PUBLIC'
           AND privilege_type = 'SELECT'
    ) THEN
        RAISE EXCEPTION 'V32 must not grant order data reads to PUBLIC' USING ERRCODE = '42501';
    END IF;
END;
$$;
