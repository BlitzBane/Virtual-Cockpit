"""Rebuild assets/kit/manifest.json (schema version 2, extended for assets2).

* keeps every existing grok/assets entry (the app's SceneryKit reads id, category, lod0.path, lod1.path and
  design_origin_m, which are unchanged) and adds the assets2 fields: tris_lod0, tris_lod1, bytes, attach_points_m,
  parts, tags (OSM key=value), budget_class; the old free-form tags move to "keywords";
* replaces all section 6 (category airport2) entries with fresh ones from build_airport2.py;
* re-measures tris/bytes from the files on disk. Idempotent.

  python3 tools/assets2/update_manifest.py           (normally run by build_section6.py)
CC0 1.0 - original work for Virtual Cockpit.
"""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(__file__))
import validate  # noqa: E402

ROOT = validate.ROOT
KIT = validate.KIT
MANIFEST = validate.MANIFEST

LEGACY = {  # id: (OSM tags, budget_class)
    "atc_radar_dome": (["man_made=tower", "tower:type=radar"], "structure"),
    "cargo_shed": (["building=warehouse"], "structure"),
    "control_tower_a": (["aeroway=tower"], "structure"),
    "control_tower_b": (["aeroway=tower"], "structure"),
    "fuel_farm_tank": (["man_made=storage_tank"], "structure"),
    "hangar_large": (["aeroway=hangar", "building=hangar"], "structure"),
    "hangar_small": (["aeroway=hangar", "building=hangar"], "structure"),
    "jetbridge_rotunda": (["aeroway=jet_bridge"], "structure"),
    "jetbridge_cab": ([], "structure"),
    "jetbridge_tunnel_a": ([], "structure"),
    "jetbridge_tunnel_b": ([], "structure"),
    "terminal_corner": (["aeroway=terminal"], "structure"),
    "terminal_glass_facade": (["aeroway=terminal"], "structure"),
    "terminal_pier_end": (["aeroway=terminal"], "structure"),
    "terminal_straight": (["aeroway=terminal"], "structure"),
    "approach_light": (["aeroway=navigationaid", "navigationaid=als"], "legacy"),
    "bus": ([], "prop"),
    "fuel_truck": ([], "legacy"),
    "ils_localizer_array": ([], "structure"),
    "papi_unit": (["aeroway=navigationaid", "navigationaid=papi"], "prop"),
    "runway_edge_light": (["aeroway=navigationaid", "navigationaid=rwe"], "prop"),
    "stairs_truck": ([], "legacy"),
    "threshold_light": (["aeroway=navigationaid", "navigationaid=rwt"], "prop"),
    "tug": ([], "legacy"),
    "windsock": (["aeroway=windsock"], "structure"),
    "roof_flat_parapet": (["roof:shape=flat"], "roof"),
    "roof_gable": (["roof:shape=gabled"], "roof"),
    "roof_hip": (["roof:shape=hipped"], "roof"),
    "tree_broadleaf": (["natural=tree", "leaf_type=broadleaved"], "tree"),
    "tree_conifer": (["natural=tree", "leaf_type=needleleaved"], "tree"),
    "tree_palm": (["natural=tree", "leaf_type=palm"], "tree"),
    "tree_shrub": (["natural=shrub"], "tree"),
}
LEGACY_PARTS = {"jetbridge_rotunda": ["jetbridge_tunnel_a", "jetbridge_tunnel_b", "jetbridge_cab"]}

SCHEMA_DOC = {
    "paths": "lod0.path, lod1.path, atlas, night_atlas and impostor.path are relative to assets/kit/",
    "id, category, type, notes": "as in grok/assets",
    "lod0 / lod1": "objects {path, tris, bytes} (kept as objects so the shipped SceneryKit.kt loader keeps working)",
    "tris_lod0 / tris_lod1": "measured triangle counts (same as lod0.tris / lod1.tris)",
    "bytes": "measured lod0 + lod1 file bytes (per-LOD bytes are in lod0.bytes / lod1.bytes)",
    "footprint_m": "[width along X, depth along Z] of the LOD0 bounding box, metres",
    "height_m": "LOD0 bounding-box height, metres",
    "attach_points_m": "{name: [x, y, z]} in the asset's own coordinates (metres)",
    "parts": "ids of separate moving-part files that belong to this asset; each part has is_part=true and parent=<id>",
    "tags": "OSM tags (key=value) the asset represents; empty when no established tag exists",
    "keywords": "free-form descriptive tags (grok/assets 'tags' field before assets2)",
    "budget_class": "structure / roof: LOD0 <= 1500 tris; prop / tree: LOD0 <= 300; legacy: grok/assets item built under the old 1500 rule (flagged by the validator); LOD1 <= 25 % of LOD0 for all",
    "anchor": "ground_center: origin at the LOD0 footprint centre on the ground (min y = 0). pivot: origin at the part's own pivot (see 'pivot'); every LOD0 still has min y = 0",
    "is_part / parent / pivot": "moving parts are separate files whose origin is their pivot",
    "tileable_axis / segment_length_m": "tileable assets: lay copies every segment_length_m along tileable_axis (+X or +Z); both end planes carry the same vertex profile (validator-checked). attach next_segment_origin = the next copy's origin",
    "deck_height_m / deck_width_m / clearance_m": "bridge spans: road-deck top height above the asset origin, deck width, height of the deck underside",
    "crest_height_m / upstream_face": "dam_wall_segment: crest height and the reservoir-side face",
    "rotation_axis / rotation_range_deg": "moving parts: local axis (right hand) through the pivot and the allowed angle range",
    "assembly": "name of the entry in the top-level assemblies object that explains how root and parts fit together",
    "hub_height_m / rotor_diameter_m": "wind turbine dimensions in metres",
    "osm_mapping": "document with the OSM tag -> asset -> scale rule -> minimum footprint table (section 3 landmarks)",
}


def measure(path):
    st, probs = validate.glb_stats(os.path.join(KIT, path))
    return st


def main(new_entries):
    man = json.load(open(MANIFEST, encoding="utf-8"))
    old = [a for a in man["assets"] if a.get("category") != "airport2"]
    for a in old:
        tags, cls = LEGACY.get(a["id"], (None, None))
        if "keywords" not in a:
            a["keywords"] = a.get("tags", [])
        if tags is not None:
            a["tags"] = tags
            a["budget_class"] = cls
        a.setdefault("attach_points_m", {})
        a["parts"] = LEGACY_PARTS.get(a["id"], a.get("parts", []))
        for par, kids in LEGACY_PARTS.items():
            if a["id"] in kids:
                a["is_part"] = True
                a["parent"] = par
        for lod in ("lod0", "lod1"):
            st = measure(a[lod]["path"])
            a[lod]["tris"], a[lod]["bytes"] = st["tris"], st["bytes"]
        a["tris_lod0"], a["tris_lod1"] = a["lod0"]["tris"], a["lod1"]["tris"]
        a["bytes"] = a["lod0"]["bytes"] + a["lod1"]["bytes"]
    man["assets"] = old + new_entries
    man["assets2_schema"] = SCHEMA_DOC
    man["lod_rules"] = {"lod0_max_tris": 1500, "prop_lod0_max_tris": 300, "tree_lod0_max_tris": 300, "lod1_max_fraction_of_lod0": 0.25}
    man.setdefault("atlases", {})
    man["atlases"]["airport2"] = {
        "image": "atlas/airport2.png", "night_image": "atlas/airport2_night.png", "rects": "atlas/airport2.json",
        "rect_format": "{name: {x, y, w, h}} in pixels, top-left origin, 2048 x 2048", "padding_px": 4,
        "emissive_regions": ["headlights", "jb_cab_side", "jb_rotunda_side", "jb_tunnel_side", "lens_amber", "lens_green",
                             "lens_red", "lens_white", "sign_face_blank", "stand_sign_blank", "stop_board_face"],
        "night_note": "Same layout as the day atlas, black except lit areas; add it on top of the lit day colour at night.",
        "normal_maps": "none for this category",
    }
    man["atlases"]["sign_font"] = {
        "image": "atlas/sign_font.png", "night_image": "atlas/sign_font_night.png", "glyphs": "atlas/sign_font.json",
        "schemes": ["mandatory", "location", "direction"], "padding_px": 4,
        "note": "Glyph atlas for taxiway / stand signs; glyph JSON per scheme is {char: {x, y, w, h, advance}} in pixels.",
    }
    man.setdefault("data", {})
    man["data"]["approach_lights"] = {
        "index": "../../data/approach_lights/index.json",
        "note": "Repo-root data/ (not shipped under assets/). Light positions per system in runway coordinates; render each light with "
                "airport2/als_light_fixture (or als_light_bar for barrettes).",
    }
    man.setdefault("assemblies", {})
    man["assemblies"]["jet_bridge_2"] = {
        "root": "jb2_rotunda",
        "parts": ["jb2_tunnel_outer", "jb2_tunnel_inner", "jb2_cab", "jb2_bogie", "jb2_column_sleeve"],
        "steps": [
            "Place jb2_rotunda at the gate (origin on the ground at the column axis). Yaw R about +Y aims the bridge.",
            "jb2_tunnel_outer origin at rotunda attach tunnel_outer_pivot; apply yaw R and pitch P about the local X axis.",
            "jb2_tunnel_inner origin inside the outer tunnel at any point between its attach inner_rear_retracted and inner_rear_extended (outer-local), same rotation.",
            "jb2_cab origin at inner attach cab_joint; cab yaw C about +Y (relative), keep it level (undo the pitch).",
            "jb2_bogie on the ground directly below inner attach bogie_mount (wheels on the apron), yaw toward the drive direction.",
            "jb2_column_sleeve origin at bogie_mount - [0, 2.52, 0] (world vertical), so its plate meets the tunnel underside.",
        ],
    }
    with open(MANIFEST, "w", encoding="utf-8") as f:
        json.dump(man, f, indent=1, ensure_ascii=False)
        f.write("\n")
    return man


if __name__ == "__main__":
    import build_airport2
    m = main(build_airport2.entries())
    print("manifest: %d assets" % len(m["assets"]))
