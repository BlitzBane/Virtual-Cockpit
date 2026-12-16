"""Writes assets/sky/haze_presets.json (4 presets) and assets/sky/sky.json (index of the sky files).

  python3 tools/assets2/sky_haze.py

Colours are art-directed sRGB values (not measured radiances), chosen with the physics in mind:
- Clear air: Rayleigh scattering makes the zenith a saturated blue that darkens with altitude as the air column
  above thins; the horizon is paler because the long horizontal path adds scattered light of all wavelengths.
- Haze (dry aerosol, METAR HZ): Mie scattering by particles comparable to the wavelength is nearly neutral, so the
  horizon turns milky white-grey and the zenith desaturates. Haze is concentrated in the boundary layer, so it
  clears above roughly 3000-10000 ft.
- Smog / smoke (FU, urban pollution): absorbing particles add a brown-yellow cast near the horizon and cut
  visibility further; colour clears above the inversion.
- Maritime (humid sea-salt aerosol, often reported as BR): bluish grey-white horizon, moderate visibility.
Fog distances follow the WMO definition of meteorological optical range (MOR): the distance at which a beam is
attenuated to 5 % (WMO-No. 8, 2018 preliminary edition, Part I chapter 9, eq. 9.6: MOR = ln(1/0.05)/sigma ~ 3/sigma).
So an exponential fog with extinction sigma = 3.0 / visibility_m matches the stated visibility; for linear fog the
presets give fog_start_m = 0.05 x visibility and fog_end_m = visibility.
Visibility values per altitude are representative choices for each air mass (not measurements).
"""
import json
import os

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OUT = os.path.join(ROOT, "assets", "sky")
ALT_FT = [0, 3000, 10000, 40000]


def hx(c):
    return "#%02x%02x%02x" % tuple(int(round(v * 255)) for v in c)


PRESETS = {
    "clear": {
        "description": "Clean, dry air mass (e.g. behind a cold front). Deep blue zenith, pale blue horizon.",
        "metar_hint": "no obscuration; visibility 9999 / 10SM or more",
        "visibility_m": [40000, 60000, 100000, 200000],
        "horizon": [(0.78, 0.86, 0.95), (0.74, 0.84, 0.95), (0.68, 0.80, 0.94), (0.60, 0.74, 0.92)],
        "zenith": [(0.24, 0.45, 0.80), (0.21, 0.41, 0.77), (0.16, 0.33, 0.70), (0.06, 0.15, 0.45)],
    },
    "hazy": {
        "description": "Dry haze in the boundary layer (HZ). Milky horizon, washed-out zenith, clears above the haze top.",
        "metar_hint": "HZ, visibility about 5-8 km (FMH-1 reports HZ only when visibility is below 7 SM)",
        "visibility_m": [8000, 12000, 50000, 150000],
        "horizon": [(0.84, 0.84, 0.82), (0.82, 0.83, 0.83), (0.72, 0.80, 0.90), (0.62, 0.75, 0.91)],
        "zenith": [(0.46, 0.60, 0.78), (0.40, 0.55, 0.77), (0.22, 0.40, 0.72), (0.07, 0.17, 0.47)],
    },
    "smoggy": {
        "description": "Urban smog or smoke (FU) under an inversion. Brown-yellow horizon, low visibility near the ground.",
        "metar_hint": "FU or HZ, visibility about 2-4 km",
        "visibility_m": [3000, 6000, 40000, 120000],
        "horizon": [(0.72, 0.65, 0.54), (0.74, 0.70, 0.62), (0.70, 0.77, 0.86), (0.62, 0.74, 0.90)],
        "zenith": [(0.52, 0.58, 0.66), (0.47, 0.56, 0.68), (0.24, 0.41, 0.70), (0.07, 0.17, 0.47)],
    },
    "maritime": {
        "description": "Humid maritime air with sea-salt aerosol or mist (BR). Bluish grey-white horizon.",
        "metar_hint": "BR or no obscuration near coasts, visibility about 5-10 km",
        "visibility_m": [6000, 10000, 60000, 180000],
        "horizon": [(0.78, 0.84, 0.88), (0.76, 0.83, 0.89), (0.70, 0.80, 0.92), (0.61, 0.75, 0.92)],
        "zenith": [(0.38, 0.55, 0.76), (0.34, 0.51, 0.75), (0.19, 0.37, 0.71), (0.06, 0.16, 0.46)],
    },
}


def main():
    out = {
        "schema": "vc.sky.haze.v1",
        "licence": "CC0-1.0",
        "colour_space": "sRGB, 0-1 floats and hex; interpolate in linear light between altitudes",
        "altitudes_ft": ALT_FT,
        "fog_model": {
            "exponential": "fog factor = 1 - exp(-sigma * d), sigma_per_m = 3.0 / visibility_m (WMO MOR, 5 % transmittance)",
            "linear": "fog_start_m = 0.05 * visibility_m, fog_end_m = visibility_m",
            "source": "WMO-No. 8 (2018 preliminary edition) Part I chapter 9, eq. 9.6",
        },
        "rationale": __doc__.split("\n\n", 2)[2].strip(),
        "presets": {},
    }
    for name, p in PRESETS.items():
        levels = []
        for i, alt in enumerate(ALT_FT):
            v = p["visibility_m"][i]
            levels.append({
                "alt_ft": alt,
                "horizon": [round(c, 3) for c in p["horizon"][i]], "horizon_hex": hx(p["horizon"][i]),
                "zenith": [round(c, 3) for c in p["zenith"][i]], "zenith_hex": hx(p["zenith"][i]),
                "visibility_m": v,
                "fog_start_m": int(round(0.05 * v)), "fog_end_m": v,
                "fog_sigma_per_m": round(3.0 / v, 8),
            })
        out["presets"][name] = {"description": p["description"], "metar_hint": p["metar_hint"], "levels": levels}
    json.dump(out, open(os.path.join(OUT, "haze_presets.json"), "w"), indent=1)

    sky = {
        "schema": "vc.sky.index.v1",
        "licence": "CC0-1.0 except the star data (catalogue facts, see docs/licences/ASSETS2.md)",
        "files": {
            "clouds/clouds.json": "cloud sprite atlases (8 types), rects, world sizes, base anchors",
            "sun.png": {"size": [512, 512], "premultiplied_alpha": True, "disc_radius_px": 40,
                        "angular_diameter_deg": 0.53, "note": "scale the quad so the 40 px disc radius spans 0.265 deg; glow fades to 0 before the edge; additive or premultiplied blend"},
            "moon.png": {"size": [512, 512], "premultiplied_alpha": True, "disc_radius_px": 240,
                         "angular_diameter_deg": 0.52, "note": "full moon, procedural surface (not a real lunar map)"},
            "moon_phases.png": {"size": [4096, 512], "frames": 8, "frame_size": [512, 512], "premultiplied_alpha": True,
                                "order": ["new", "waxing_crescent", "first_quarter", "waxing_gibbous", "full", "waning_gibbous", "last_quarter", "waning_crescent"],
                                "phase_angle_deg": [180, 135, 90, 45, 0, 45, 90, 135],
                                "note": "frame k covers Sun-Moon elongation k*45 deg; lit limb on the right while waxing (northern-hemisphere view); rotate by the parallactic angle at runtime; the unlit part keeps 12 % alpha so it hides stars at night"},
            "stars_equirect.png": {"size": [4096, 2048], "mapping": "u = ra_deg / 360 (RA increases with u), v = (90 - dec_deg) / 180", "frame": "J2000 equatorial", "note": "rotate by local sidereal time and latitude at runtime; fade with sky brightness"},
            "stars.json": "stars brighter than V 5.5: ra_deg, dec_deg, mag, bv_colour",
            "haze_presets.json": "4 haze presets with horizon/zenith colours and fog distances by altitude",
        },
        "decoding_note": "PNGs with premultiplied alpha must be uploaded as-is: on Android decode with BitmapFactory.Options.inPremultiplied = false (or upload raw bytes) so the alpha is not applied twice, then blend with GL_ONE, GL_ONE_MINUS_SRC_ALPHA. Unverified on device.",
    }
    json.dump(sky, open(os.path.join(OUT, "sky.json"), "w"), indent=1)


if __name__ == "__main__":
    main()
