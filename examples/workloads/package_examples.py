"""Create deterministic example archives without importing workload dependencies."""
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo


def main():
    root = Path(__file__).resolve().parent
    packages = root / "packages"
    packages.mkdir(exist_ok=True)
    for name in ("iris-cpu", "synthetic-gpu"):
        with ZipFile(packages / f"{name}.zip", "w", compression=ZIP_DEFLATED) as archive:
            for filename in ("workload.json", "train.py"):
                entry = ZipInfo(filename, date_time=(2026, 1, 1, 0, 0, 0))
                entry.compress_type = ZIP_DEFLATED
                entry.external_attr = 0o100644 << 16
                archive.writestr(entry, (root / name / filename).read_bytes())
        print(packages / f"{name}.zip")


if __name__ == "__main__":
    main()
