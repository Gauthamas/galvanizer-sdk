#!/usr/bin/env bash
# Convert a fine-tuned HF checkpoint to GGUF (f16) and quantize to q4_0 and q4_K_M.
# Uses the same llama.cpp commit as the app, so the files load in the app's runtime.
# Needs python with torch + transformers (Kaggle has them), git, cmake, a C++ compiler. No GPU needed.
# Usage: bash export_gguf.sh <checkpoint_dir> <out_dir> [name, default smollm2-135m-galv]
set -euo pipefail
CK=$1; OUT=$2; NAME=${3:-smollm2-135m-galv}; LLAMA_SHA=ed2153e708de813c35559102aed43b3085179c27
mkdir -p "$OUT"
if [ ! -d llama.cpp ]; then
  git init -q llama.cpp && git -C llama.cpp remote add origin https://github.com/ggml-org/llama.cpp
  git -C llama.cpp fetch -q --depth 1 origin $LLAMA_SHA && git -C llama.cpp checkout -q FETCH_HEAD
fi
python llama.cpp/convert_hf_to_gguf.py "$CK" --outtype f16 --outfile "$OUT/$NAME-f16.gguf"
cmake -S llama.cpp -B llama.cpp/build -DLLAMA_CURL=OFF -DGGML_NATIVE=OFF -DLLAMA_BUILD_TESTS=OFF > /dev/null
cmake --build llama.cpp/build --target llama-quantize -j"$(nproc)" > /dev/null
Q=llama.cpp/build/bin/llama-quantize
for t in q4_0 q4_K_M; do
  $Q "$OUT/$NAME-f16.gguf" "$OUT/$NAME-$(echo $t | tr A-Z a-z).gguf" $t > "$OUT/quantize_$t.log" 2>&1
done
ls -l "$OUT"/*.gguf
sha256sum "$OUT"/*.gguf
