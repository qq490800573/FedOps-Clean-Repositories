# Native ORT regression fixtures

r6-ort-parity.json and r6-reference-optimizer-checkpoint are deterministic numerical test fixtures. Inputs are normalized sine waves generated from numpy.arange, with seed 1701; they are not the phone ECG dataset or evidence of federated training. The checkpoint contains reference model/optimizer parameters, not ECG samples. Runtime tests must still use the actual installed, authorized bundle.

The generator accepts an externally supplied, checksum-verified R6 reference bundle. Model artifacts and user ECG datasets must be provisioned privately and must not be added to Git.
