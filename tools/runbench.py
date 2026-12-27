import argparse
import os
from pathlib import Path
import subprocess
import tarfile
import tempfile

cli = argparse.ArgumentParser(description="Run both Android ASR engines on identical mono 16 kHz PCM16LE files")
cli.add_argument("--adb", default="adb")
cli.add_argument("--serial", required=True)
cli.add_argument("--apk", type=Path, required=True)
cli.add_argument("--catalog", type=Path, required=True)
cli.add_argument("--corpus", type=Path, required=True)
cli.add_argument("--vosk-model", type=Path, required=True)
cli.add_argument("--out", type=Path, required=True)
args = cli.parse_args()
package = "ru.rubirds.app.debug"
command = [args.adb, "-s", args.serial]

def run(*params, **kwargs):
    return subprocess.run([*command, *params], check=True, **kwargs)

def upload(source, target):
    with source.open("rb") as stream:
        run("exec-in", f"run-as {package} sh -c 'cat > {target}'", stdin=stream)

samples = sorted(args.corpus.glob("*.pcm"))
if not samples or any(not p.stem.replace("-", "").replace("_", "").isalnum() for p in samples):
    cli.error("Use ASCII sample IDs made from letters, numbers, underscores or hyphens.")
run("install", "-r", str(args.apk))
run("shell", "run-as", package, "mkdir", "-p", "files/asr-bench", "files/vosk/model-ru")
run("shell", f"run-as {package} sh -c 'rm -f files/asr-bench/*.pcm files/asr-bench/result.jsonl'")
for sample in samples:
    upload(sample, "files/asr-bench/" + sample.name)
upload(args.catalog, "files/asr-bench/catalog.json")
with tempfile.TemporaryFile() as model:
    with tarfile.open(fileobj=model, mode="w") as archive:
        for path in sorted(args.vosk_model.iterdir()):
            archive.add(path, path.name)
    model.seek(0)
    run("exec-in", f"run-as {package} tar -xf - -C files/vosk/model-ru", stdin=model)
result = run("shell", "am", "instrument", "-w", package + "/ru.rubirds.app.voice.AsrBenchInstrumentation",
             capture_output=True, text=True, encoding="utf-8")
print(result.stdout)
if "INSTRUMENTATION_CODE: -1" not in result.stdout or "failure=" in result.stdout:
    raise SystemExit(1)
args.out.parent.mkdir(parents=True, exist_ok=True)
with args.out.open("wb") as stream:
    run("exec-out", "run-as", package, "cat", "files/asr-bench/result.jsonl", stdout=stream)

