# Manifest v1 example workloads

These are design fixtures for the upcoming workload contract, not evidence of
GPU support in the current agent. The current agent ignores manifests and runs
only its configured CPU image. Do not dispatch the GPU example until versioned
job execution and GPU assignment are implemented.

The canonical specification and JSON Schema are in the companion backend repo:
`fluxCompute/docs/workload-contract-v1.md` and `fluxCompute/docs/workload.schema.json`.

| Directory / ZIP | Runtime | Outputs |
| --- | --- | --- |
| `iris-cpu` / `packages/iris-cpu.zip` | `ml-cpu`: `charanthota2049/majorproject:cpu-1.0` | `model.joblib`, `metrics.json` |
| `synthetic-gpu` / `packages/synthetic-gpu.zip` | `ml-gpu`: `charanthota2049/majorproject:ml-gpu` | `model.pt`, `metrics.json` |

Both examples use local/generated datasets, require no internet and write only
to `/output`. GPU execution explicitly fails without CUDA or with more than one
visible GPU. These are integration smoke workloads, not model-quality benchmarks.
The GPU memory request is a scheduling example, not a measured minimum.

Rebuild ZIPs from this directory:

```bash
python3 package_examples.py
```

Each ZIP has `workload.json` and `train.py` directly at its root. Validation so far
covers JSON Schema, ZIP layout and Python syntax. Framework imports and actual
CPU/GPU execution must be validated against approved image digests before release.
