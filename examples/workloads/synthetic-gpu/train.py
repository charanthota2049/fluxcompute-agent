"""Offline GPU smoke workload. CUDA is required; there is no CPU fallback."""
import argparse
import json
from pathlib import Path

import torch
from torch import nn


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--epochs", type=int, default=10)
    args = parser.parse_args()
    if args.epochs < 1:
        parser.error("--epochs must be positive")
    if not torch.cuda.is_available():
        raise RuntimeError("This GPU workload requires an assigned CUDA-capable device")
    if torch.cuda.device_count() != 1:
        raise RuntimeError("Expected exactly one GPU exposed by the agent")

    torch.manual_seed(42)
    torch.cuda.manual_seed_all(42)
    device = torch.device("cuda:0")  # Container-local ordinal of the assigned GPU.
    features = torch.randn(2048, 32, device=device)
    labels = (features[:, :4].sum(dim=1) > 0).long()
    model = nn.Sequential(nn.Linear(32, 64), nn.ReLU(), nn.Linear(64, 2)).to(device)
    optimizer = torch.optim.Adam(model.parameters(), lr=0.01)
    loss_function = nn.CrossEntropyLoss()

    model.train()
    for epoch in range(args.epochs):
        optimizer.zero_grad()
        loss = loss_function(model(features[:1536]), labels[:1536])
        loss.backward()
        optimizer.step()
        print(json.dumps({"epoch": epoch + 1, "loss": loss.item()}), flush=True)

    model.eval()
    with torch.no_grad():
        accuracy = (model(features[1536:]).argmax(dim=1) == labels[1536:]).float().mean().item()
    metrics = {
        "accuracy": accuracy,
        "test_samples": 512,
        "epochs": args.epochs,
        "device": torch.cuda.get_device_name(0),
        "torch_version": str(torch.__version__),
        "cuda_version": torch.version.cuda,
    }
    output = Path("/output")
    output.mkdir(parents=True, exist_ok=True)
    torch.save({key: value.cpu() for key, value in model.state_dict().items()}, output / "model.pt")
    (output / "metrics.json").write_text(json.dumps(metrics, indent=2), encoding="utf-8")
    print(json.dumps(metrics), flush=True)


if __name__ == "__main__":
    main()
