# Development

Node >=20.19 is declared in package.json. Use the checked-in npm lock, then `npm run typecheck`, `npm run test:web` and `npm run build`. The API declares Python >=3.11 in `services/studio-api/pyproject.toml`. With API and Runtime src directories on PYTHONPATH, run `python -m unittest discover -s services/studio-api/tests` and the equivalent command for `services/studio-runtime/tests`. Model Graph, conversion and publication coverage lives in these suites. Runtime native dependencies require their documented environment; absent fixtures are not passing tests.
