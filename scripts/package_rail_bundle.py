"""Build a reproducible rail bundle and its release manifest in the working directory."""

import hashlib
import json
import sys
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo


def package(assets: Path, bundle_url: str):
    meta = json.loads((assets / "rail_meta.json").read_text(encoding="utf-8"))
    # Keep wall-clock time and publisher version out of the schedule hash.
    generated_at = meta.pop("generatedAt")
    meta.pop("feedVersion", None)
    trips = assets / "rail_trips.tsv"
    if not meta["stations"] or not meta["services"] or not trips.stat().st_size:
        raise ValueError("Empty rail schedule")

    bundle = Path("rail_bundle.zip")
    with ZipFile(bundle, "w") as archive:
        # ZipInfo defaults to a fixed timestamp, independent of filesystem mtimes.
        archive.writestr(ZipInfo("rail_meta.json"), json.dumps(meta, separators=(",", ":")), ZIP_DEFLATED)
        archive.writestr(ZipInfo(trips.name), trips.read_bytes(), ZIP_DEFLATED)
        for station in meta["stations"]:
            name = f"schedules/{station['id']}.bin"
            archive.writestr(ZipInfo(name), (assets / name).read_bytes(), ZIP_DEFLATED)

    manifest = {
        "schemaVersion": 1,
        "sha256": hashlib.sha256(bundle.read_bytes()).hexdigest(),
        "sizeBytes": bundle.stat().st_size,
        "generatedAt": generated_at,
        "minDate": meta["minDate"],
        "maxDate": meta["maxDate"],
        "bundleUrl": bundle_url,
    }
    Path("manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    package(Path(sys.argv[1]), sys.argv[2])
