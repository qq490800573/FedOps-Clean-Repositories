# Registry client compatibility

Registry cards show which client contract a published Federated Task supports.

- **Agent Studio**: checked when the current published Release has a validated
  `federated-task-baseline`, and its Baseline version matches the Task's supported
  `federated-task-v3` Runtime contract.
- **Unconfirmed**: legacy Tasks, missing/invalid Releases or incompatible Runtime
  contracts do not receive a check. Default template metadata alone is not enough.
- **OnDevice (Mobile)**: coming soon. The API reserves an independent `onDevice`
  compatibility entry, but mobile support is not enabled. An ONNX filename or
  format alone does not verify mobile execution or federated learning support.

Compatibility does **not** grant permissions or promise a running server. Existing
participation approval, artifact access and local Participation Readiness checks
still apply. No Task data migration or Runtime pin change is required.

The public list/detail API provides `clientCompatibility.agentStudio` and
`clientCompatibility.onDevice`. The list reads the page's published Release
metadata in one batch; archive contents and private configuration are not exposed.
