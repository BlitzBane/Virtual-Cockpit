"""Rebuild the whole scenery kit (atlases, every .glb, manifest) and validate it.

  blender -b --factory-startup --python tools/assets/build_all.py            # build + validate
  blender -b --factory-startup --python tools/assets/build_all.py -- --previews   # + QA contact sheets

Exits non-zero if any asset is over budget or validation fails.
CC0 1.0 - see assets/kit/LICENSE.
"""
import glob
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import build_airport  # noqa: E402
import build_airside  # noqa: E402
import build_city  # noqa: E402
import build_nature  # noqa: E402
import validate  # noqa: E402
from common import CATEGORIES, KIT, script_args  # noqa: E402


def main():
    args = script_args()
    t0 = time.time()
    for cat in CATEGORIES:
        for f in glob.glob(os.path.join(KIT, cat, "*.glb")):
            os.remove(f)
    man = os.path.join(KIT, "manifest.json")
    if os.path.exists(man):
        os.remove(man)
    for mod in (build_airport, build_airside, build_city, build_nature):
        print("=== building", mod.CAT)
        mod.main()
    if "--previews" in args:
        import render_previews
        sys.argv = [sys.argv[0], "--"] + [a for a in args if a != "--previews"]
        render_previews.main()
    print("=== validating")
    validate.main(list(CATEGORIES))
    if validate.errors:
        print("BUILD FAILED: %d validation error(s)" % len(validate.errors))
        sys.exit(1)
    print("BUILD OK in %.0f s" % (time.time() - t0))
    sys.exit(0)


if __name__ == "__main__":
    main()
