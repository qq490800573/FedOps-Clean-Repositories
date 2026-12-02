# Main Integration Adapters

All modifications to existing Main files must be recorded here.

| Main file | Android change | Python impact | Regression |
|---|---|---|---|
| Not yet modified | None | None identified by this migration | Pending full UI and runtime acceptance |

## Protected boundaries
- Python local train and export
- Release Candidate submission and publishing
- Python Participation and Client lifecycle
- FL Manager / Server Campaign lifecycle
- Global Model storage and downloads

Do not copy whole Main shared files from the compatible reference.
Review every shared-file patch before applying it.

## P2-A4: Android UI/API mounting

- `services/studio-api/src/studio_api/main.py`:
  adds `android_conversion_router` import and router registration.
  Existing Main routes remain in their original order.
- `apps/studio-web/src/features/workspace/WorkspaceScreen.tsx`:
  adds an owner-only Android navigation entry and view.
  Existing Task Test and Release Candidate code remain unchanged.
- `apps/studio-web/src/features/workspace/AndroidConversionWorkspace.tsx`:
  isolates Android navigation state and Published Release selection.
  Check Release and Prepare for Android do not start conversion.

Validation pending: runtime HTTP contracts, real Conversion Run,
Registry publication, and Python Main E2E regression.
