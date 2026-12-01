# Admin3D DEV Cloudinary mixed storage

This is a prepared cutover configuration. It does not change the currently running Admin3D DEV service.

## Storage contract

- New media uploads use Cloudinary cloud `zsxcxwta` under the existing canonical public IDs and the `2dto3d/dev/admin3d/product-media` Media Library folder tree.
- Previously stored media is read and reconciled through the provider persisted on its `media_asset` row.
- Existing LOCAL_DEV media uses namespace `admin3d-dev-local` and the persistent root `~/.2dto3d/admin3d-dev/media`.
- Unknown, mismatched, or unavailable provider identities fail closed. There is no provider fallback.
- GLB delivery remains authenticated for private assets. Cloudinary URLs are generated and fetched server-side.
- Cloudinary images keep the existing image/upload delivery policy. LOCAL_DEV public image routes still require an ACTIVE product; Admin image routes remain authenticated.
- 3MF remains an authenticated raw upload with Admin metadata management. This configuration adds no 3MF download route.

## Credential and startup boundary

The optional backend launcher reads only `CLOUD_NAME`, `API_KEY`, and `API_SECRET` from the protected file at:

`%USERPROFILE%\.2dto3d\credentials\cloudinary\cloudinary-dev.env`

It overwrites any Cloudinary values loaded from the general local environment, verifies the Cloud name, and sets the mixed-mode flag only for Spring's standalone `local` profile. It requires the existing database URL to be `jdbc:postgresql://127.0.0.1:55434/admin3d_dev` and leaves the persistent LOCAL_DEV media directory in place.

Do not use `cloudinary-bootstrap.env` in an application process. Do not run `run-admin3d-cloudinary-dev.sh` during the current Owner acceptance session. A separate cutover gate must authorize stopping/restarting the fixed runtime.
