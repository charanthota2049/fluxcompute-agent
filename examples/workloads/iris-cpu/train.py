"""Offline CPU smoke workload for the FluxCompute manifest v1 contract."""
import json
from pathlib import Path

import joblib
from sklearn.datasets import load_iris
from sklearn.ensemble import RandomForestClassifier
from sklearn.metrics import accuracy_score
from sklearn.model_selection import train_test_split


def main():
    data = load_iris()
    train_x, test_x, train_y, test_y = train_test_split(
        data.data, data.target, test_size=0.2, random_state=42, stratify=data.target
    )
    model = RandomForestClassifier(n_estimators=100, random_state=42, n_jobs=1)
    model.fit(train_x, train_y)
    metrics = {
        "accuracy": float(accuracy_score(test_y, model.predict(test_x))),
        "test_samples": len(test_y),
        "device": "cpu",
    }
    output = Path("/output")
    output.mkdir(parents=True, exist_ok=True)
    joblib.dump(model, output / "model.joblib")
    (output / "metrics.json").write_text(json.dumps(metrics, indent=2), encoding="utf-8")
    print(json.dumps(metrics), flush=True)


if __name__ == "__main__":
    main()
