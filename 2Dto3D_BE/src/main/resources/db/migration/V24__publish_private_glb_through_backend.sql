GRANT USAGE, CREATE ON SCHEMA public TO admin3d_command_owner;
SET ROLE admin3d_command_owner;

CREATE OR REPLACE FUNCTION public.admin3d_publish_designer_model(p_product_id INTEGER)
RETURNS INTEGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
SET lock_timeout = '1500ms'
AS $$
DECLARE
    product_row public.model_3d%ROWTYPE;
    model_asset public.media_asset%ROWTYPE;
    policy_cloud_name TEXT;
    expected_url TEXT;
    expected_public_id TEXT;
    locked_member_count INTEGER;
    image_count BIGINT;
    primary_count BIGINT;
BEGIN
    IF p_product_id IS NULL OR p_product_id <= 0 THEN
        RAISE EXCEPTION 'Invalid product identifier' USING ERRCODE = '22023';
    END IF;

    PERFORM public.admin3d_lock_product(p_product_id);
    SELECT model.* INTO product_row
    FROM public.model_3d AS model
    WHERE model.model_id = p_product_id;
    IF NOT FOUND OR product_row.source_type <> 'DESIGNER_MODEL' THEN
        RAISE EXCEPTION 'Designer model was not found' USING ERRCODE = 'P0002';
    END IF;
    -- Preserve existing ACTIVE idempotence: previously published products remain a no-op.
    IF product_row.model_status = 'ACTIVE' THEN
        RETURN p_product_id;
    END IF;
    IF product_row.model_status <> 'PENDING' THEN
        RAISE EXCEPTION 'Designer model is not eligible for publication' USING ERRCODE = 'P0001';
    END IF;

    SELECT policy.cloud_name INTO policy_cloud_name
    FROM public.admin3d_publication_policy AS policy
    WHERE policy.singleton = TRUE;
    IF NOT FOUND OR policy_cloud_name IS NULL OR policy_cloud_name = ''
            OR policy_cloud_name !~ '^[A-Za-z0-9_-]+$' THEN
        RAISE EXCEPTION 'Publication cloud identity policy is missing or invalid' USING ERRCODE = 'P0001';
    END IF;

    IF product_row.name IS NULL OR product_row.name !~ '[^[:space:]]'
            OR product_row.file_path_3d IS NULL OR product_row.file_path_3d = ''
            OR product_row.media_asset_id IS NULL THEN
        RAISE EXCEPTION 'Designer model is not eligible for publication' USING ERRCODE = 'P0001';
    END IF;

    SELECT asset.* INTO model_asset
    FROM public.media_asset AS asset
    WHERE asset.id = product_row.media_asset_id;
    IF NOT FOUND OR model_asset.operation_id IS NULL THEN
        RAISE EXCEPTION 'Designer model media is not eligible for publication' USING ERRCODE = 'P0001';
    END IF;

    -- Lock every current member in stable ID order before reading provider identity or state.
    locked_member_count := public.admin3d_lock_media_operation(model_asset.operation_id);
    SELECT model.* INTO product_row
    FROM public.model_3d AS model
    WHERE model.model_id = p_product_id;
    SELECT asset.* INTO model_asset
    FROM public.media_asset AS asset
    WHERE asset.id = product_row.media_asset_id;
    IF product_row.media_asset_id IS NULL OR NOT FOUND
            OR model_asset.operation_id IS NULL
            OR model_asset.media_kind <> 'MODEL_3D'
            OR model_asset.state <> 'ATTACHED'
            OR model_asset.provider <> 'CLOUDINARY'
            OR model_asset.cloud_name <> policy_cloud_name
            OR model_asset.provider_asset_id IS NULL OR model_asset.provider_asset_id !~ '[^[:space:]]'
            OR model_asset.byte_count <= 0
            OR model_asset.provider_version IS NULL OR model_asset.provider_version <= 0
            OR model_asset.resource_type <> 'raw'
            OR model_asset.delivery_type NOT IN ('upload', 'authenticated')
            OR pg_catalog.lower(pg_catalog.btrim(model_asset.format)) <> 'glb'
            OR product_row.file_path_3d <> model_asset.public_id THEN
        RAISE EXCEPTION 'Designer model media is not eligible for publication' USING ERRCODE = 'P0001';
    END IF;

    expected_public_id := 'product-media/models/' || model_asset.operation_id::TEXT || '/'
            || model_asset.id::TEXT || '.glb';
    IF model_asset.public_id <> expected_public_id THEN
        RAISE EXCEPTION 'Designer model media identity is not eligible for publication' USING ERRCODE = 'P0001';
    END IF;
    IF model_asset.delivery_type = 'upload' THEN
        expected_url := 'https://res.cloudinary.com/' || policy_cloud_name || '/raw/upload/v'
                || model_asset.provider_version::TEXT || '/' || expected_public_id;
        IF model_asset.secure_url IS DISTINCT FROM expected_url THEN
            RAISE EXCEPTION 'Designer model media identity is not eligible for publication' USING ERRCODE = 'P0001';
        END IF;
    ELSIF model_asset.secure_url !~ ('^https://res[.]cloudinary[.]com/' || policy_cloud_name
            || '/raw/authenticated/s--[A-Za-z0-9_-]{8,}--/v' || model_asset.provider_version::TEXT
            || '/' || expected_public_id || '$') THEN
        RAISE EXCEPTION 'Designer model media identity is not eligible for publication' USING ERRCODE = 'P0001';
    END IF;

    -- Lock child image rows after the product and operation members; no publication check can race an edit.
    PERFORM image.image_id
    FROM public.model_images AS image
    WHERE image.model_id = p_product_id
    ORDER BY image.image_id
    FOR UPDATE;

    SELECT pg_catalog.count(*), pg_catalog.count(*) FILTER (WHERE image.is_primary IS TRUE)
    INTO image_count, primary_count
    FROM public.model_images AS image
    WHERE image.model_id = p_product_id;
    IF image_count < 1 OR primary_count <> 1 THEN
        RAISE EXCEPTION 'Designer model images are not eligible for publication' USING ERRCODE = 'P0001';
    END IF;

    IF EXISTS (
        SELECT 1
        FROM public.model_images AS image
        LEFT JOIN public.media_asset AS asset ON asset.id = image.media_asset_id
        WHERE image.model_id = p_product_id
          AND (image.image_path IS NULL OR asset.id IS NULL
            OR image.image_path <> asset.public_id
            OR asset.operation_id <> model_asset.operation_id
            OR asset.media_kind <> 'IMAGE'
            OR asset.state <> 'ATTACHED'
            OR asset.provider <> 'CLOUDINARY'
            OR asset.cloud_name <> policy_cloud_name
            OR asset.provider_asset_id IS NULL OR asset.provider_asset_id !~ '[^[:space:]]'
            OR asset.byte_count <= 0
            OR asset.provider_version IS NULL OR asset.provider_version <= 0
            OR asset.resource_type <> 'image'
            OR asset.delivery_type <> 'upload'
            OR pg_catalog.lower(pg_catalog.btrim(asset.format)) NOT IN ('jpeg', 'jpg', 'png', 'webp')
            OR asset.public_id <> 'product-media/images/' || asset.operation_id::TEXT || '/' || asset.id::TEXT
            OR asset.secure_url IS DISTINCT FROM 'https://res.cloudinary.com/' || policy_cloud_name || '/image/upload/v'
                || asset.provider_version::TEXT || '/' || asset.public_id || '.' || asset.format)
    ) THEN
        RAISE EXCEPTION 'Designer model images are not eligible for publication' USING ERRCODE = 'P0001';
    END IF;

    UPDATE public.model_3d
    SET model_status = 'ACTIVE'
    WHERE model_id = p_product_id AND source_type = 'DESIGNER_MODEL' AND model_status = 'PENDING';
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Designer model state changed during publication' USING ERRCODE = 'P0001';
    END IF;
    RETURN p_product_id;
END;
$$;

REVOKE ALL ON FUNCTION public.admin3d_publish_designer_model(INTEGER) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.admin3d_publish_designer_model(INTEGER) TO app_runtime;

RESET ROLE;
REVOKE CREATE ON SCHEMA public FROM admin3d_command_owner;
