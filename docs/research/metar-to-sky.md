# METAR to sky: cloud sprites, layers and fog (assets2 section 4)

How Virtual Cockpit can turn a decoded METAR into the sky assets in `assets/sky/`. The METAR rules below come from
the cited documents. The rendering choices (sprite type, density, thickness, fog curve) are design decisions and are
labelled **[design]**. Anything that should be checked further is labelled **[unverified]**.

## Sources (all fetched 2026-12-16)

| Key | Document | URL |
|---|---|---|
| AC45 | FAA AC 00-45H, Aviation Weather Services, Change 2 (3/6/19) | https://www.faa.gov/documentLibrary/media/Advisory_Circular/AC_00-45H_Chg_2.pdf |
| AC6 | FAA AC 00-6B, Aviation Weather (8/23/16) | https://www.faa.gov/documentLibrary/media/Advisory_Circular/AC_00-6B.pdf |
| FMH1 | Federal Meteorological Handbook No. 1, Surface Weather Observations and Reports, FCM-H1-2019 (NOAA / OFCM) | https://www.icams-portal.gov/resources/ofcm/fmh/FMH1/fmh1_2019.pdf |
| WMO8 | WMO-No. 8, Guide to Instruments and Methods of Observation, Part I chapter 9 Measurement of visibility (2018 preliminary edition) | https://old.wmo.int/extranet/pages/prog/www/IMOP/publications/CIMO-Guide/Prelim_2018_ed/8_I_9_en_MR_clean.pdf |

ICAO Annex 3 and the WMO Manual on Codes were **not** consulted (no open copy was fetched), so this note relies on
the US documents. METAR code forms are internationally aligned, but metric thresholds such as the 1,000 m fog limit
are not cited here **[unverified for ICAO wording]**.

## 1. What the METAR gives

- **Cover amount** (AC45 3.1.5.9, Table 3-3): FEW = 1/8-2/8 (any amount under 1/8 is also FEW), SCT = 3/8-4/8,
  BKN = 5/8-7/8, OVC = 8/8, VV = vertical visibility into a surface-based obscuration (counts as 8/8). SKC means
  an observer saw no layers; CLR (automated stations) means no layers detected **at or below 12,000 ft**.
- **Base height**: feet above ground level, three digits in hundreds of feet. Reported to the nearest 100 ft up to
  5,000 ft, 500 ft from 5,001-10,000 ft and 1,000 ft above 10,000 ft (AC45 Table 3-4).
- Amounts are **summations**: a higher layer's amount includes the layers below it (AC45 Figure 3-4). To get the
  amount of a layer on its own, subtract the amount of the layer below.
- **Ceiling**: the lowest BKN or OVC layer, or VV when the sky is totally obscured (AC45 3.1.5.9).
- **CB / TCU**: appended to the layer at manual stations, e.g. SCT015TCU, OVC010CB (AC45 3.1.5.9).
- **Tops are not reported** in METAR, so layer thickness is always a modelling assumption.
- **Obscurations** (FMH1 8.3.2; AC45 3.1.5.8.5): BR mist = visibility < 7 SM and >= 5/8 SM; FG fog = surface-based,
  visibility < 5/8 SM; HZ haze = dry particles (FMH1 reports present weather only when visibility < 7 SM);
  FU smoke. AC45 5.13.2.7.3 (TAF fog forecast) adds MIFG shallow fog, BCFG patches and PRFG partial fog.

## 2. Cloud type from the report

Height bands for a temperate region (AC6 Table 13-2, approximate bases above the surface): low clouds from the
surface to 6,500 ft, middle 6,500-23,000 ft, high 16,500-40,000 ft. The bands overlap and change with latitude:
in the tropics the high band is 20,000-60,000 ft. India is mostly tropical, so use the tropical row there **[design]**.

| METAR layer | Sprite atlas (`clouds.json`) | Rule |
|---|---|---|
| any amount + CB | `cumulonimbus` | CB always wins. One Cb sprite per CB cell; SCT/BKN CB = 1-3 cells inside the visible radius **[design]** |
| any amount + TCU | `towering_cumulus` | Cu congestus (AC6 13.4.3.1) |
| FEW/SCT, base below 6,500 ft | `cumulus` by day over land, `stratocumulus` at night or over sea **[design]** | METAR does not separate Cu from Sc; time of day and surface decide |
| BKN, base below 6,500 ft | `stratocumulus` billboards plus a translucent layer quad at the base **[design]** | Sc is "predominantly stratiform ... layer or patch" (AC6 13.4.3.2) |
| OVC, base below 2,000 ft | `stratus` layer quad (edges with `stratus` billboards) | St is "a gray layer with a fairly uniform base" (AC6 13.4.3.3) |
| OVC, base 2,000-6,500 ft | `stratocumulus` layer **[design]** | |
| BKN/OVC, middle band | `altostratus` layer quad | As/Ac are middle clouds (AC6 13.4.2). No altocumulus atlas: use `stratocumulus` sprites at half size for SCT middle layers **[design]** |
| FEW/SCT/BKN, high band | `cirrus` | Ci, Cc and Cs are high clouds (AC6 13.4.1) |
| VV | `fog_bank` billboards plus volumetric fog from the ground up to the VV height | VV is the ceiling in a total obscuration (AC45 3.1.5.9) |
| CLR (automated) | nothing below 12,000 ft; optionally a few `cirrus` sprites **[design]** | CLR says nothing about layers above 12,000 ft |

## 3. Density (sprites per area) **[design]**

Target sky fraction = mid-point of the okta range for that layer on its own (after removing the summation):
FEW 0.19 (1.5/8), SCT 0.44 (3.5/8), BKN 0.75 (6/8), OVC 1.0. Number of sprites in a ring of area A around the
aircraft = fraction x A / (sprite footprint), with footprint = world_w x world_w x 0.6. Jitter positions with
blue-noise (Poisson-disc) sampling so gaps stay readable. From BKN up, add a horizontal layer quad (alpha 0.5 for
BKN, 0.9 for OVC) under the billboards so the sky does not show through overcast.

## 4. Layer thickness (cloud tops) **[design, unverified]**

METAR has no tops, so these are defaults to adjust from PIREPs, TAF/forecast data or soundings when available:

| Type | Default thickness | Note |
|---|---|---|
| Cu (FEW/SCT) | 1,500-3,000 ft | scale `cumulus` sprite height (800 m default) |
| TCU | top 15,000-25,000 ft AGL | |
| CB | top at the tropopause | 36,089 ft pressure altitude in the standard atmosphere (AC6 1.4, Table 1-2); AC6 notes cumuliform tops "can reach over 60,000 feet" |
| Sc | 1,000-2,000 ft | |
| St | 500-1,500 ft | |
| As | 3,000-6,000 ft | translucent layer, alpha 0.6-0.9 |
| Ci | thin, translucent | draw as a layer quad, no thickness |

## 5. Visibility and fog distance

WMO8 9.1.1 defines the meteorological optical range (MOR) as the path length over which a light beam is attenuated
to 5 % (eq. 9.6: MOR = ln(1/0.05) / sigma, about 3 / sigma). So for reported visibility V (metres):

- exponential fog: fog factor = 1 - exp(-sigma x d), sigma = 3.0 / V, so an object at distance V shows 5 % contrast.
- linear fog (cheaper): start = 0.05 x V, end = V **[design]**.

| METAR | Haze preset (`haze_presets.json`) | Fog | Sprites |
|---|---|---|---|
| no obscuration, visibility 10 km or more (9999 / 10SM) | `clear` | sigma = 3 / max(V, preset value) | none |
| HZ | `hazy` | sigma = 3 / V | none |
| FU | `smoggy` | sigma = 3 / V | none |
| BR (5/8 SM <= V < 7 SM) | `maritime` near coasts, otherwise `hazy` **[design]** | sigma = 3 / V | none |
| FG (V < 5/8 SM) | `maritime` colours at 0 ft | sigma = 3 / V near the ground, fading out above the fog top (VV, or 300-600 ft when no VV) **[design]** | `fog_bank` billboards at the fog edge |
| MIFG / BCFG / PRFG | preset from the rest of the report | only in shallow or patchy volumes | `fog_bank` patches on the ground |

Above the haze or fog top, blend the preset level colours and visibility to the next altitude row
(0 / 3,000 / 10,000 / 40,000 ft) in linear light.

## 6. Example

`METAR VOMM 160530Z 27008KT 4000 HZ FEW018 SCT100 BKN250` (an illustrative report, not a real observation):
visibility 4,000 m with haze gives the `hazy` preset and sigma = 0.00075 /m (fog end 4,000 m, start 200 m).
FEW018 gives `cumulus` (daytime, over land) at 1,800 ft AGL, about 19 % cover, tops about 4,500 ft.
SCT100 sits in the middle band, so `stratocumulus` at half size (no Ac atlas) covers about 25 % on its own
(3.5/8 minus 1.5/8). BKN250 is in the high band, so `cirrus` at about 31 % on its own (6/8 minus 3.5/8).

## Unverified / open points

- Every **[design]** rule above, including density, thickness and the BR-to-preset choice.
- ICAO Annex 3 / WMO-No. 306 wording and metric thresholds were not checked.
- Sprite world sizes in `clouds.json` are art-directed defaults, not measured cloud dimensions.
