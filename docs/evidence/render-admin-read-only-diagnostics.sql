-- Run this complete bundle once in pgAdmin on db_2dto3d_staging_db.
-- SELECT-only: no account, product, asset, role, grant, or schema writes.
-- It intentionally omits passwords, tokens, URLs, public IDs, API keys, and secrets.

-- 1. Database identity and applied migration/checksum evidence.
SELECT current_database() AS database_name, current_user AS connected_as,
       CURRENT_TIMESTAMP AS checked_at,
       current_setting('server_version') AS postgres_version;

SELECT installed_rank, version, description, type, script, checksum, success, installed_on
FROM public.flyway_schema_history
WHERE version IN ('15', '16', '17', '20', '21', '24', '32', '33')
   OR installed_rank >= (SELECT COALESCE(MAX(installed_rank), 0) - 7
                         FROM public.flyway_schema_history)
ORDER BY installed_rank;

-- 2. Preserve and verify the two existing administrator identities.
SELECT user_id, role, status
FROM public.users
WHERE user_id IN (1, 2)
ORDER BY user_id;

-- 3. Runtime role attributes and membership boundary.
SELECT rolname, rolsuper, rolinherit, rolcreaterole, rolcreatedb, rolbypassrls
FROM pg_catalog.pg_roles
WHERE rolname = 'app_runtime';

SELECT role_name,
       CASE WHEN pg_catalog.pg_roles.oid IS NULL THEN NULL
            ELSE pg_has_role('app_runtime', pg_catalog.pg_roles.oid, 'MEMBER') END AS is_member
FROM (VALUES ('admin3d_owner'), ('admin3d_lock_owner'),
             ('admin3d_command_owner'), ('payos_trust_owner')) AS expected(role_name)
LEFT JOIN pg_catalog.pg_roles ON pg_catalog.pg_roles.rolname = expected.role_name
ORDER BY role_name;

-- 4. Effective table rights needed by Admin product, mesh, 3MF, and task paths.
WITH expected(relation_name, privilege_type) AS (
    VALUES ('public.media_asset', 'SELECT'), ('public.media_asset', 'INSERT'),
           ('public.media_asset', 'UPDATE'), ('public.media_asset', 'DELETE'),
           ('public.model_3d', 'SELECT'), ('public.model_3d', 'INSERT'), ('public.model_3d', 'UPDATE'),
           ('public.model_images', 'SELECT'), ('public.model_images', 'INSERT'), ('public.model_images', 'UPDATE'),
           ('public.colors', 'SELECT'), ('public.colors', 'INSERT'), ('public.colors', 'UPDATE'), ('public.colors', 'DELETE'),
           ('public.materials', 'SELECT'), ('public.materials', 'INSERT'), ('public.materials', 'UPDATE'), ('public.materials', 'DELETE'),
           ('public.material_colors', 'SELECT'), ('public.material_colors', 'INSERT'),
           ('public.material_colors', 'UPDATE'), ('public.material_colors', 'DELETE'),
           ('public.model_parts', 'SELECT'),
           ('public.product_glb_structure_snapshots', 'SELECT'),
           ('public.product_glb_structure_snapshots', 'INSERT'),
           ('public.product_glb_structure_snapshots', 'UPDATE'),
           ('public.product_glb_structure_snapshots', 'DELETE'),
           ('public.product_mesh_configuration_revisions', 'SELECT'),
           ('public.product_mesh_configuration_revisions', 'INSERT'),
           ('public.product_mesh_configuration_revisions', 'UPDATE'),
           ('public.product_mesh_configuration_revisions', 'DELETE'),
           ('public.product_print_assets', 'SELECT'), ('public.product_print_assets', 'INSERT'),
           ('public.product_print_assets', 'UPDATE'), ('public.product_print_assets', 'DELETE'),
           ('public.task_submissions', 'SELECT'), ('public.task_submissions', 'INSERT'),
           ('public.task_submissions', 'UPDATE'), ('public.task_submissions', 'DELETE'),
           ('public.admin3d_publication_policy', 'SELECT')
)
SELECT relation_name, privilege_type, to_regclass(relation_name) IS NOT NULL AS relation_exists,
       CASE WHEN to_regclass(relation_name) IS NULL THEN NULL
            ELSE has_table_privilege('app_runtime', to_regclass(relation_name), privilege_type) END AS effective
FROM expected
ORDER BY relation_name, privilege_type;

-- 5. Media columns: all effective SELECT/INSERT/UPDATE column privileges.
SELECT column_name,
       has_column_privilege('app_runtime', 'public.media_asset', column_name, 'SELECT') AS can_select,
       has_column_privilege('app_runtime', 'public.media_asset', column_name, 'INSERT') AS can_insert,
       has_column_privilege('app_runtime', 'public.media_asset', column_name, 'UPDATE') AS can_update
FROM information_schema.columns
WHERE table_schema = 'public' AND table_name = 'media_asset'
ORDER BY ordinal_position;

SELECT table_name, column_name,
       has_column_privilege('app_runtime', format('public.%I', table_name), column_name, 'SELECT') AS can_select,
       has_column_privilege('app_runtime', format('public.%I', table_name), column_name, 'INSERT') AS can_insert,
       has_column_privilege('app_runtime', format('public.%I', table_name), column_name, 'UPDATE') AS can_update
FROM information_schema.columns
WHERE table_schema = 'public' AND table_name IN ('materials', 'colors', 'material_colors')
ORDER BY table_name, ordinal_position;

-- V33 is a separate task-queue read-only contract; these columns should be readable,
-- and the runtime must not gain task-submission mutation rights from that migration.
SELECT column_name,
       has_column_privilege('app_runtime', 'public.task_submissions', column_name, 'SELECT') AS can_select,
       has_column_privilege('app_runtime', 'public.task_submissions', column_name, 'INSERT') AS can_insert,
       has_column_privilege('app_runtime', 'public.task_submissions', column_name, 'UPDATE') AS can_update
FROM information_schema.columns
WHERE table_schema = 'public' AND table_name = 'task_submissions'
ORDER BY ordinal_position;

-- 6. Discover identity/serial sequences from PostgreSQL catalogs instead of guessing
-- generated names. This works for identity and serial columns. Snapshot/history IDs are
-- UUIDs and correctly produce no sequence rows.
SELECT format('%I.%I', sequence_schema.nspname, sequence_relation.relname) AS sequence_name,
       format('%I.%I', table_schema.nspname, table_relation.relname) AS owning_table,
       table_column.attname AS owning_column,
       has_sequence_privilege('app_runtime', sequence_relation.oid, 'USAGE') AS can_use,
       has_sequence_privilege('app_runtime', sequence_relation.oid, 'SELECT') AS can_select
FROM pg_catalog.pg_class sequence_relation
JOIN pg_catalog.pg_namespace sequence_schema ON sequence_schema.oid = sequence_relation.relnamespace
JOIN pg_catalog.pg_depend dependency
  ON dependency.classid = 'pg_catalog.pg_class'::regclass
 AND dependency.objid = sequence_relation.oid
 AND dependency.refclassid = 'pg_catalog.pg_class'::regclass
 AND dependency.deptype IN ('a', 'i')
JOIN pg_catalog.pg_class table_relation ON table_relation.oid = dependency.refobjid
JOIN pg_catalog.pg_namespace table_schema ON table_schema.oid = table_relation.relnamespace
JOIN pg_catalog.pg_attribute table_column
  ON table_column.attrelid = table_relation.oid
 AND table_column.attnum = dependency.refobjsubid
WHERE sequence_relation.relkind = 'S'
  AND table_schema.nspname = 'public'
  AND table_relation.relname IN ('media_asset', 'model_3d', 'model_images', 'colors', 'materials',
                                 'product_glb_structure_snapshots', 'product_mesh_configuration_revisions',
                                 'product_print_assets')
ORDER BY owning_table, owning_column;

-- 7. Restricted functions: app_runtime needs EXECUTE on reviewed commands/locks only.
WITH expected(signature) AS (
    VALUES ('public.admin3d_lock_product(integer)'),
           ('public.admin3d_lock_media_operation(uuid)'),
           ('public.admin3d_lock_material(integer)'),
           ('public.admin3d_publish_designer_model(integer)'),
           ('public.admin3d_edit_designer_model(integer,boolean,text,boolean,text,boolean,text)'),
           ('public.admin3d_archive_designer_model(integer)')
)
SELECT signature, to_regprocedure(signature) IS NOT NULL AS function_exists,
       CASE WHEN to_regprocedure(signature) IS NULL THEN NULL
            ELSE has_function_privilege('app_runtime', to_regprocedure(signature), 'EXECUTE') END AS app_runtime_can_execute,
       CASE WHEN to_regprocedure(signature) IS NULL THEN NULL
            ELSE EXISTS (
                SELECT 1 FROM pg_catalog.pg_proc function_row
                CROSS JOIN LATERAL pg_catalog.aclexplode(COALESCE(
                    function_row.proacl, pg_catalog.acldefault('f', function_row.proowner))) permission
                WHERE function_row.oid = to_regprocedure(expected.signature)
                  AND permission.grantee = 0 AND permission.privilege_type = 'EXECUTE'
            ) END AS public_can_execute
FROM expected
ORDER BY signature;

SELECT has_schema_privilege('app_runtime', 'public', 'CREATE') AS runtime_can_create_in_public,
       has_table_privilege('app_runtime', 'public.model_3d', 'UPDATE') AS runtime_can_update_product_table,
       has_table_privilege('app_runtime', 'public.admin3d_publication_policy', 'SELECT') AS runtime_can_read_publication_policy;

-- The policy value is not a credential. A NOTICE is emitted so the script remains runnable
-- even if the V17 policy table is absent; compare it to the selected Cloudinary cloud name.
DO $$
DECLARE policy_cloud_name TEXT;
        snapshot_rows BIGINT;
        mesh_revision_rows BIGINT;
BEGIN
    IF to_regclass('public.admin3d_publication_policy') IS NULL THEN
        RAISE NOTICE 'admin3d_publication_policy table is absent; required publication migration is missing';
    ELSE
        EXECUTE 'SELECT cloud_name FROM public.admin3d_publication_policy WHERE singleton = TRUE'
            INTO policy_cloud_name;
        RAISE NOTICE 'publication policy Cloudinary cloud name: %', COALESCE(policy_cloud_name, '<missing>');
    END IF;
    IF to_regclass('public.product_glb_structure_snapshots') IS NULL THEN
        RAISE NOTICE 'product_glb_structure_snapshots table is absent; required snapshot migration is missing';
    ELSE
        EXECUTE 'SELECT COUNT(*) FROM public.product_glb_structure_snapshots' INTO snapshot_rows;
        RAISE NOTICE 'existing GLB snapshot row count: %', snapshot_rows;
    END IF;
    IF to_regclass('public.product_mesh_configuration_revisions') IS NOT NULL THEN
        EXECUTE 'SELECT COUNT(*) FROM public.product_mesh_configuration_revisions' INTO mesh_revision_rows;
        RAISE NOTICE 'existing mesh configuration revision row count: %', mesh_revision_rows;
    END IF;
END;
$$;

-- 8. Recent drafts and linkage. Provider identifiers and asset URLs are deliberately omitted.
SELECT product.model_id, product.name, product.model_status, product.created_at,
       (product.media_asset_id IS NOT NULL) AS has_model_asset,
       model_asset.state AS model_asset_state, model_asset.media_kind AS model_asset_kind,
       model_asset.provider AS model_asset_provider, model_asset.cloud_name AS model_asset_cloud_name,
       (SELECT COUNT(*) FROM public.model_images image WHERE image.model_id = product.model_id) AS image_count,
       (SELECT COUNT(*) FROM public.model_parts part WHERE part.model_id = product.model_id) AS model_part_count
FROM public.model_3d product
LEFT JOIN public.media_asset model_asset ON model_asset.id = product.media_asset_id
WHERE product.source_type = 'DESIGNER_MODEL'
  AND product.created_at >= CURRENT_TIMESTAMP - INTERVAL '48 hours'
ORDER BY product.created_at DESC NULLS LAST, product.model_id DESC
LIMIT 100;

-- Count only model/image media that lack their expected product/image linkage.
-- PRINT_3MF is excluded because its valid linkage lives in product_print_assets.
SELECT asset.state, asset.media_kind, COUNT(*) AS unattached_count
FROM public.media_asset asset
WHERE asset.state <> 'DELETED'
  AND asset.media_kind IN ('MODEL_3D', 'IMAGE')
  AND NOT EXISTS (SELECT 1 FROM public.model_3d product WHERE product.media_asset_id = asset.id)
  AND NOT EXISTS (SELECT 1 FROM public.model_images image WHERE image.media_asset_id = asset.id)
GROUP BY asset.state, asset.media_kind
ORDER BY asset.state, asset.media_kind;

-- Report 3MF linkage independently. This remains runnable when V21 is absent.
DO $$
DECLARE linked_count BIGINT;
        unlinked_count BIGINT;
BEGIN
    IF to_regclass('public.product_print_assets') IS NULL THEN
        RAISE NOTICE 'product_print_assets is absent; V21 print-asset migration is missing';
    ELSE
        EXECUTE 'SELECT COUNT(*) FROM public.media_asset asset '
             || 'JOIN public.product_print_assets print_asset ON print_asset.media_asset_id = asset.id '
             || 'WHERE asset.media_kind = ''PRINT_3MF'' AND asset.state <> ''DELETED'''
          INTO linked_count;
        EXECUTE 'SELECT COUNT(*) FROM public.media_asset asset '
             || 'WHERE asset.media_kind = ''PRINT_3MF'' AND asset.state <> ''DELETED'' '
             || 'AND NOT EXISTS (SELECT 1 FROM public.product_print_assets print_asset '
             || 'WHERE print_asset.media_asset_id = asset.id)'
          INTO unlinked_count;
        RAISE NOTICE 'non-deleted 3MF media assets linked to products: %; unlinked: %', linked_count, unlinked_count;
    END IF;
END;
$$;

-- Cloud names are public environment identifiers, not credentials. This detects assets
-- recorded under another Cloudinary environment without exposing provider IDs or URLs.
SELECT cloud_name, media_kind, state, COUNT(*) AS asset_count
FROM public.media_asset
WHERE provider = 'CLOUDINARY' AND state <> 'DELETED'
GROUP BY cloud_name, media_kind, state
ORDER BY cloud_name, media_kind, state;

-- 9. Check Render Dashboard request logs separately using the browser-recorded timestamp,
-- method, and path. Never paste bearer tokens or request bodies into the report.
