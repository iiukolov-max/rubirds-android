"""Build the pinned TinyASR C API and JNI bridge for Android."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[1]
PIN = "39021c5372df3d311c9968583c60331e03ab097b"
MODEL = "7a22af6ecb5b28aab96afb92be6b528b079a4d7d"
ARTIFACTS = {
    "en-ru-uk.tzf.gz": "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53",
    "silero_vad.onnx.gz": "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13",
}
ABIS = {
    "armeabi-v7a": ("armv7-linux-androideabi", "armv7a-linux-androideabi"),
    "arm64-v8a": ("aarch64-linux-android", "aarch64-linux-android"),
    "x86_64": ("x86_64-linux-android", "x86_64-linux-android"),
}

def run(*command, **kwargs):
    return subprocess.run(command, check=True, **kwargs)

def download(url, output):
    output.parent.mkdir(parents=True, exist_ok=True)
    temporary = output.with_suffix(output.suffix + ".part")
    run("curl", "--fail", "--location", "--silent", "--show-error", "--retry", "3", url, "-o", temporary)
    temporary.replace(output)

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ndk", required=True, type=Path)
    parser.add_argument("--host", default="windows-x86_64" if os.name == "nt" else "linux-x86_64")
    parser.add_argument("--abi", choices=ABIS, action="append")
    parser.add_argument("--source-set", choices=("debug", "main"), default="debug")
    args = parser.parse_args()
    ndk = args.ndk.resolve()
    if "Pkg.Revision = 28.2.13676358" not in (ndk / "source.properties").read_text():
        parser.error("Use Android NDK r28c.")
    clang = ndk / "toolchains/llvm/prebuilt" / args.host / "bin" / ("clang++.exe" if os.name == "nt" else "clang++")
    stage = ROOT / "build/tinyasr"
    source = stage / f"source-{PIN}"
    tree = stage / "tree.json"
    if not tree.is_file():
        download(f"https://api.github.com/repos/dkaraush/tinyasr/git/trees/{PIN}?recursive=1", tree)
    manifest = json.loads(tree.read_text(encoding="utf-8"))
    if manifest["sha"] != PIN or manifest["truncated"]:
        raise RuntimeError("Unexpected TinyASR tree")
    for item in manifest["tree"]:
        path = item["path"]
        if item["type"] != "blob" or not (
            path.startswith(("src/", "include/")) or path in {"Cargo.toml", "Cargo.lock", "LICENSE", "README.md"}
        ):
            continue
        file = source / path
        if not file.is_file():
            download(f"https://raw.githubusercontent.com/dkaraush/tinyasr/{PIN}/{path}", file)
        content = file.read_bytes()
        if hashlib.sha1(f"blob {len(content)}\0".encode() + content).hexdigest() != item["sha"]:
            raise RuntimeError(f"Unexpected TinyASR source content: {path}")
    source_set = ROOT / "app/src" / args.source_set
    for abi in args.abi or ABIS:
        rust_target, clang_target = ABIS[abi]
        env = os.environ.copy()
        env["RUSTFLAGS"] = "-C relocation-model=pic"
        if abi == "armeabi-v7a":
            # TinyASR's ARMv7 inline assembly uses NEON. Android NDK r28c
            # enables NEON for this ABI; match it in the Rust target.
            env["RUSTFLAGS"] += " -C target-feature=+neon"
        run("cargo", "+1.94.0", "build", "--locked", "--release", "--features", "c-api",
            "--lib", "--target", rust_target, cwd=source, env=env)
        output = source_set / "jniLibs" / abi / "libtinyasr_rubirds.so"
        output.parent.mkdir(parents=True, exist_ok=True)
        run(clang, f"--target={clang_target}26", "-O2", "-fPIC", "-shared",
            "-Wl,-z,max-page-size=16384", "-Wl,--no-undefined", "-static-libstdc++",
            "-I", source / "include", ROOT / "app/src/main/cpp/tinyasr_jni.cpp",
            source / "target" / rust_target / "release/libtinyasr.a", "-ldl", "-lm", "-llog", "-o", output)
    assets = source_set / "assets/asr/tinyasr"
    assets.mkdir(parents=True, exist_ok=True)
    for name, digest in ARTIFACTS.items():
        artifact = stage / name
        if not artifact.is_file() or hashlib.sha256(artifact.read_bytes()).hexdigest() != digest:
            download(f"https://huggingface.co/TelegramMessenger/TinyASR/resolve/{MODEL}/models/{name}", artifact)
        if hashlib.sha256(artifact.read_bytes()).hexdigest() != digest:
            raise RuntimeError(f"Unexpected model checksum: {name}")
        shutil.copyfile(artifact, assets / (name.removesuffix(".gz") + ".packed"))

if __name__ == "__main__":
    main()

