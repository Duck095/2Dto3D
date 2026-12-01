# 2Dto3D development port registry

Owner-approved fixed allocation, verified 2026-11-30 (Asia/Saigon):

| Environment | Frontend | Backend | PostgreSQL | Current identity/status |
| --- | ---: | ---: | ---: | --- |
| MAIN | 3000 | 8180 | 55432 | FE from `release-main-v32`; backend `local`; PostgreSQL container `2dto3d-prod-prep-pg16`, database `morphia3d_prod_prep`, volume `2dto3d-prod-prep-pgdata` |
| TEST | 3001 | 8181 | 55433 | FE from monorepo; backend `persistent-test`; PostgreSQL container `2dto3d-test-pg16`, database `morphia3d_test`, volume `2dto3d-test-pg16-data` |
| Admin3D DEV | 3002 | 8082 | 55434 | PostgreSQL is provisioned as `admin3d-dev-pg16`, database `admin3d_dev`, volume `admin3d-dev-pgdata`; FE/BE startup is held pending media-provider identity validation |
| Future DEV 01 | 3003 | 8083 | 55435 | Allocated; not running |
| Future DEV 02 | 3004 | 8084 | 55436 | Allocated; not running |
| Future DEV 03 | 3005 | 8085 | 55437 | Allocated; not running |

## Runtime observations

- MAIN and TEST Frontends returned HTTP 200 on 3000 and 3001. Their assigned backend and PostgreSQL ports were listening during inventory.
- Admin3D ports 3002 and 8082 were free during preflight. PostgreSQL 55434 was free on the host, but the stopped recovery container `2dto3d-stable-v21-pg16` retains a conflicting bind configuration and volume `2dto3d-stable-v21-pgdata`. Do not start, alter, or remove that recovery container while Admin3D DEV owns 55434.
- The existing candidates remain separate and are not official Owner runtimes: 51206/56378 with disposable Testcontainers database `admin3d_e2e_acceptance` (`magical_cohen`, host port 51210), and 56319/53769 with disposable Testcontainers database `upbeat_cori` (host port 56323). Keep them running until the fixed Admin3D DEV runtime passes data, media, login, and browser checks.
- The new Admin3D DEV database was restored from a verified custom-format backup at Flyway V32. It contains model ID 3 `Bông Hoa`, five model records, eleven media records, four structure snapshots, and three mesh configuration revisions. The database has a dedicated persistent Docker volume and its contents survived a container restart.
- The restored `media_asset` rows currently identify `test-cloud` fake-provider assets. They are not valid persistent runtime media. Do not point the production Cloudinary provider at these fixture identities or stop the source candidates until an approved persistent DEV media identity is configured and verified.

## Source allocation

- MAIN baseline: `D:\2Dto3D\.worktrees\release-main-v32` (HEAD `af7d109`).
- Admin3D DEV source: `D:\2Dto3D\.worktrees\admin3d-mesh-color-catalog-01`, branch `codex/admin3d-mesh-color-catalog-01` (HEAD `af7d109`).
- Use only this Admin3D worktree for the 3002/8082 application processes. Do not use randomized Owner runtime ports. Automated disposable tests may use dynamic ports if isolated from this registry.
