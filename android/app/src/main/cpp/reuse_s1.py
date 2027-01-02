"""Reuse only the S1 output of a known signed build when all native inputs match.

Refresh both pins together after a verified source build. Do not use the moving
update feed as a source of executable code. Model files and Rust build separately.
"""
from hashlib import sha256
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

SRC = Path(__file__).resolve().parents[2]
CPP = SRC / "main/cpp"
RELEASE = "https://github.com/vparekh1/hex/releases/download/dev-plus-35-18439439306/Hex-Dev-Plus.apk"
APK_SHA = "672b6439b509eaf92f75ca0a34505848254038fdb620a3d00f88b81fa98a8531"
INPUT_SHA = "824e72d663ede7968cf328c55da027939c06b1462976d8dbd7c2a1cc14b98986"
LIBS = ("hexs1", "hexs1_dot", "hexs1_i8mm", "hexs1_features", "hexs1_htp", "hexs1_vk")
LICENSES = ("Vulkan-Headers", "Vulkan-MIT", "glslang", "llama.cpp", "shaderc", "spirv-headers", "spirv-tools")


def fingerprint(cpp):
    digest = sha256()
    digest.update((cpp.parents[3] / "devplus/prepare.sh").read_bytes())
    sources = sorted((cpp / "s1").rglob("*")) + [cpp / "check-imports.cmake", cpp / "ggml-no-debugger.patch"]
    for source in sources:
        if source.is_file():
            digest.update(source.relative_to(cpp).as_posix().encode() + b"\0")
            digest.update(sha256(source.read_bytes()).digest())
    return digest.hexdigest()


def restore(apk, dest):
    digest = sha256()
    with apk.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    if digest.hexdigest() != APK_SHA:
        raise ValueError("S1 release digest mismatch")
    # Use an explicit allowlist. Never import DEX, app resources or unrelated libraries.
    entries = [f"lib/arm64-v8a/lib{name}.so" for name in LIBS]
    entries += [f"assets/cleanup-v3/LICENSE-{name}" for name in LICENSES]
    entries.append("assets/s1-htp/libggml-htp-v81.so.bin")
    with zipfile.ZipFile(apk) as z:
        # Validate every entry (including its CRC) before updating the staging tree.
        payload = {name: z.read(name) for name in entries}
        for name, content in payload.items():
            path = dest / name.replace("lib/", "jniLibs/", 1)
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(content)


def main(ndk):
    if "Pkg.Revision = 27.2.12479018" not in (ndk / "source.properties").read_text().splitlines():
        return 1
    if fingerprint(CPP) != INPUT_SHA:
        return 1
    with tempfile.TemporaryDirectory() as folder:
        apk = Path(folder) / "signed.apk"
        subprocess.run(["curl", "-fsSL", "--proto", "=https", "--max-time", "90", RELEASE, "-o", apk], check=True)
        restore(apk, SRC / "debug")
    print("Restored unchanged S1 libraries, DSP payload and licenses from verified Dev Plus build 35")
    return 0


if __name__ == "__main__":
    sys.exit(main(Path(sys.argv[1])))
