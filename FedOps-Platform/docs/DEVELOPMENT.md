# Development

Use the checked-in dependency locks. Backend declares Yarn 1.22.21; Registry requires Node >=20 and npm >=10. From `services/web/server`, run `node --test test/*.test.js test/*.test.mjs` with a synthetic `FL_SERVER_MANAGER_URL` for isolated tests. From `services/web/client`, install using yarn.lock and run `CI=true yarn build`. From `services/registry`, use `npm ci`, `npm test` and `npm run build`. Manager requirements and tests are under `services/server/server_manager`. Configure disposable endpoints for tests; do not use production credentials.
