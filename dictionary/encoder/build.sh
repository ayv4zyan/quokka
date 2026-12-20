#!/usr/bin/env bash
# Build assets in a dedicated directory. No network or Python is needed at lookup time.
set -euo pipefail
cd "$(dirname "$0")/../.."
work="$PWD/dictionary/build/encoder"
mkdir -p "$work"

base=https://huggingface.co/Xenova/electra-small-discriminator/resolve/bf42955d025fcc8d2a29daf0019a616a307e3bf4
download() {
    local source=$1 digest=$2 file="$work/${1##*/}"
    if [[ -f "$file" ]] && echo "$digest  $file" | sha256sum --check --status; then return; fi
    curl -fsSL --retry 3 "$base/$source" -o "$file.part"
    echo "$digest  $file.part" | sha256sum --check
    mv "$file.part" "$file"
}
download onnx/model_quantized.onnx 549d123e5186446b0561a4afa929b5337db2935cb67eeb9bb1477d3e50e77dc7
download vocab.txt 07eced375cec144d27c900241f3e339478dec958f92fddbc551f295c992038a3

./gradlew :dictionary:exportEncoder
python="$work/env/bin/python"
if [[ ! -x "$python" ]]; then uv venv --python 3.12 "$work/env"; fi
uv pip install --python "$python" --index https://download.pytorch.org/whl/cpu \
    --index-strategy unsafe-best-match 'torch==2.7.1+cpu' 'numpy==2.2.6' 'onnx==1.18.0' \
    'onnxruntime==1.23.2' 'tokenizers==0.21.4'
export OMP_NUM_THREADS=5 OPENBLAS_NUM_THREADS=1
"$python" dictionary/encoder/encode.py "$work"
"$python" dictionary/encoder/train.py "$work"
