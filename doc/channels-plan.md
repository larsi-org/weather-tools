# Plan: channels 6-10 (rain, gust, clouds, present weather, visibility)

Status (2026-11-30): done. `Metar.kt` parses all 11 channels and decides which reports are kept,
with tests (sections 3 and 4 have the checks against 2026 and AWC), `Ghcnh.kt` reads every channel
from the `REM` METAR with it, and the tools write `weather_log` by default, or the `--table` given.
Switched 2026-11-30 (section 5): the site, the jars, the Jenkins jobs and the CYD use
`weather_log`, and `log` was dropped the same day (step 6). How a METAR is read and which one of an
hour is kept are now written up in `metar-values.md` and `hourly-metars.md`; this plan keeps the
history of the change.

`larsi-weather2`'s `log` stores 7 channels per station-hour: the values GeoNames relayed, chosen
to match a hobby weather station and EPW files. Both writers now read the raw METAR (AWC live,
GHCNh's `REM` column for the archive), and a METAR carries more. This plan adds four channels,
renumbers clouds, and loads them all into a new table, `weather_log`, which replaces `log`.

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

The definitions, for every channel and with the rules for missing values, are in
[`metar-values.md`](metar-values.md); which METAR of an hour is read, in
[`hourly-metars.md`](hourly-metars.md). For a `larsi-sensors` station the same ids mean the same
quantities:

- 6 rain is the rain since its previous logged reading, not a running gauge total. thecoop's
  channel 6 (quiet since 2012) is a running total (180 to 216 mm in its last month); a future
  sensor-node rain gauge logs per interval. Hourly and daily buckets sum it rather than average it.
- 7 gust is the peak speed of the interval, which a hobby station logs every interval where a
  METAR reports one only when the wind varies by 10 knots or more.

## 3. The writers

Both store one METAR per station and UTC hour by the existing rule (the latest METAR with a T
group, else the latest; METARs only, no SPECIs). The new channels come from the same METAR as 0-5.

- **`Metar.kt`** parses the new values from the text, with tests in `MetarTest.kt` for every rule
  above (trace, `AO2` without `P`, `PNO`, `AO1`, gusts, several weather groups, fractional and
  `M` visibility). AviationWeather stores what it returns. Its `CHANNELS` list (the delete before
  an insert) becomes 0-10.
- **`Ghcnh.kt`** reads every channel with `Metar.kt` from the `REM` METAR, not from GHCNh's value
  columns, so the two writers share one parser and one hour rule (`Metar.hourly`). The columns
  would make them disagree: GHCNh mixes two source streams (rows whose `REM` is `METAR ...=` and
  plain ones) that convert differently (a 17 kt gust is 8.8 in one and 8.7 in the other, 10 SM is
  16.093 or 16.09 km, `P0001` 0.2 or 0.3 mm); `precipitation` is empty for dry hours and holds
  6-hour totals in some hours without a `P` group (KDEN `60008` as 2.0); `M1/4SM` is 6.44 km in
  one stream and 0.0 in the other. For 0-5 and clouds, on all 2026 METARs: direction 0 for a calm
  wind (268,812 hours; the site's direction graph averages sin and cos of the bearing alone, so
  each counts as a north wind), no clouds in 282,709 clear or obscured hours, a relative humidity
  1 higher in 144,521 hours, and 18,154 wind speeds 0.1 apart.
  - NOAA's quality check is kept: a value of channels 0-5 is dropped when GHCNh's check failed its
    column (when that column holds the METAR's value, report type FM15), the humidity also with a
    failed temperature or dew point. About 3,300 values in 2026, mostly temperature and dew
    point; no gust or visibility value failed.
  - `Metar.firstReport` cuts the raw text to one report: GHCNh's `MET081` prefix and `=`, and in
    145 rows of 2026 a ZCZC bulletin (123, a February 13 batch at many stations) or other
    stations' or hours' METARs appended (mostly military fields), whose remarks would overwrite the
    T, SLP and P groups. `parse` and `hasTGroup` call it, so a caller passes the raw text.
  - Every FM15 row of 2026 has METAR text but 17, and those are read too (`METAR COR KNKT ...`).
- **What is kept is decided in `Metar.kt` only**, for both writers, which hand over every report
  with its raw text:
  - `Metar.hourly` leaves out specials: what the text calls SPECI (AWC's `rawOb` starts with its
    type), and in an hour where a report has a sea level pressure (`SLPddd`), the reports without
    one. NOAA labels many SPECIs FM15 (KABI 2026-11-15 23:55, a SPECI at AWC, is FM15 in GHCNh);
    keeping them picked a SPECI over the hour's METAR, and since a SPECI's P group starts again
    after the routine METAR, lost the hour's rain (2,895 hours of 2026; KDEN 2026-09-18 23:53
    P0085, 23:59 P0000). Then, as before, KCYS's own minute, the latest with a T group, the
    latest.
  - `Metar.reportEpoch`: a report's time is its text's `ddhhmmZ`. AWC dates a late report by its
    arrival (KAFF's METARs of 2026-11-08 came in on Nov 9, `obsTime` Nov 9), GHCNh's DATE matches
    the text in every METAR of 2026.
  - Checked against AWC's 30 days (all 304 stations, fetched 2026-11-29) where both cover an hour
    (151,402 station-hours, 2026-10-30 to 11-24): the same report in 151,337, the old rule 150,402
    (1,000 others); hours where GHCNh's pick has less rain than AWC's: 2, the old rule 288. The
    rule changes one AWC pick (KSTL 2026-11-01: the :51 METAR with SLP over a :59 correction
    without). The 65 left are mostly stations without SLP or remarks (KBJC, KANE, KOGD), where
    GHCNh has a later report than AWC's last METAR and the text cannot tell. 23,889 hours only AWC
    has are NOAA's Nov 9-12 outage; 631 only GHCNh has.
- **The other repo's reader** (cyd-station's `Metar.cpp`, the board's own METAR parser) follows
  the same rules and test vectors, after the site (section 5).

`doc/hourly-metars.md` (which reports are kept), `doc/metar-values.md` (the values) and
`README.md`'s channel table describe the shipped state.

## 4. Checks before the load

- `MetarTest.kt` with the vectors above, `GhcnhTest.kt` for the row reading (done, all pass).
- `Metar.kt` against GHCNh's columns on every FM15 METAR of 2026, all 304 stations (2,390,773;
  done 2026-11-29):

  The table and what the differences are: [`metar-values.md`](metar-values.md) section 5.
- AviationWeather against the GHCNh load for the 30 days both cover: every channel equal per
  station-hour (the same kind of check as cyd-station's C++ parser against larsi.org: 412 hours,
  0 differences, 2026-11-29).
- A dry run of the load: rows per channel, and the expected table and index size. Rain and
  visibility have a value nearly every hour, gust and present weather in a minority of hours, so
  the table grows by roughly 2/7 to 3/7 (about 34 million rows now, index 0.87 GB against prod's
  512 MB key cache).

## 5. Rebuild and deploy

The data goes into a new table, `weather_log` (named like larsi-sensors' `{prefix}_log` tables),
next to `log`, which stays as it is: the live job keeps writing `log` and the site keeps reading
it during the load. Then the site and the writers switch to `weather_log` in one deploy, and `log`
is dropped once that has run without problems. Nothing is renamed, and until the drop the old
table and the old code are the rollback. The tools write `weather_log` by default
(`MeteredDataConnector.WEATHER_LOG`); `--table <name>` (ghcnh.jar load, aviationweather.jar and its
fill) names another table. Every prod statement is shown to Lars first.

1. `CREATE TABLE weather_log LIKE log;` (the same columns, keys and engine).
2. `ghcnh.jar download 2026`, then `ghcnh.jar load 2026` (into `weather_log`). 2026 only at first,
   to see how big the table gets. 2025 stays out (Lars, 2026-11-30: 21 million rows are enough), so
   the site shows 2026 on.
3. `aviationweather.jar fill --days 30` (into `weather_log`): the hours after GHCNh's last. Run it
   from the build's jar, not the deployed one, which still writes `log`.
4. `OPTIMIZE TABLE weather_log;`, then compare `weather_log` with `log` over 2026: channels 0-5
   equal (but for the differences of section 3), 8 equal to the old 6, row counts per channel,
   size.
   Done 2026-11-29 (steps 1-4): the load wrote 20,733,117 values (2,317,462 METARs, 12 minutes),
   the fill 48,671 METARs (Nov 4 05:00, Nov 9-12, Nov 26 16:00 on; 869 requests, 16 minutes);
   21,166,244 rows, data 0.25 GB, index 0.69 GB (`log`: 33.1 million, 1.09 GB, 2025 and 2026).
   Against `log`, 2026-01-01 to 11-30 02:00 UTC, per channel `weather_log` / `log` / equal where
   both have the hour:

   | Channel | `weather_log` | `log` | Equal |
   |---|---|---|---|
   | 0 temperature | 2,364,053 | 2,364,103 | 2,354,607 of 2,354,834 |
   | 1 dew point | 2,363,790 | 2,363,798 | 2,354,479 of 2,354,535 |
   | 2 humidity | 2,363,382 | 2,363,393 | 2,214,326 of 2,354,128 (NOAA's formula) |
   | 3 pressure | 2,256,068 | 2,247,213 | 2,247,050 of 2,247,080 |
   | 4 wind direction | 1,910,279 | 2,168,491 (calm as 0) | 1,903,489 of 1,903,492 |
   | 5 wind speed | 2,351,404 | 2,351,550 | 2,325,290 of 2,342,364, all but 5 within 0.1 |
   | 8 clouds (old 6) | 2,358,532 | 2,089,081 | 2,078,634 of 2,080,008 |
   | 6 rain, 7 gust, 9 present weather, 10 visibility | 2,246,400, 355,689, 234,420, 2,359,530 | - | - |

   Station-hours 2,365,836 and 2,365,866, 2,356,601 at the same minute: the 9,235 others are
   hours where `log` kept a SPECI that GHCNh labels FM15 (section 3).
5. The switch, in one go:
   1. Pause the aviationweather and aviationweather-fill Jenkins jobs.
   2. Deploy the jars (aviationweather, ghcnh, zeus: all on `weather_log` and channels 0-10).
   3. Run `aviationweather.jar` once: it catches `weather_log` up from its last reading (step 3)
      and moves `location.last_epoch` to it. Before the site: `api/weather/current` joins
      `weather_log` on `last_epoch`, which the old job moved past `weather_log`'s newest reading,
      so the site switched first would show no current values until this run.
   4. Deploy the site: merge the html repo's branch `weather-log` into `main`, `lh2gd.sh`, and
      load every weather page. `api/weather/history`'s cache file has a new name
      (`weather-log-history.csv`), so no answer of the old shape is served.
   5. Re-enable the jobs.
   Done 2026-11-30 00:00 EST without pausing the jobs (Jenkins runs on the same machine): jars
   copied in between the :45 and :15 runs (`.new` + `mv`, old ones kept as
   `*.jar.2026-11-29-log.bak`), the catch-up as `aviationweather.jar fill --days 1` (304
   requests, 296 METARs; the normal run's 90-request budget would have taken several runs), then
   `zeus.jar` (so Zeus never saw `weather_log` behind), then the site (html `2f7e6fb5`, 11 files).
6. `DROP TABLE log;`. Done 2026-11-30 by Lars, earlier than the few days planned: by then nothing
   had read or written `log` since the switch (its newest row 2026-11-29 21:35 MST), and
   `weather_log` held every 2026 hour of all 304 stations. `log` had 33.1 million rows; 17.2
   million of them were 2025, which is not loaded again (GHCNh still has it, should that change).
   With `log` gone, the old jars (`*.jar.2026-11-29-log.bak`) are no rollback any more.

The site's changes, on the html repo's branch `weather-log` (44baf9aa, tested on the local copy
2026-11-29, not deployed; `main` and prod stay on `log` until step 5), deployed in step 5:

- `weather_log` instead of `log` in `api/weather/current.php`, `history.php`, `sensors.php`,
  `data.php` and `yyyymm.php` (and `lib/api/csv-data.php`'s example).
- `api/weather/sensors.php`: `$SENSOR_META` for 0-10. `api/weather/current.php` and `history.php`:
  columns 0-10.
- `api/weather/graphs.php`: temperature, humidity, pressure, wind speed with gust (5, 7), wind
  direction, rain (`rainfallIn`, 6), clouds (8), visibility (`visibilityMi`, 10). Present weather
  (9) has no chart, the sensor table lists it. The map (`weather/index.php`, Comfort tab) shows it
  as an icon per station since 2026-11-30, the same groups as the CYD.
- `weather/report.php`: rain is summed per hour and day (`bucketSeries`' new `sumSensors`, in
  `lib/larsi.org/data/bucket-series.js`) and its chart scales to the data; the gust line breaks in
  hours without a gust.
- `weather/index.php`: the map's clouds on 8.
- `api/weather/index.php`: the channel table, data from January 2026, a note that clouds moved
  from 6 to 8, the examples with 11 columns.
- Not in the branch: `api/CLAUDE.md` (local notes, not deployed) at the switch.

Then cyd-station's WeatherStation: the same channel ids and the new values in `Metar.cpp`, and
the current-conditions icon.
