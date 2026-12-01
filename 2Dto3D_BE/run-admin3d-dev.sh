#!/usr/bin/env bash

set -Eeuo pipefail

backend_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
source "$backend_dir/dev-env.sh"
load_local_env "$backend_dir"

expected_db_url='jdbc:postgresql://127.0.0.1:55434/admin3d_dev'
if [[ "${DB_URL:-}" != "$expected_db_url" ]]; then
    printf 'Admin3D DEV requires DB_URL for admin3d_dev on 127.0.0.1:55434; value was not displayed.\n' >&2
    exit 1
fi

media_root="${HOME:?Git Bash HOME is required}/.2dto3d/admin3d-dev/media"
if [[ ! -d "$media_root" ]]; then
    printf 'Admin3D DEV media root is missing; refusing to start with a different storage location.\n' >&2
    exit 1
fi

export BACKEND_PORT=8082
export SPRING_PROFILES_ACTIVE=local
export MEDIA_STORAGE_PROVIDER=local-dev
export MEDIA_STORAGE_LOCALNAMESPACE=admin3d-dev-local
export ADMIN3D_DEV_MEDIA_ROOT="$media_root"
export MEDIA_STORAGE_LOCALROOT="$media_root"

cd "$backend_dir"
exec bash ./run-local.sh
