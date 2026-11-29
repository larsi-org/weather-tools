# Plan: channels 6-10 (rain, gust, clouds, present weather, visibility)

Status (2026-11-29): planned, nothing built yet.

`larsi-weather2`'s `log` stores 7 channels per station-hour: the values GeoNames relayed, chosen
to match a hobby weather station and EPW files. Both writers now read the raw METAR (AWC live,
GHCNh's `REM` column for the archive), and a METAR carries more. This plan adds four channels,
renumbers clouds, and rebuilds the table once with all of them.

## 1. The channels

Channels 0-7 are what a hobby weather station can measure too, so `larsi-sensors` stations use the
same ids for the same quantities (thecoop: 0-6, then 16 and up). 8-10 only come from METAR.

| id | Channel | Unit | Change |
|---|---|---|---|
| 0 | Temperature | C | none |
| 1 | Dew Point Temperature | C | none |
| 2 | Relative Humidity | % | none |
| 3 | Pressure (sea level) | hPa | none |
| 4 | Wind Direction | deg | none |
| 5 | Wind Speed | m/s | none |
| 6 | Rain Fall | mm | new (was clouds) |
| 7 | Wind Gust | m/s | new |
| 8 | Clouds | 10th | moved from 6 |
| 9 | Present Weather | WMO 4677 code | new |
| 10 | Visibility | km | new |

Every value stays a FLOAT in the one `value` column; the codes of channel 9 are whole numbers,
which a FLOAT holds exactly. NDFD2's predicted channels (`measured + 16`, not deployed) move
along: predicted clouds would be 24.

Renumbering channel 6 is a breaking change of the weather API (`api/weather/data?sensors=6`
returns rain afterwards). The API page says so, and the site changes in the same deploy as the
table swap (section 5).

## 2. What each new channel means

Each definition is written so that any client reading the same METAR gets the same value. The
METAR rules hold for both writers; section 3 says where GHCNh's own columns are used.

### 6 - Rain Fall (mm)

The rain since the previous reading. For a METAR that is the `Prrrr` remark group: hundredths of
an inch since the last routine METAR, converted to mm and rounded to tenths (`P0006` = 1.5,
`P0002` = 0.5, as GHCNh has them).

- `P0000` (a trace) is 0.0.
- A station with a rain gauge (`AO2` in the remarks) and no `P` group had no rain: 0.0. Without
  this, a graph could not tell a dry hour from a missing one.
- `PNO` (gauge out of service), and stations without a gauge (`AO1`, or no `AOx` at all), store no
  value.
- The 3-, 6- and 24-hour groups (`6RRRR`, `7RRRR`) are not stored: they are sums of the hourly
  values.

For a `larsi-sensors` station, the same definition means the rain since its previous logged
reading, not a running gauge total. thecoop's channel 6 (quiet since 2012) is a running total
(180 to 216 mm in its last month); a future sensor-node rain gauge logs per interval.

Since a reading is the rain over its interval, hourly and daily buckets sum it rather than average
it (section 5).

### 7 - Wind Gust (m/s)

The `G` part of the wind group (`21017G39KT`), converted and rounded like wind speed (channel 5).
No `G` stores no value: a METAR reports a gust only when the wind varies by 10 knots or more
between peaks and lulls, so its absence means no significant gusts. A hobby station logs its peak
gust every interval instead; same quantity, the peak speed, and the same channel.

`PK WND` (the peak wind of the hour, in the remarks) is not stored.

### 8 - Clouds (10th)

Unchanged, only the id: the most covered layer, 0 clear, 2 few, 4 scattered, 6 broken,
10 overcast or sky obscured; no value without a cloud group.

### 9 - Present Weather (WMO 4677 code)

The METAR's present weather groups (up to 3, after visibility: `-RA BR`, `+TSRA`, `FZRA`,
`-SHSN`, `VCTS`) as one WMO code table 4677 number, 0-99. Table 4677 says to report the highest
applicable code (17, thunderstorm without precipitation, ranks above 20-49), so the highest code of
the groups is stored: `-RA BR` is 61 (light rain), not 10 (mist). Higher numbers are roughly more
severe weather, which makes the channel usable as a filter.

The mapping follows NOAA's in GHCNh's `pres_wx_MW1-3` columns, which take the continuous codes
since a METAR does not say intermittent: `-RA` 61, `RA` 63, `+RA` 65, `-SN` 71, `-DZ` 51, `TS` 17,
`BR` 10, `FU` 04 (all seen in kroc 2026). The full table goes into `Metar.kt`'s header with the
first build, measured against NOAA's codes (section 4). Not to be mixed up with the `pres_wx_AW`
columns, which are table 4680 (automatic stations: 61 light rain, 62 moderate, fog 30-35).

A METAR without present weather stores no value, so the channel is sparse (kroc 2026: 584 of 7,672
hours). An hour with other channels but no channel 9 had no significant weather.

A weather icon (sunny, cloudy, rain, snow, ice, thunder, fog) is a display rule over channels 8
and 9 and the sun's altitude, not stored data. "Icy" is `FZRA`, `FZDZ`, `PL` or `FZFG`
(66-67, 56-57, 79, 48-49), or precipitation with channel 0 at or below 0 C.

### 10 - Visibility (km)

The body's prevailing visibility, in statute miles (`10SM`, `1 1/2SM`, `M1/4SM`), converted to km
the way GHCNh stores it (`1/2SM` = 0.805). US METARs cap it at 10 SM (about 16.1 km), so it is
at the cap most hours; the interesting values are fog, heavy snow and smoke.

## 3. The writers

Both store one METAR per station and UTC hour by the existing rule (the latest METAR with a T
group, else the latest; METARs only, no SPECIs). The new channels come from the same METAR as 0-5.

- **`Metar.kt`** parses the new values from the text, with tests in `MetarTest.kt` for every rule
  above (trace, `AO2` without `P`, `PNO`, `AO1`, gusts, several weather groups, fractional and
  `M` visibility). AviationWeather stores what it returns. Its `CHANNELS` list (the delete before
  an insert) becomes 0-10.
- **`Ghcnh.kt`** keeps reading GHCNh's quality-checked columns where one exists and agrees with
  the METAR text: `wind_gust` and `visibility` like 0-5 (`_Report_Type` FM15, good `_Quality_Code`).
  Rain and present weather come from `Metar.kt` on the `REM` METAR: GHCNh leaves `precipitation`
  empty for dry hours (kroc 2026 at :54: 5,603 hours without a `P` group are empty, 217 are 0.0,
  36 have a value; `P0000` is 0.0 with measurement code `T`, 1,229 hours; `P0006` and up, 587
  hours, hold the amount), and parsing the text gives both writers the same rule. The 253 hours
  with a value but no `P` group get checked before the load (likely 3- or 6-hour totals, or
  another source's report). Clouds stay as now (`sky_cover_summation`).
- **The other repo's reader** (cyd-station's `Metar.cpp`, the board's own METAR parser) follows
  the same rules and test vectors, after the site (section 5).

`doc/awc-hourly-metars.md` and `README.md`'s channel table describe the new channels when they
ship.

## 4. Checks before the load

- `MetarTest.kt` with the vectors above.
- `Metar.kt` against GHCNh's columns on all 2025 and 2026 files: gust, visibility and rain
  against `wind_gust`, `visibility` and `precipitation` (with the dry-hour rule), present weather
  against the highest `pres_wx_MW` code. Differences are listed and each one is either a parser
  fix or a written-down exception, like the humidity rounding of channel 2.
- AviationWeather against the GHCNh load for the 30 days both cover: every channel equal per
  station-hour (the same kind of check as cyd-station's C++ parser against larsi.org: 412 hours,
  0 differences, 2026-11-29).
- A dry run of the load: rows per channel, and the expected table and index size. Rain and
  visibility have a value nearly every hour, gust and present weather in a minority of hours, so
  the table grows by roughly 2/7 to 3/7 (about 34 million rows now, index 0.87 GB against prod's
  512 MB key cache).

## 5. Rebuild and deploy

The table is rebuilt into a new one and swapped in, so the site keeps its data during the load and
the old table is the rollback. The loaders take the table name as an option for this. Every prod
statement is shown to Lars first.

1. Pause the aviationweather Jenkins job.
2. `CREATE TABLE log_new LIKE log;`
3. `ghcnh.jar load` 2025 to now into `log_new` (download the current files first).
4. `aviationweather.jar fill --days 30` into `log_new`: the hours after GHCNh's last.
5. Compare `log_new` with `log`: channels 0-5 equal, 8 equal to the old 6, row counts per channel,
   size.
6. `RENAME TABLE log TO log_old, log_new TO log;` (one statement, atomic).
7. Deploy the site's changes (below) right away, clear `api/weather/history`'s file cache, and
   load every weather page.
8. Re-enable the aviationweather job; its catch-up fills the hours since step 4.
9. After a few days without problems, `DROP TABLE log_old;`

The site's changes, prepared before step 1 and deployed in step 7:

- `api/weather/sensors.php` (`$SENSOR_META`), `api/weather/graphs.php` (presets: rain,
  `rainfallMm`/`rainfallIn`, gust, clouds on 8), `api/weather/current.php` and `history.php`
  (`$sensor_ids`), `weather/index.php` (the map's clouds on 8), the report page's rain buckets
  (sums, in `lib/larsi.org/data/bucket-series.js`), and `api/weather/index.php` (the channel
  table and a note that 6 changed from clouds to rain on the swap date).
- Visibility and present weather: how they are shown (a visibility preset, present weather as a
  label or icon rather than a line) is decided when the site part is built; d3.easygraph has no
  visibility preset yet.

Then cyd-station's WeatherStation: the same channel ids and the new values in `Metar.cpp`, and
the current-conditions icon.
