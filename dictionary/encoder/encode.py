"""Prepare frozen target-token and definition features for contrastive training."""
from pathlib import Path
import sys
import time
import numpy as np
import onnx
import onnxruntime as ort
from tokenizers import BertWordPieceTokenizer


def prepare(folder):
    model = onnx.load(folder / "model_quantized.onnx")
    graph = model.graph
    last = graph.output[0].name
    del graph.output[:]
    for name in [f"/encoder/layer.{i}/output/LayerNorm/Add_1_output_0" for i in (4, 7)] + [last]:
        graph.output.append(onnx.helper.make_tensor_value_info(name, onnx.TensorProto.FLOAT, ["batch", "tokens", 256]))
    onnx.checker.check_model(model)
    onnx.save(model, folder / "encoder.onnx")


def groups(folder, name, tokenizer):
    # Each UTF-16 selection is addressed in the original sentence. Share
    # encoder passes for multiple labelled words with identical windows.
    previous = None
    windows = {}
    with (folder / f"{name}.tsv").open() as source:
        for index, line in enumerate(source):
            if name == "definitions":
                _, _, text = line.rstrip("\n").split("\t")
                ids = tokenizer.encode(text, add_special_tokens=False).ids[:46]
                yield [101, *ids, 102], [(index, 1, 1 + len(ids))]
                continue
            _, start, length, _, text = line.rstrip("\n").split("\t", 4)
            if text != previous:
                yield from windows.values()
                windows.clear()
                previous = text
                encoded = tokenizer.encode(text, add_special_tokens=False)
                ids, offsets = encoded.ids, encoded.offsets
            start, length = int(start), int(length)
            if not text.isascii():
                raw = text.encode("utf-16-le")
                start, end = [len(raw[:2*i].decode("utf-16-le")) for i in (start, start+length)]
            else:
                end = start + length
            span = [i for i, (a, b) in enumerate(offsets) if a < end and b > start]
            if not span:
                raise ValueError((index, text, start, length))
            left, right = span[0], span[-1]+1
            base = max(0, min(len(ids)-46, (left+right-46)//2))
            if base not in windows:
                windows[base] = ([101, *ids[base:base+46], 102], [])
            windows[base][1].append((index, left-base+1, min(right-base+1, 47)))
    yield from windows.values()


def extract(folder, name, session, tokenizer):
    with (folder / f"{name}.tsv").open() as source:
        n = sum(1 for _ in source)
    path = folder / f"{name}.tmp.npy"
    data = np.lib.format.open_memmap(path, mode="w+", shape=(n, 768), dtype=np.float16)
    buckets = {}
    start = time.monotonic()
    done = 0

    def run(width, batch):
        nonlocal done
        ids = np.zeros((len(batch), width), dtype=np.int64)
        for j, (tokens, _) in enumerate(batch):
            ids[j, :len(tokens)] = tokens
        out = session.run(None, dict(input_ids=ids, token_type_ids=np.zeros_like(ids),
                                     attention_mask=(ids != 0).astype(np.int64)))
        layers = np.concatenate(out, axis=2)
        for j, (_, spans) in enumerate(batch):
            for index, a, b in spans:
                data[index] = layers[j, a:b].mean(axis=0)
                done += 1
                if done % 20000 == 0:
                    print(name, done, n, round(time.monotonic()-start, 1), flush=True)
        batch.clear()

    for tokens, spans in groups(folder, name, tokenizer):
        width = (len(tokens)+3)//4*4
        batch = buckets.setdefault(width, [])
        batch.append((tokens, spans))
        if len(batch)*width >= 512:
            run(width, batch)
    for width, batch in buckets.items():
        if batch:
            run(width, batch)
    assert done == n
    data.flush()
    path.replace(folder / f"{name}.npy")
    print(name, n, round(time.monotonic()-start, 1), flush=True)


if __name__ == "__main__":
    root = Path(sys.argv[1])
    prepare(root)
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = 6
    opts.inter_op_num_threads = 1
    encoder = ort.InferenceSession(str(root / "encoder.onnx"), opts, providers=["CPUExecutionProvider"])
    tokenizer = BertWordPieceTokenizer(str(root / "vocab.txt"))
    for source in sys.argv[2:] or ("train", "definitions", "gloss"):
        extract(root, source, encoder, tokenizer)
