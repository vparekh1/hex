"""Audit the public Qualcomm AI Hub Models release before pinning it in Hex."""
import hashlib
import os
import pathlib
import tempfile
import urllib.request
import zipfile

URL = ("https://qaihub-public-assets.s3.us-west-2.amazonaws.com/qai-hub-models/"
       "models/parakeet_tdt/releases/v0.70.0/parakeet_tdt-onnx-float.zip")


def audit():
    with tempfile.TemporaryFile() as f:
        sha = hashlib.sha256()
        with urllib.request.urlopen(URL, timeout=120) as src:
            while block := src.read(1 << 20):
                sha.update(block)
                f.write(block)
        print(f"::notice::Parakeet {f.tell()} bytes, SHA-256 {sha.hexdigest()}", flush=True)
        with zipfile.ZipFile(f) as bundle:
            models = 0
            for item in bundle.infolist():
                if item.is_dir():
                    continue
                path = pathlib.PurePosixPath(item.filename)
                if path.is_absolute() or ".." in path.parts or not all(c.isalnum() or c in '._/-' for c in item.filename):
                    raise ValueError("Unexpected path")
                print(f"::notice::Parakeet {path} {item.file_size} bytes", flush=True)
                models += path.suffix == ".onnx"
            if models != 3:
                raise ValueError("Expected encoder, decoder and joint")


if __name__ == "__main__":
    try:
        audit()
    except Exception as exc:
        if os.getenv("GITHUB_ACTIONS"):
            print(f"::error::Parakeet release audit failed ({type(exc).__name__}, {getattr(exc, 'code', '-')})")
        raise
