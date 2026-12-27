from pathlib import Path
import argparse
import hashlib
import json
import subprocess
from urllib.parse import quote
import numpy
import soundfile
from scipy.signal import resample_poly
from math import gcd

cli = argparse.ArgumentParser(description="Prepare the three licensed Wikimedia ASR smoke samples.")
cli.add_argument("out", type=Path)
directory = cli.parse_args().out
directory.mkdir(parents=True, exist_ok=True)
samples = [
    ("snow", "LL-Q7737 (rus)-Irina (Нейшлотский)-Снегирь.wav", "снегирь", "39340", "Irina / Нейшлотский", "https://creativecommons.org/publicdomain/zero/1.0/"),
    ("jackdaw", "Ru-галка.ogg", "галка", "37300", "The Shtooka Project", "https://creativecommons.org/licenses/by/2.0/fr/"),
    ("parus-field", "Parus major song.ogg", "", None, "Vladimir Yu. Arkhipov / Arkhivov", "https://creativecommons.org/licenses/by-sa/3.0/"),
]
manifest = {}
for tag, title, words, taxon, author, license in samples:
    article = "https://commons.wikimedia.org/wiki/File:" + quote(title.replace(" ", "_"))
    filename = title.replace(" ", "_")
    directory_hash = hashlib.md5(filename.encode()).hexdigest()
    url = f"https://upload.wikimedia.org/wikipedia/commons/{directory_hash[0]}/{directory_hash[:2]}/{quote(filename)}"
    original = directory / (tag + Path(filename).suffix)
    if not original.is_file():
        subprocess.run(["curl", "-fLsS", "--max-time", "25", "-A", "RU-BIRDS-ASR-Experiment/1.0", url,
                        "-o", str(original)], check=True)
    data, rate = soundfile.read(original, dtype="float32", always_2d=True)
    ratio = gcd(16000, rate)
    audio = resample_poly(data.mean(axis=1), 16000 // ratio, rate // ratio)
    if words:
        audio = numpy.pad(audio, (3200, 9600))
    pcm = (numpy.clip(audio, -1, 32767/32768) * 32768).astype("<i2").tobytes()
    name = f"commons-{tag}.pcm"
    (directory / name).write_bytes(pcm)
    manifest[name] = dict(reference=words, seconds=len(pcm) / 32000, kind="spoken species" if taxon else "no speech",
                          condition="isolated word" if taxon else "field recording", source=article,
                          observations=[dict(code=taxon, count=1)] if taxon else [], author=author, license=license)
(directory / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")

