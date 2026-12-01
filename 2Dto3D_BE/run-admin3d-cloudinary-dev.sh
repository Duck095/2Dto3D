#!/usr/bin/env bash

set -Eeuo pipefail
set +x

backend_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
source "$backend_dir/dev-env.sh"
load_local_env "$backend_dir"

expected_db_url='jdbc:postgresql://127.0.0.1:55434/admin3d_dev'
if [[ "${DB_URL:-}" != "$expected_db_url" || "${DB_USERNAME:-}" != 'app_runtime' ]]; then
    printf 'Cloudinary mixed mode is restricted to Admin3D DEV database admin3d_dev on port 55434; value was not displayed.\n' >&2
    exit 1
fi

credential_file="${HOME:?Git Bash HOME is required}/.2dto3d/credentials/cloudinary/cloudinary-dev.env"
if [[ ! -f "$credential_file" || ! -r "$credential_file" ]]; then
    printf 'Protected Cloudinary DEV credentials are unavailable; no runtime was started.\n' >&2
    exit 1
fi

cloud_name=''; api_key=''; api_secret=''
seen_cloud_name=0; seen_api_key=0; seen_api_secret=0; line_number=0
while IFS= read -r line || [[ -n "$line" ]]; do
    ((line_number += 1))
    line="${line%$'\r'}"
    [[ "$line" =~ ^[[:space:]]*$ || "$line" =~ ^[[:space:]]*# ]] && continue
    if [[ ! "$line" =~ ^(CLOUD_NAME|API_KEY|API_SECRET)=(.*)$ ]]; then
        printf 'Unsupported entry in protected Cloudinary DEV credentials at line %s.\n' "$line_number" >&2
        exit 1
    fi
    name="${BASH_REMATCH[1]}"; value="${BASH_REMATCH[2]}"
    if [[ ${#value} -ge 2 ]] && { [[ "${value:0:1}" == '"' && "${value: -1}" == '"' ]] || [[ "${value:0:1}" == "'" && "${value: -1}" == "'" ]]; }; then
        value="${value:1:${#value}-2}"
    fi
    case "$name" in
        CLOUD_NAME) ((seen_cloud_name == 0)) || { printf 'Duplicate Cloudinary DEV cloud identity entry.\n' >&2; exit 1; }; cloud_name="$value"; seen_cloud_name=1 ;;
        API_KEY) ((seen_api_key == 0)) || { printf 'Duplicate Cloudinary DEV API key entry.\n' >&2; exit 1; }; api_key="$value"; seen_api_key=1 ;;
        API_SECRET) ((seen_api_secret == 0)) || { printf 'Duplicate Cloudinary DEV API secret entry.\n' >&2; exit 1; }; api_secret="$value"; seen_api_secret=1 ;;
    esac
done < "$credential_file"

if [[ $seen_cloud_name -ne 1 || "$cloud_name" != 'zsxcxwta' || $seen_api_key -ne 1 || -z "$api_key" || $seen_api_secret -ne 1 || -z "$api_secret" ]]; then
    printf 'Protected Cloudinary DEV credentials are incomplete or do not match the approved DEV cloud identity.\n' >&2
    exit 1
fi

media_root="${HOME}/.2dto3d/admin3d-dev/media"
if [[ ! -d "$media_root" ]]; then
    printf 'Persistent LOCAL_DEV media root is missing; mixed mode will not start.\n' >&2
    exit 1
fi

export CLOUD_NAME="$cloud_name" API_KEY="$api_key" API_SECRET="$api_secret"
export BACKEND_PORT=8082 SPRING_PROFILES_ACTIVE=local
export MEDIA_STORAGE_PROVIDER=cloudinary MEDIA_STORAGE_MIXED_MODE_ENABLED=true
export MEDIA_STORAGE_LOCALNAMESPACE=admin3d-dev-local MEDIA_STORAGE_LOCALROOT="$media_root"
export ADMIN3D_DEV_MEDIA_ROOT="$media_root"
export MEDIA_STORAGE_CLOUDINARY_FOLDER_POLICY=admin3d-dev-product-media
export MEDIA_LIFECYCLE_RECONCILIATION_ENABLED=false
export APP_FEATURES_PAYMENT_ENABLED=false APP_FEATURES_AI_ENABLED=false

branch="$(git -C "$(dirname "$backend_dir")" branch --show-current)"
revision="$(git -C "$(dirname "$backend_dir")" rev-parse --short HEAD)"
printf 'Admin3D DEV startup: branch=%s revision=%s database=admin3d_dev port=55434 role=app_runtime profile=local\n' \
    "$branch" "$revision"
printf 'Media runtime: cloud_name=%s provider=%s mixed=%s local_namespace=%s local_root=%s folder_policy=%s reconciliation_enabled=%s\n' \
    "$CLOUD_NAME" "$MEDIA_STORAGE_PROVIDER" "$MEDIA_STORAGE_MIXED_MODE_ENABLED" \
    "$MEDIA_STORAGE_LOCALNAMESPACE" "$MEDIA_STORAGE_LOCALROOT" \
    "$MEDIA_STORAGE_CLOUDINARY_FOLDER_POLICY" "$MEDIA_LIFECYCLE_RECONCILIATION_ENABLED"
printf 'Provider gates: payment_enabled=%s ai_enabled=%s\n' \
    "$APP_FEATURES_PAYMENT_ENABLED" "$APP_FEATURES_AI_ENABLED"

cd "$backend_dir"
exec bash ./run-local.sh
