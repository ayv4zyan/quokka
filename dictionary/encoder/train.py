"""Fit two projections over the frozen INT8 transformer. Never read evaluation labels."""
import hashlib
from pathlib import Path
import shutil
import struct
import sys
import time

import numpy as np
import torch
from torch import nn
from torch.nn import functional as F

WIDTH = 128
BATCH = 768
torch.set_num_threads(5)
torch.manual_seed(417)


class Dataset:
    def __init__(self, root, name):
        self.x = torch.from_numpy(np.load(root / f"{name}.npy", mmap_mode="c"))
        self.ids, self.gold, held = [], [], []
        with (root / f"{name}.tsv").open() as source:
            for line in source:
                target, _, _, choices, passage = line.rstrip("\n").split("\t", 4)
                ids = list(map(int, choices.split(",")))
                self.ids.append(ids)
                self.gold.append(ids.index(int(target)))
                # Split whole sentences, never neighbouring selections.
                held.append(name == "train" and hashlib.sha256(passage.encode()).digest()[0] < 16)
        assert len(self.ids) == len(self.x)
        self.gold = torch.tensor(self.gold)
        self.dev = np.flatnonzero(held)
        self.train = np.flatnonzero(np.logical_not(held))

    def batches(self, indices, shuffle):
        # Similar numbers of rivals per batch keep padding cheap.
        groups = sorted(indices, key=lambda i: len(self.ids[i]))
        chunks = [groups[i:i+BATCH] for i in range(0, len(groups), BATCH)]
        if shuffle:
            rng.shuffle(chunks)
        for chunk in chunks:
            ids = [self.ids[i] for i in chunk]
            n = len(ids[-1])
            padded = np.full((len(ids), n), -1, dtype=np.int64)
            for j, row in enumerate(ids):
                padded[j, :len(row)] = row
            yield self.x[chunk].float(), torch.from_numpy(padded), self.gold[chunk]


class DualEncoder(nn.Module):
    def __init__(self, definitions, parts, mean, std, support):
        super().__init__()
        self.glosses = definitions
        self.parts = parts
        self.support = support
        self.mean, self.std = mean, std
        self.context = nn.Sequential(nn.Dropout(.17), nn.Linear(768, 384), nn.ReLU(),
                                     nn.Dropout(.2), nn.Linear(384, WIDTH+4))
        self.definition = nn.Sequential(nn.Dropout(.1), nn.Linear(768, WIDTH))
        self.residual = nn.Embedding(len(parts), WIDTH, sparse=True)
        nn.init.zeros_(self.residual.weight)

    def senses(self, ids):
        gloss = self.definition(self.glosses[ids])
        # A sense that only occurred as a rival must keep its gloss representation.
        strength = self.support[ids, None]
        return F.normalize(gloss + strength * self.residual(ids), dim=-1)

    def score(self, batch, prior):
        x, ids, gold = batch
        actual = ids.gather(1, gold[:, None]).flatten()
        query = self.context((x - self.mean) / self.std)
        pos = query[:, WIDTH:]
        query = F.normalize(query[:, :WIDTH], dim=-1)
        unique, inverse = torch.unique(ids.clamp_min(0), return_inverse=True)
        vectors = self.senses(unique)[inverse]
        scores = (query[:, None, :] * vectors).sum(-1) * 18 + pos.gather(1, self.parts[ids])
        scores = scores + prior[ids] - .65 * torch.arange(1, ids.shape[1]+1).float().log()
        scores.masked_fill_(ids < 0, -1e5)
        if not self.training:
            return scores, gold
        # Across-word negatives teach semantic matching even for a new headword.
        positives = vectors[torch.arange(len(ids)), gold]
        cross = 15 * query @ positives.T
        duplicate = actual[:, None] == actual[None, :]
        cross.masked_fill_(duplicate.fill_diagonal_(False), -1e5)
        return (F.cross_entropy(scores, gold) + .25 * F.cross_entropy(pos, self.parts[actual])
                + .18 * F.cross_entropy(cross, torch.arange(len(ids))))


@torch.no_grad()
def evaluate(model, data, prior):
    model.eval()
    scores = [model.score(batch, prior) for batch in data.batches(data.dev, False)]
    right = torch.cat([s.argmax(1) == y for s, y in scores])
    gaps = torch.cat([s.topk(2).values.diff(dim=1).neg().flatten() for s, _ in scores])
    predicted = torch.cat([batch[1][torch.arange(len(s)), s.argmax(1)]
                           for batch, (s, _) in zip(data.batches(data.dev, False), scores)])
    supported = prior[predicted] > 0
    order = gaps.masked_fill(~supported, -1).argsort(descending=True)[:int(supported.sum())]
    k = torch.arange(1, len(order)+1)
    # Pick confidence on validation examples only, before either test corpus.
    valid = k[(right[order].float().cumsum(0) / k >= .99) & (k >= 100)]
    threshold = gaps[order[int(valid[-1])-1]].item() if len(valid) else float("inf")
    return right.float().mean().item(), threshold


@torch.no_grad()
def export(model, prior, threshold, folder):
    folder.mkdir(exist_ok=True)
    model.eval()
    with (folder / "projection.bin").open("wb") as f:
        f.write(struct.pack("<4sif", b"QBE1", len(model.parts), threshold))
        for t in [model.mean, model.std, *model.context.parameters()]:
            f.write(t.numpy().astype("<f4").tobytes())
    with (folder / "senses.bin").open("wb") as f:
        for ids in torch.arange(len(model.parts)).split(2048):
            vec = (model.senses(ids)*256).round().clamp(-127, 127).to(torch.int8)
            bias = (prior[ids]*32).round().clamp(0, 255).to(torch.uint8)
            f.write(torch.cat((vec.view(torch.uint8), bias[:,None]), 1).numpy().tobytes())
    for name in ("encoder.onnx", "vocab.txt", "lexicon.bin"):
        shutil.copyfile(folder.parent / name, folder / name)


def fit(root):
    start = time.monotonic()
    data = Dataset(root, "train")
    gloss = Dataset(root, "gloss")
    parts = torch.tensor([int(line.split("\t", 2)[1]) for line in (root / "definitions.tsv").read_text().splitlines()])
    definitions = torch.from_numpy(np.load(root / "definitions.npy")).float()
    definitions = (definitions - definitions.mean(0)) / definitions.std(0).clamp_min(.01)
    mean_sample = data.x[data.train[::5]].float()
    counts = torch.bincount(torch.tensor([data.ids[i][data.gold[i]] for i in data.train]), minlength=len(parts))
    positives = counts + torch.bincount(torch.tensor([ids[y] for ids, y in zip(gloss.ids, gloss.gold)]), minlength=len(parts))
    support = (positives / (positives + 4.)).sqrt()
    model = DualEncoder(definitions, parts, mean_sample.mean(0), mean_sample.std(0).clamp_min(.01), support)
    dense = torch.optim.AdamW([*model.context.parameters(), *model.definition.parameters()], lr=.0015)
    sparse = torch.optim.Adagrad(model.residual.parameters(), lr=.08, initial_accumulator_value=.0001)
    prior = .20 * torch.log1p(counts.float())
    best = 0
    for epoch in range(9):
        model.train()
        dataset = gloss if epoch < 3 else data
        for group in dense.param_groups:
            group["lr"] = .0015 if epoch < 3 else .001 / (1 + .25*(epoch-3))
        for batch in dataset.batches(rng.permutation(dataset.train), True):
            dense.zero_grad(set_to_none=True)
            sparse.zero_grad(set_to_none=True)
            loss = model.score(batch, prior if dataset is data else torch.zeros_like(prior))
            loss.backward()
            dense.step()
            sparse.step()
        accuracy, threshold = evaluate(model, data, prior)
        print(f"Epoch {epoch+1}: {accuracy:.4f} validation, margin {threshold:.3f}, {time.monotonic()-start:.1f}s", flush=True)
        if epoch >= 3 and accuracy > best:
            best = accuracy
            export(model, prior, threshold, root / "bundle")
    print("Bundle bytes", sum(p.stat().st_size for p in (root / "bundle").iterdir()))


if __name__ == "__main__":
    rng = np.random.default_rng(19)
    fit(Path(sys.argv[1]))
