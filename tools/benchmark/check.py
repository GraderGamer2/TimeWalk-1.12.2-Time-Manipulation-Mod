"""Validate full pack runs or summarize recorder timings from comparable console logs."""

import argparse
from pathlib import Path
import re
from statistics import median
import sys


def validate(text):
    def require(pattern):
        match = re.search("^" + pattern, text, re.MULTILINE)
        if not match:
            raise ValueError("Missing or failed check " + pattern)
        return match

    for mode, steps in [("STOPPED", 0), ("SLOWED", 6), ("ACCELERATED", 40)]:
        require(rf"{mode} steps={steps} expected={steps}$")
    require("timed stop end=NORMAL")
    for scenario, entity in [("vanilla", "EntityPig"), ("modded", "MoCEntityBunny")]:
        row = require(rf"{scenario} prepare=[1-9]\d* play=[1-9]\d* end=NORMAL restored={entity}.*").group()
        for field in ["fire=minecraft:fire", "edit=minecraft:grass", "item=null", "inventory=3xitem.apple",
                      "name=before", "data=17"]:
            if field not in row:
                raise ValueError(f"{scenario} did not restore {field}")
    require("vanilla .*fireScheduled=true")
    require("mob available=true")
    require("campfire available=true")
    require("returned=true campfire=minecraft:air scheduled=false")
    require("heater available=true")
    temp = require(r"heater=.* thirst=20 temperature=(-?\d+)").group(1)
    require("thirst changed=6 temperature=7")
    require(f"after rewind temperature={temp} thirst=20$")
    require(r"heater restored=.*TileEntityTemperature.* stored=123 thirst=20 play=[1-9]")
    for key in ("ledger", "mocreatures", "advancedRocketryWirelessNetworks"):
        require(rf"{key} available=false reason=timewalk\.history\.external\nrecovered=true")
    require("dead pig removed=true")
    require("revived=true counts=9,5 play=[1-9]")
    require("client revived=true deathTime=0")
    require("mined=true drop=true damage=1")
    require(r"travel=48\.0 loaded=\d+->\d+ new=[1-9]\d* tracked=true")
    require("mining restored=true damage=0 dropGone=true returned=true play=[1-9]")
    require("frozen pending=[1-9]")
    require("frozen restored=true clearedInPlayback=true play=[1-9]")


def read(path, measure_only):
    raw = path.read_text(encoding="utf-8", errors="replace")
    text = "\n".join(line.split("TWTEST ", 1)[1].strip() for line in raw.splitlines() if "TWTEST " in line)
    if any(failure in raw for failure in ("TWTEST FAIL", "TimeWalk discarded an incomplete snapshot",
                                         "TimeWalk disabled rewind", "Crash or timeout")):
        raise ValueError("Probe or recording failed")
    samples = re.findall(r"record ns median=(\d+) p95=(\d+) cpu=(\d+) B/op=(\d+) n=1600 entities=25 tiles=32", text)
    if len(samples) != 1:
        raise ValueError("Expected one complete 1600-sample run with 25 entities and 32 tiles")
    if not measure_only:
        validate(text)
    return tuple(map(int, samples[0]))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--measure-only", action="store_true", help="Read timing results without gameplay checks")
    parser.add_argument("logs", type=Path, nargs="+")
    args = parser.parse_args()
    rows = []
    print("run wall_ns p95_ns cpu_ns bytes_per_call")
    for path in args.logs:
        try:
            row = read(path, args.measure_only)
        except (ValueError, OSError) as error:
            print(path.name, error, file=sys.stderr)
            return 1
        print(path.name, *row)
        rows.append(row)
    print("median", *(median(column) for column in zip(*rows)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
