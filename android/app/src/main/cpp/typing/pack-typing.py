"""Pack only HexTypingLM-38M v1 for typing.cpp. No Core ML runtime on Android."""
import hashlib
import json
import struct
import sys
import zipfile
from pathlib import Path

SHA256 = "0e305a0231f344c31b68a06c29a582238e9c19a96b97f27f9ed21a2e3d4ba9a6"


def weights(raw, out):
    # Core ML MIL blobs, in graph order for this exact release. Causal masking
    # is implicit in attention. Zero biases and duplicate references are omitted.
    tensors = []
    cursor = 64
    while cursor < len(raw):
        magic, kind, size, start = struct.unpack_from("<IIQQ", raw, cursor)
        if (magic, kind, start) != (0xDEADBEEF, 1, cursor + 64):
            raise ValueError("Unexpected MIL blob header")
        tensors.append(memoryview(raw)[start:start + size])
        cursor = (start + size + 63) & ~63
    if len(tensors) != 117 or any(any(tensors[i]) for i in (4, 6, 13, 116)):
        raise ValueError("Unexpected MIL graph")

    def emit(index, count):
        if len(tensors[index]) != count * 2:
            raise ValueError(f"Unexpected shape at {index}")
        out.write(tensors[index])

    emit(8, 32 * 64)  # RoPE cosine and sine
    emit(9, 32 * 64)
    emit(1, 48128 * 384)
    for layer in range(12):
        first = 16 + (layer - 1) * 9
        indices = (2, 3, 5, 7, 10, 11, 12, 14, 15) if layer == 0 else range(first, first + 9)
        for index, rows in zip(indices, (1, 384, 128, 128, 384, 1, 1024, 1024, 1024)):
            emit(index, rows * 384)
    emit(115, 384)


def tokenizer(model, out):
    # Invert GPT-2 byte-level Unicode escaping. Only single tokens with
    # leading spaces are eligible as next-word candidates.
    vocab = model["vocab"]
    visible = [*range(33, 127), *range(161, 173), *range(174, 256)]
    escaped = [b for b in range(256) if b not in visible]
    chars = {b: chr(b) for b in visible}
    chars.update({b: chr(256 + i) for i, b in enumerate(escaped)})
    unescape = {char: b for b, char in chars.items()}
    out.write(struct.pack(">256H", *(vocab[chars[b]] for b in range(256))))
    for rank, (a, b) in enumerate(model["merges"], 260):
        if vocab[a + b] != rank:
            raise ValueError("Unexpected BPE rank")
        raw = bytes(unescape[c] for c in a + b)
        word = raw[1:] if raw.startswith(b" ") else b""
        out.write(struct.pack(">HHB", vocab[a], vocab[b], len(word)))
        out.write(word)


archive, dest = Path(sys.argv[1]), Path(sys.argv[2])
if hashlib.sha256(archive.read_bytes()).hexdigest() != SHA256:
    raise ValueError("Incorrect HexTypingLM archive")
dest.mkdir(parents=True, exist_ok=True)
with zipfile.ZipFile(archive) as bundle:
    with (dest / "weights.bin").open("wb") as f:
        weights(bundle.read("HexTypingLM.mlpackage/Data/com.apple.CoreML/weights/weight.bin"), f)
    with (dest / "tokens.bin").open("wb") as f:
        tokenizer(json.loads(bundle.read("tokenizer.json"))["model"], f)
    for name in ("metadata.json", "LICENSES.md"):
        (dest / name).write_bytes(bundle.read(name))
