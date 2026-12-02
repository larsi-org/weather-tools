# METAR values: reading a report

How this repo turns one METAR's raw text into the 11 values (channels) it stores: temperature,
dew point, humidity, sea level pressure, wind, rain, gust, clouds, present weather and
visibility. Each rule is written so that any client reading the same METAR gets the same value.

Which METAR of an hour is read at all is a separate step, described in
[`hourly-metars.md`](hourly-metars.md). The two only meet in the raw text: this step needs one
report's text and nothing else (no station list, no neighbor reports, no time), so it can run when
the report arrives or any time later on stored text.

The reference code is `Metar.parse` in `src/main/kotlin/org/larsi/util/Metar.kt`; `MetarTest.kt`
in `src/test/kotlin/org/larsi/util/` has a test vector for every rule below. cyd-station's
`src/Metar.cpp` is a C++ port for the board, with the same vectors.

## 1. The channels

| id | Channel | Unit | Stored as | From |
|---|---|---|---|---|
| 0 | Temperature | C | tenths | remark T group, else body `TT/` |
| 1 | Dew point | C | tenths | remark T group, else body `/DD` |
| 2 | Relative humidity | % | whole | computed from 0 and 1 |
| 3 | Sea level pressure | hPa | tenths | remark `SLPppp` |
| 4 | Wind direction | degrees | whole | body wind group |
| 5 | Wind speed | m/s | tenths | body wind group |
| 6 | Rain since the previous routine report | mm | thousandths (exact) | remark `Prrrr`, gauge flag |
| 7 | Wind gust | m/s | tenths | body wind group `G` |
| 8 | Clouds (total cover) | tenths of the sky | whole | body cloud layers |
| 9 | Present weather | WMO 4677 code | whole | body weather groups |
| 10 | Visibility | km | hundredths | body prevailing visibility |

0-7 are what a hobby weather station measures too; larsi.org's own sensors use the same ids for
the same quantities. 8-10 only come from a METAR.

**A value the METAR does not carry is left out**, never stored as a placeholder. For most channels
that just means unknown. For three it has a meaning, so a reader must know which:

- 6 rain: left out only when the station cannot measure rain (no gauge, or it is out). A station
  with a working gauge and no `P` group stores 0.000.
- 7 gust: left out means no significant gusts.
- 9 present weather: left out means no significant weather.

## 2. Before reading: one report, body and remarks

- **Cut the raw text to its first report** (`Metar.firstReport`, described in
  [`hourly-metars.md`](hourly-metars.md) section 3). NOAA's GHCNh archive appends bulletins and
  other reports to some METARs; read whole, their remarks would overwrite this report's T, SLP and
  P groups (KDRA 2026-04-11: 20.0 C and 1008.8 hPa from the next hour instead of 18.9 C and
  1009.6 hPa).
- **Split at `RMK`**: the tokens before it are the body, after it the remarks. Wind, visibility,
  present weather, body temperatures and clouds come from the body only, so remarks like
  `FEW CB DSNT W` or `SHRA DSNT W` never count as a layer or as weather at the station. T, SLP, P
  and the gauge flag come from the remarks only.
- **A trend ends the body**: `NOSIG`, `BECMG`, `TEMPO` and what follows is a forecast (mostly
  outside the US), not the observation.
- A leading `METAR`, `SPECI` or `COR` (as AWC sends it) is read past, like the station and time.

## 3. The rules, channel by channel

### 0 temperature, 1 dew point (C)

The remark's T group in tenths, else the body's whole degrees:

- `T00281056`: `T`, then sign (`0` plus, `1` minus) and three digits for each: 2.8 and -5.6.
  The dew point half may be missing (`T0106`: 10.6, no dew point).
- Body `03/M06`: 3.0 and -6.0 (`M` = minus). `11///` or `11/`: no dew point.

Small automated airports send whole degrees only. Stored as tenths either way; a zero is stored as
0.0, never -0.0 (`M00`, `T1000`).

### 2 relative humidity (%)

Computed, only when both 0 and 1 exist: Bolton (1980) saturation vapor pressure over water,

```
RH = 100 * exp(17.67 * Td / (243.5 + Td) - 17.67 * T / (243.5 + T))
```

rounded half up, at most 100. NOAA's GHCNh value is the same in 93% of METARs and 1 higher in the
rest; no standard formula matched NOAA's exactly.

### 3 sea level pressure (hPa)

The remark `SLPppp`, tenths of a hPa without the leading 9 or 10: `ppp` below 500 is 1000 +
ppp/10, else 900 + ppp/10 (`SLP149` 1014.9, `SLP998` 999.8). `SLPNO` or none: left out. The
altimeter setting (`A2996`) is not read.

### 4 wind direction (degrees), 5 wind speed (m/s)

The body's wind group `dddssKT` (or `MPS`, or a three-digit speed): `24005KT` is 240 degrees,
5 knots.

- Knots to m/s (* 1852/3600), **rounded to hundredths first, then tenths**, as NOAA does: 17 kt is
  8.745 m/s, 8.75, then 8.8 (one rounding gives 8.7).
- Calm (`00000KT`): speed 0.0 and no direction. A variable wind (`VRB03KT`): the speed and no
  direction. Storing 0 for no direction would make it a north wind in any average.
- Variable direction ranges (`180V240`) are not read.

### 6 rain (mm)

The rain since the previous routine report: the remark `Prrrr`, hundredths of an inch since the
last routine METAR, in mm with 3 decimals: 0.01 in is exactly 0.254 mm, so the value is exact
(`P0001` 0.254, `P0006` 1.524, `P0085` 21.590). Compute it in whole numbers (`rrrr * 254`
thousandths of a mm) to keep it exact.

- `P0000` (a trace) is 0.000.
- A station with a rain gauge (`AO2`, `AO2A`, or NOAA's typo `A02` in the remarks) and no `P`
  group had no rain: 0.000. Without this, a dry hour could not be told from a missing one.
- `PNO` (gauge out of service), and a station without a gauge (`AO1`, or no `AOx` at all) without
  a `P` group: left out. A `P` group counts without `AO2` too.
- The 3-, 6- and 24-hour groups (`6RRRR`, `7RRRR`) are not read: they are sums of the hourly
  values. Sum channel 6 for longer times, never average it.

The `P` group counts from the last routine METAR, which is one reason a special report must not be
kept in its place ([`hourly-metars.md`](hourly-metars.md) section 5).

**Why not tenths of a mm**, as NOAA's GHCNh stores precipitation: a single reading would still be
exact (rounding moves it at most 0.05 mm, under half a hundredth of an inch, so it converts back to
the station's hundredths), but sums drift, because the most common amount always rounds up: 0.01 in
becomes 0.3 mm, 18% high, and is about 30% of all rainy readings. Over 31 days of 304 stations
(13,124 rainy readings, November 2026) tenths gave a total 0.9% high, and a day of light rain up to
18%. For inches, 2 decimals give the station's hundredths back exactly.

### 7 wind gust (m/s)

The `G` part of the wind group (`21017G39KT`: 39 kt, 20.1 m/s), rounded like the wind speed. No
`G`: left out, which means no significant gusts (a METAR reports a gust only when the wind varies
by 10 knots or more). A gust not above the wind speed, or above 150 kt, is a typo and left out
(`18015G250KT`, `31019G15KT`). A gust in `MPS` is converted to knots (rounded) for the 150 kt
check (`27010G80MPS`: 156 kt, left out). `PK WND` (the hour's peak wind, in the remarks) is not
read.

### 8 clouds (tenths of the sky)

The most covered body layer, which is the total cover (each METAR layer counts the ones below it):

| Layer | Value |
|---|---|
| `CLR`, `SKC`, `NCD`, `NSC`, `CAVOK` | 0 |
| `FEW` | 2 |
| `SCT` | 4 |
| `BKN` | 6 |
| `OVC`, `VV` (sky obscured) | 10 |

`FEW027 BKN060 OVC140` is 10, not the lowest layer's 2. A layer counts with a missing height
(`OVC///`) and with a cloud type after it (`BKN015CB`). No cloud group: left out, not taken as
clear.

### 9 present weather (WMO code table 4677)

The body's present weather groups (up to 3, after the visibility: `-RA BR`, `+TSRA`, `FZRA`,
`VCSH`) as one code of [WMO code table 4677](https://www.ncei.noaa.gov/data/oceans/archive/arc0021/0002199/1.1/data/0-data/HTML/WMO-CODE/WMO4677.HTM),
0-99. Table 4677 says to report the highest applicable code, with 17 (thunderstorm without
precipitation) ranking above 20-49, so the highest of the groups is stored: `-RA BR` is 61 (light
rain), not 10 (mist); `VCTS FG` is 17. Higher numbers are roughly more severe weather.

A METAR does not say intermittent or continuous, so precipitation takes the continuous codes, as
NOAA does. Where NOAA's GHCNh columns `pres_wx_MW1-3` give a code for a group, the mapping takes the
code NOAA gives most (2026, all 304 stations); the rest follows the table.

| Group | Code |
|---|---|
| `BR` mist | 10 |
| `FG` fog; `MIFG`, `BCFG`/`PRFG`, `FZFG`, `VCFG` | 45; 12, 45, 49, 40 |
| `FU` smoke, `VA` ash | 4 |
| `HZ` haze | 5 |
| `DU` dust, `SA` sand; with `DR`, `BL` | 6; 7, 30 |
| `PY` spray | 7 |
| `PO` dust whirls | 8 |
| `SQ` squalls | 18 |
| `FC` funnel cloud | 19 |
| `SS`, `DS` sand- or duststorm; `+`, `VC`; with `TS` | 31; 34, 9; 98 |
| `TS` alone, `VCTS` | 17 |
| `TS` with precipitation; heavy | 95; 97 |
| `TS` with hail (`GR`, `GS`); heavy | 96; 99 |
| `VCSH`, `VC` with precipitation | 16 |
| `DZ` drizzle, light / moderate / heavy | 51 / 53 / 55 |
| `RA` rain | 61 / 63 / 65 |
| `SN` snow | 71 / 73 / 75 |
| `FZDZ` freezing drizzle | 56 / 57 / 57 |
| `FZRA` freezing rain | 66 / 67 / 67 |
| `SHRA` rain showers | 80 / 81 / 81 |
| `SHSN` snow showers | 85 / 86 / 86 |
| rain or drizzle with snow (`RASN`, `SNRA`, `DZSN`); as showers | 68 / 69 / 69; 83 / 84 / 84 |
| drizzle with rain (`DZRA`) | 58 / 59 / 59 |
| `GS` small hail | 87 / 88 / 88 |
| `GR` hail | 89 / 90 / 90 |
| `IC` ice crystals, `SG` snow grains, `PL` ice pellets | 76, 77, 79 |
| `BLSN` blowing snow; heavy | 38; 39 |
| `DRSN` drifting snow; heavy | 36; 37 |

Several types in one group (`-FZRAPL`): the highest code (79). `UP` (unknown precipitation, from
automated stations) has no code in table 4677 and is left out, except with `TS` (95). A descriptor
alone (`SH`, `-DR`) is no weather.

Where this differs from NOAA: a thunderstorm with hail is 96 here, where NOAA gives 89 (hail
showers) next to 17, which would rank it below a thunderstorm with rain. NOAA's columns are no
source anyway: they are filled for only part of the METARs (of 14,602 with `-SN` in 2026, 1,728
have a code), and they also code weather the remarks report in the distance (`SHRA DSNT W` as 81).
Do not mix up table 4677 with table 4680 (GHCNh's `pres_wx_AW` columns, automatic stations).

The channel is sparse (kroc 2026: 584 of 7,672 hours). A weather icon (sunny, cloudy, rain, snow,
ice, thunder, fog) is a display rule over channels 8 and 9 and the sun's altitude, not stored
data. "Icy" is `FZRA`, `FZDZ`, `PL` or `FZFG` (66-67, 56-57, 79, 48-49), or precipitation with
channel 0 at or below 0 C.

### 10 visibility (km)

The body's prevailing visibility, to km and rounded to hundredths:

- Statute miles: `10SM` 16.09, `1 1/2SM` 2.41, `1/4SM` 0.40. `M1/4SM` (less than) and `P6SM` (more
  than) give their bound: 0.40 and 9.66.
- Meters (outside the US): `0800` 0.80, `9999` (10 km or more) 10.00. A four-digit group counts as
  meters only after the time group.
- The first visibility group of the body counts; a second one (a direction's visibility) is not
  read. A fraction takes the whole miles from a one-digit group right before it (`1 1/2SM`).
- No visibility group: left out. Runway visual range (`R04/5000VP6000FT`) is not read.

US METARs cap visibility at 10 SM, so it is at the cap most hours; the interesting values are fog,
heavy snow and smoke.

## 4. An example

```
METAR KROC 110554Z 24005KT 10SM FEW070 04/03 A2996 RMK AO2 SLP149 T00390028 10122 20039 50001 $
-> 0: 3.9, 1: 2.8, 2: 93, 3: 1014.9, 4: 240, 5: 2.6, 6: 0.000, 8: 2, 10: 16.09
```

No gust (7) and no present weather (9): neither is significant. Rain is 0.000: `AO2` and no `P`
group.

```
KROC 270154Z 27004KT 3SM -RA BR OVC031 08/08 A2977 RMK AO2 SLP085 P0007 T00780078
-> 0: 7.8, 1: 7.8, 2: 100, 3: 1008.5, 4: 270, 5: 2.1, 6: 1.778, 8: 10, 9: 61, 10: 4.83
```

## 5. GHCNh: the raw METAR, not NOAA's columns

NOAA's GHCNh archive has a value column per quantity next to the raw METAR (`REM`). This repo reads
every channel from `REM` with `Metar.parse` for the archive too, so the archive and the live AWC
series agree by construction. The columns would not: GHCNh mixes two source streams (rows whose
`REM` is `METAR ...=` and plain ones) that convert differently (a 17 kt gust is 8.8 in one and 8.7
in the other, 10 SM is 16.093 or 16.09 km, `P0001` 0.2 or 0.3 mm, `M1/4SM` 6.44 km or 0.0). On all
2026 METARs (2,390,773) the columns also store 0 for the direction of a calm wind (268,812 hours),
no clouds in 282,709 clear or obscured hours, a humidity 1 higher in 144,521 hours, and 6-hour
totals as rain in some hours without a `P` group (KDEN `60008` as 2.0).

What the columns add is NOAA's quality check. `Ghcnh.parseRow` drops a value of channels 0-5 when
GHCNh's check failed its column, where that column holds the METAR's value (its report type is
`FM15`): a quality code `a`-`z`, or a legacy 2, 3, 6 or 7 (suspect or erroneous). Humidity is also
dropped with a failed temperature or dew point. About 3,300 values in 2026, mostly temperature and
dew point; no gust or visibility value failed. AWC's live reports have no such check.

`Metar.parse` against GHCNh's columns on every routine METAR of 2026, for the channels added last
(2026-11-29, when `Metar.parse` still gave rain in tenths of a mm like GHCNh; with 3 decimals every
rain value differs from GHCNh's by that rounding, at most 0.05 mm):

| Channel | Equal | Within 0.1 (the other stream's rounding) | Different | Only `Metar.parse` | Only GHCNh |
|---|---|---|---|---|---|
| 6 rain | 286,314 | 16,810 | 7,991 | 1,959,302 | 1,827 |
| 7 gust | 323,735 | 39,142 | 0 | 18 | 40 |
| 9 present weather | 141,816 | - | 738 | 121,675 | 8,424 |
| 10 visibility | 1,765,973 | 617,038 | 1,367 | 128 | 42 |

- Rain: every difference is an hour without a `P` group where GHCNh has a 6-hour total; "only
  `Metar.parse`" is the 0.0 of dry hours at a gauge; "only GHCNh" is 0.0 at stations without `AO2`
  or with `PNO`.
- Gust: both "only" columns are typos (`G250KT`, a gust below the wind speed, `21014G17` without
  `KT`).
- Present weather: "only GHCNh" is weather from the remarks; "only `Metar.parse`" the METARs NOAA
  left uncoded; most differences are NOAA's remarks codes too, and `BR FU` (10 here, the higher
  code; 04 at NOAA).
- Visibility: 1,357 of the differences are NOAA's `M1/4SM` as 6.44 km.

## 6. What is not read

The altimeter setting (`A2996`), runway visual range, variable wind direction ranges, the peak
wind (`PK WND`), the 3-, 6- and 24-hour rain groups, the 6- and 24-hour temperature extremes
(`1sTTT`, `2sTTT`, `4sTTTsTTT`), the pressure tendency (`5appp`), snow depth, cloud types (`CB`,
`TCU`), begin and end times of weather (`RAB15E30`), and anything in the remarks about weather in
the distance. A client that needs one of them reads the same text.
