#!/usr/bin/env python3
"""
Extracts a compact rail-only dataset from Translink South East Queensland (SEQ) GTFS zip
for bundling inside the Brisbane Train Widget Android app.

Usage:
    python scripts/generate_rail_assets.py [path/to/SEQ_GTFS.zip] [output_assets_dir]
If no zip path is provided, downloads directly from Translink Open Data.
"""

import csv
import gzip
import io
import json
import os
import struct
import sys
import urllib.request
import zipfile
from collections import defaultdict
from datetime import datetime, timezone, timedelta

SEQ_GTFS_URL = "https://gtfsrt.api.translink.com.au/GTFS/SEQ_GTFS.zip"

LINE_CODE_NAMES = {
    "BD": "Airport",
    "BN": "Beenleigh",
    "BR": "City",
    "CA": "Caboolture",
    "CL": "Cleveland",
    "DB": "Doomben",
    "FG": "Ferny Grove",
    "GY": "Gympie North",
    "IP": "Ipswich",
    "NA": "Nambour",
    "RP": "Redcliffe",
    "RW": "Rosewood",
    "SH": "Shorncliffe",
    "SP": "Springfield",
    "VL": "Gold Coast",
}


def parse_gtfs_time_seconds(t: str) -> int:
    parts = t.strip().split(":")
    if len(parts) != 3:
        return -1
    return int(parts[0]) * 3600 + int(parts[1]) * 60 + int(parts[2])


def short_station_name(name: str) -> str:
    cleaned = name.strip()
    for suffix in (" station", " Station"):
        if cleaned.endswith(suffix):
            cleaned = cleaned[: -len(suffix)].strip()
    return cleaned


def pick_fallback_templates(services: list[dict], trip_counts: dict[str, int]) -> dict[str, list[str]]:
    """
    Pick representative service_ids for weekday (Mon-Thu), friday, saturday, sunday
    by choosing the longest-running / highest-volume calendar entries so offline schedules
    still work gracefully even after the bundled feed's end_date.
    """
    def best_for(mask_check):
        candidates = [s for s in services if mask_check(s["mask"]) and trip_counts.get(s["id"], 0) > 0]
        if not candidates:
            return []
        # Prefer largest date span, then highest trip count
        def score(s):
            d0 = datetime.strptime(s["start"], "%Y%m%d")
            d1 = datetime.strptime(s["end"], "%Y%m%d")
            span = (d1 - d0).days + 1
            return (span, trip_counts.get(s["id"], 0))
        best = max(candidates, key=score)
        return [best["id"]]

    return {
        "weekday": best_for(lambda m: (m & 0b0001111) == 0b0001111),  # Mon-Thu
        "friday": best_for(lambda m: (m & 0b0010000) != 0),
        "saturday": best_for(lambda m: (m & 0b0100000) != 0),
        "sunday": best_for(lambda m: (m & 0b1000000) != 0),
    }


def main():
    zip_path = sys.argv[1] if len(sys.argv) > 1 else None
    out_dir = sys.argv[2] if len(sys.argv) > 2 else os.path.join("app", "src", "main", "assets")
    os.makedirs(out_dir, exist_ok=True)

    if zip_path and os.path.isfile(zip_path):
        print(f"Reading local GTFS zip: {zip_path}")
        zf = zipfile.ZipFile(zip_path, "r")
    else:
        print(f"Downloading GTFS zip from {SEQ_GTFS_URL}...")
        data = urllib.request.urlopen(SEQ_GTFS_URL, timeout=90).read()
        zf = zipfile.ZipFile(io.BytesIO(data), "r")

    # 1. Feed info
    feed_version = ""
    if "feed_info.txt" in zf.namelist():
        with zf.open("feed_info.txt") as f:
            for row in csv.DictReader(io.TextIOWrapper(f, "utf-8-sig")):
                feed_version = row.get("feed_version", "")
                break

    # 2. Rail routes (route_type == 2)
    routes = []
    route_idx_by_id = {}
    with zf.open("routes.txt") as f:
        for r in csv.DictReader(io.TextIOWrapper(f, "utf-8-sig")):
            if r["route_type"] != "2":
                continue
            rshort = r["route_short_name"].strip()
            line_code = rshort[-2:] if len(rshort) >= 4 else rshort[:2]
            line_name = LINE_CODE_NAMES.get(line_code, r["route_long_name"].split(" - ")[-1].strip())
            color = "#" + (r["route_color"].strip() or "1E6BB8").lstrip("#").upper()
            text_color = "#" + (r["route_text_color"].strip() or "FFFFFF").lstrip("#").upper()
            idx = len(routes)
            route_idx_by_id[r["route_id"]] = idx
            routes.append({
                "id": r["route_id"],
                "short": rshort,
                "lineCode": line_code,
                "lineName": line_name,
                "longName": r["route_long_name"].strip(),
                "color": color,
                "textColor": text_color,
            })

    print(f"Extracted {len(routes)} rail routes")

    # 3. Rail trips
    trips = []  # (trip_id, route_idx, service_id, headsign, dir_id)
    trip_idx_by_id = {}
    service_trip_counts = defaultdict(int)
    used_service_ids = set()
    with zf.open("trips.txt") as f:
        for t in csv.DictReader(io.TextIOWrapper(f, "utf-8-sig")):
            r_idx = route_idx_by_id.get(t["route_id"])
            if r_idx is None:
                continue
            tid = t["trip_id"].strip()
            sid = t["service_id"].strip()
            headsign = short_station_name(t.get("trip_headsign", ""))
            dir_id = int(t.get("direction_id", "0") or "0")
            trip_idx_by_id[tid] = len(trips)
            trips.append((tid, r_idx, sid, headsign, dir_id))
            service_trip_counts[sid] += 1
            used_service_ids.add(sid)

    print(f"Extracted {len(trips)} rail trips across {len(used_service_ids)} service_ids")

    if len(trips) > 65535:
        raise ValueError(f"{len(trips)} rail trips exceed the uint16 tripIndex limit of 65535")

    # 4. Calendars & exceptions
    day_cols = ["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"]
    services_by_id = {}
    min_date = "99999999"
    max_date = "00000000"
    with zf.open("calendar.txt") as f:
        for c in csv.DictReader(io.TextIOWrapper(f, "utf-8-sig")):
            sid = c["service_id"].strip()
            if sid not in used_service_ids:
                continue
            mask = 0
            for bit, col in enumerate(day_cols):
                if c.get(col) == "1":
                    mask |= (1 << bit)
            start = c["start_date"].strip()
            end = c["end_date"].strip()
            min_date = min(min_date, start)
            max_date = max(max_date, end)
            services_by_id[sid] = {
                "id": sid,
                "mask": mask,
                "start": start,
                "end": end,
                "added": [],
                "removed": [],
            }

    if "calendar_dates.txt" in zf.namelist():
        with zf.open("calendar_dates.txt") as f:
            for cd in csv.DictReader(io.TextIOWrapper(f, "utf-8-sig")):
                sid = cd["service_id"].strip()
                if sid not in used_service_ids:
                    continue
                date_str = cd["date"].strip()
                min_date = min(min_date, date_str)
                max_date = max(max_date, date_str)
                if sid not in services_by_id:
                    services_by_id[sid] = {
                        "id": sid,
                        "mask": 0,
                        "start": date_str,
                        "end": date_str,
                        "added": [],
                        "removed": [],
                    }
                if cd["exception_type"] == "1":
                    services_by_id[sid]["added"].append(date_str)
                elif cd["exception_type"] == "2":
                    services_by_id[sid]["removed"].append(date_str)

    services = sorted(services_by_id.values(), key=lambda s: s["id"])
    service_idx_by_id = {s["id"]: idx for idx, s in enumerate(services)}
    fallback_templates = pick_fallback_templates(services, service_trip_counts)

    # 5. Stops (load all so we can map platform -> parent station)
    raw_stops = {}
    with zf.open("stops.txt") as f:
        for s in csv.DictReader(io.TextIOWrapper(f, "utf-8-sig")):
            raw_stops[s["stop_id"].strip()] = s

    # 6. Collect rail stop_times grouped by parent station
    station_deps = defaultdict(list)  # parent_id -> list of (dep_sec, trip_idx, plat_str)
    rail_platform_ids = set()
    used_parent_ids = set()
    skipped_final = 0
    with zf.open("stop_times.txt") as f:
        reader = csv.DictReader(io.TextIOWrapper(f, "utf-8-sig"))
        for st in reader:
            t_idx = trip_idx_by_id.get(st["trip_id"].strip())
            if t_idx is None:
                continue
            stop_id = st["stop_id"].strip()
            srow = raw_stops.get(stop_id)
            if not srow:
                continue
            parent_id = (srow.get("parent_station") or "").strip() or stop_id
            rail_platform_ids.add(stop_id)
            used_parent_ids.add(parent_id)
            # Only keep pickup stops (pickup_type != 1 means passengers can board)
            pickup_type = (st.get("pickup_type") or "0").strip()
            if pickup_type == "1":
                skipped_final += 1
                continue
            dep_str = (st.get("departure_time") or st.get("arrival_time") or "").strip()
            dep_sec = parse_gtfs_time_seconds(dep_str)
            if dep_sec < 0:
                continue
            plat = (srow.get("platform_code") or "").strip()
            station_deps[parent_id].append((dep_sec, t_idx, plat))

    print(f"Collected stop_times across {len(used_parent_ids)} stations, {len(rail_platform_ids)} platforms (skipped {skipped_final} drop-off-only)")

    # Build sorted stations list
    stations = []
    for pid in sorted(used_parent_ids):
        if not pid or not all(c.isalnum() or c in "_-" for c in pid):
            raise ValueError(f"Invalid station filename: {pid!r}")
        prow = raw_stops[pid]
        full_name = prow["stop_name"].strip()
        stations.append({
            "id": pid,
            "name": short_station_name(full_name),
            "fullName": full_name,
            "lat": round(float(prow.get("stop_lat") or 0), 6),
            "lon": round(float(prow.get("stop_lon") or 0), 6),
        })
    stations.sort(key=lambda s: s["name"].lower())
    station_idx_by_id = {s["id"]: idx for idx, s in enumerate(stations)}

    # Build platform map: stop_id -> [stationIdx, platformCode]
    platforms = {}
    for sid in sorted(rail_platform_ids):
        srow = raw_stops[sid]
        parent_id = (srow.get("parent_station") or "").strip() or sid
        st_idx = station_idx_by_id[parent_id]
        plat = (srow.get("platform_code") or "").strip()
        platforms[sid] = [st_idx, plat]

    # Platform code -> compact uint8 index
    plat_codes = sorted({p[1] for p in platforms.values()} | {""})
    plat_idx_by_code = {c: i for i, c in enumerate(plat_codes)}

    # Write rail_meta.json
    tz = timezone(timedelta(hours=10))
    meta = {
        "generatedAt": datetime.now(tz).isoformat(timespec="seconds"),
        "feedVersion": feed_version,
        "minDate": min_date,
        "maxDate": max_date,
        "stations": stations,
        "platforms": platforms,
        "platformCodes": plat_codes,
        "routes": routes,
        "services": services,
        "fallbackTemplates": fallback_templates,
    }
    meta_path = os.path.join(out_dir, "rail_meta.json")
    with open(meta_path, "w", encoding="utf-8") as f:
        json.dump(meta, f, separators=(",", ":"))
    print(f"Wrote {meta_path}: {os.path.getsize(meta_path):,} bytes")

    # Write rail_trips.tsv (plain UTF-8; APK deflate compresses it cleanly and avoids AAPT2 .gz stripping)
    trips_path = os.path.join(out_dir, "rail_trips.tsv")
    with open(trips_path, "w", encoding="utf-8", newline="\n") as f:
        for tid, r_idx, sid, headsign, dir_id in trips:
            s_idx = service_idx_by_id[sid]
            clean_hs = headsign.replace("\t", " ").replace("\n", " ")
            f.write(f"{tid}\t{r_idx}\t{s_idx}\t{dir_id}\t{clean_hs}\n")
    print(f"Wrote {trips_path}: {os.path.getsize(trips_path):,} bytes")

    # Write per-station binary departure files in assets/stations/<idx>.bin (or .gz)
    # Wait: storing a single indexed binary archive rail_departures.bin + offsets in meta
    # is faster on Android AssetManager AND cleaner!
    # Each entry = 7 bytes? Actually 8 bytes: uint32 dep_sec (0..120000), uint24/uint16? Wait: 17214 trips fits in uint16 (0..65535)!
    # So each departure = 4 bytes (dep_sec: uint32 LE) + 2 bytes (trip_idx: uint16 LE) + 1 byte (plat_idx: uint8) = 7 bytes!
    # Wait: storing raw bytes per station inside assets/schedules/<station_id>.bin.gz lets Android load ONLY 1 station in <2ms!
    # Let's check size of a single gzipped blob vs per-station files.
    sched_dir = os.path.join(out_dir, "schedules")
    os.makedirs(sched_dir, exist_ok=True)
    total_sched_bytes = 0
    for st in stations:
        sid = st["id"]
        deps = station_deps[sid]
        deps.sort(key=lambda x: x[0])
        buf = bytearray()
        buf.extend(struct.pack("<I", len(deps)))
        for dep_sec, t_idx, plat in deps:
            p_idx = plat_idx_by_code.get(plat, 0)
            # dep_sec fits in uint32, t_idx fits in uint16 (<65535), p_idx fits in uint8
            buf.extend(struct.pack("<IHB", dep_sec, t_idx, p_idx))
        out_file = os.path.join(sched_dir, f"{sid}.bin")
        with open(out_file, "wb") as f:
            f.write(buf)
        total_sched_bytes += len(buf)
    print(f"Wrote {len(stations)} station files in {sched_dir}: {total_sched_bytes:,} bytes total (APK compresses deflate automatically!)")
    print(f"Sample station: Central (place_censta) has {len(station_deps['place_censta'])} total scheduled departures across all calendars")


if __name__ == "__main__":
    main()
