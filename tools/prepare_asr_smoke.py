"""Extract a fixed Russian FLEURS smoke test and add digital silence."""
import argparse
import io
import json
from pathlib import Path
import tarfile

import numpy
import soundfile

SAMPLE_IDS = [
    "13632175593719991398.wav", "4573705590156444548.wav", "6640574236129932707.wav",
    "10669014641440041936.wav", "7856152970092989014.wav", "518776252680975054.wav",
]

def prepare(metadata, audio, output):
    selected = set(SAMPLE_IDS)
    references = {}
    for line in metadata.read_text(encoding="utf-8-sig").splitlines():
        columns = line.split("\t")
        if len(columns) >= 4 and columns[1] in selected:
            references[columns[1]] = columns[2]
    output.mkdir(parents=True, exist_ok=True)
    manifest = {}
    with tarfile.open(audio, mode="r|gz") as archive:
        for member in archive:
            name = Path(member.name).name
            if not member.isfile() or name not in selected:
                continue
            with archive.extractfile(member) as track:
                data, rate = soundfile.read(io.BytesIO(track.read()), dtype="float32")
            if rate != 16000 or data.ndim != 1:
                raise ValueError(f"{name}: expected mono 16 kHz audio")
            pcm = (numpy.clip(data, -1, 32767 / 32768) * 32768).astype("<i2").tobytes()
            sample = f"fleurs-{SAMPLE_IDS.index(name):02}.pcm"
            (output / sample).write_bytes(pcm)
            manifest[sample] = dict(reference=references[name], seconds=len(pcm) / 32000,
                                    kind="general speech", source=name)
            if len(manifest) == len(SAMPLE_IDS):
                break
    if len(manifest) != len(SAMPLE_IDS):
        raise ValueError("The fixed FLEURS utterances were not all found.")
    (output / "silence-60s.pcm").write_bytes(bytes(60 * 32000))
    manifest["silence-60s.pcm"] = dict(reference="", seconds=60, kind="digital silence")
    (output / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")

if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("metadata", type=Path)
    cli.add_argument("audio", type=Path)
    cli.add_argument("output", type=Path)
    args = cli.parse_args()
    prepare(args.metadata, args.audio, args.output)

