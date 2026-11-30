# Hourly METARs from AWC: an implementation guide

How to build a client that reads NOAA's Aviation Weather Center (AWC) data API and keeps one
METAR per station and hour for the last 30 days, the same series this repo's `AviationWeather.kt`
stores live. Everything here was found the hard way while building and checking that harvester
(November 2026); the reference code is `src/main/kotlin/org/larsi/AviationWeather.kt` and
`src/main/kotlin/org/larsi/util/Metar.kt`, whose header comments say the same in more detail, and
the tests in `src/test/kotlin/org/larsi/` are usable test vectors.

The design suggested here is simpler than `AviationWeather`'s: it writes an hour only once the
hour is final, so it never has to replace anything.

## 1. The AWC API

`GET https://aviationweather.gov/api/data/metar?ids=KROC,KBUF&format=json&hours=N[&date=END]`

- **No key.** Send a custom User-Agent that names your client (AWC asks for one; this repo
  sends `weather-tools/1.0`).
- **`hours`**: the hours before `date` (an ISO time like `2026-11-28T17:00:00Z`) or before now
  when `date` is absent. Only documented parameters: anything else is HTTP 400.
- **30 days of history.** A `date` older than that is HTTP 400. Stay at least an hour inside the
  30 days (`AviationWeather.daysBack`), or the oldest page of a long fetch gets refused.
- **At most 400 reports per answer, the newest ones.** A full answer (exactly 400) has lost its
  oldest reports. Page back: ask again with `date` set to the oldest `obsTime` of the answer,
  until an answer is not full or reaches your start (`AviationWeather.between`). For many
  stations at once, split the station list in halves while an answer is full
  (`AviationWeather.group`); 60 stations over 4 hours, METARs and SPECIs together, fit easily.
- **Rate limit 100 requests a minute.** One request a second is safe. A full 30-day pass over
  304 stations is about 870 requests (two or three pages a station) and takes about 20 minutes.
- **HTTP 204** = nothing found (a station that is not reporting). Any other non-200 status
  carries an error text.
- AWC also publishes bulk cache files for users who fetch many stations often; check AWC's
  current documentation for whether they fit better than per-station requests.

Each JSON entry (fields used):

```json
{"icaoId":"KROC","receiptTime":"2026-11-27T20:04:16.000Z","obsTime":1795809240,
 "metarType":"METAR","rawOb":"METAR KROC 271954Z 20005KT 10SM FEW019 SCT024 BKN031 08/06 A2933 RMK AO2 SLP939 T00780056"}
```

- `obsTime` is UTC epoch seconds, always a whole minute (METAR times are `ddhhmmZ`). It is the
  time AWC dates the report by, which for a report that arrives late is the wrong day: KAFF's
  METARs of 2026-11-08 (`METAR KAFF 081955Z ...`) came in on Nov 9 and have `obsTime` Nov 9
  19:55. Take the time from the text's `ddhhmmZ`, in the month nearest `obsTime`
  (`Metar.reportEpoch`).
- `metarType` is `METAR` or `SPECI`. **Keep only `METAR`.** A SPECI is a special report on a
  change in the weather, not the hourly observation. (The harvester this replaced stored whatever
  was newest when it polled, often a SPECI, and so missed hourly METARs.)
- Skip entries missing any of `icaoId`, `obsTime`, `metarType`, `rawOb`.
- The same `obsTime` can appear twice for a station (for example an original and its corrected
  `COR` version). The reference keeps one report per epoch; decide deliberately which one you
  keep.

## 2. Parsing the raw METAR

`Metar.parse` turns `rawOb` into seven values, matching how NOAA's GHCNh archive reads the same
METARs. The tokens before `RMK` are the body, after it the remarks. A leading `METAR` or `SPECI`
token (as AWC sends it) is read past like the station and time.

| Channel | Value | Rule |
|---|---|---|
| 0 | temperature (C) | the remark's T group in tenths (`T00281056` -> 2.8, `T1036...` -> -3.6), else the body's whole degrees (`03/M06` -> 3, M = minus) |
| 1 | dew point (C) | same group, second half; may be missing (`T0106`, `11///`) |
| 2 | relative humidity (%) | computed from 0 and 1: `100 * exp(17.67*Td/(243.5+Td) - 17.67*T/(243.5+T))` (Bolton 1980), rounded half up, at most 100; only when both exist |
| 3 | sea level pressure (hPa) | remark `SLPnnn`: nnn < 500 -> 1000 + nnn/10, else 900 + nnn/10 (`SLP149` -> 1014.9, `SLP998` -> 999.8); `SLPNO` or none: no value |
| 4 | wind direction (degrees) | body `dddssKT` (or `MPS`); `VRB` or `000` (calm): no direction |
| 5 | wind speed (m/s) | knots * 1852/3600, rounded to hundredths first, then tenths (17 kt = 8.745 -> 8.75 -> 8.8, as NOAA does); gusts ignored |
| 6 | clouds | the most covered body layer: CLR, SKC, NCD, NSC, CAVOK 0; FEW 2; SCT 4; BKN 6; OVC and VV (sky obscured) 10; no cloud group: no value (not "clear") |

Read wind, temperatures and clouds from the body only, so remarks like `FEW CB` never count as a
layer. Leave out a value the METAR does not carry; never store a placeholder. Test vector (AWC,
KROC 2026-11-11 05:54):

```
METAR KROC 110554Z 24005KT 10SM FEW070 04/03 A2996 RMK AO2 SLP149 T00390028 10122 20039 50001 $
-> 0: 3.9, 1: 2.8, 2: 93, 3: 1014.9, 4: 240, 5: 2.6, 6: 2
```

## 3. One METAR per station and hour

The key is the UTC clock hour of `obsTime` (`obsTime / 3600`); keep the real `obsTime` as a column.
Do not round the times. (By aviation convention a routine report at :53 is the observation "for"
the next full hour; this repo keys by the clock hour the report was made in. Pick one and say
which.)

**The rule (`Metar.hourly`, used by `AviationWeather.hourly` and `Ghcnh.hourly`):** of the hour's
METARs, keep the latest one that has a T group in its remarks; when none has one, the latest. A T
group is a remarks token `T[01]ddd` optionally followed by `[01]ddd` (`Metar.hasTGroup`: search
only after ` RMK `). No station names are needed from AWC; the one station rule (KCYS keeps its
own :53 next to a second instrument at :55) matters only in NOAA's archive.

Why, measured on NOAA's 2025-2026 archive of 304 US stations (4.91 million station-hours):

- **Most stations report once an hour at a fixed minute of their own**, between :51 and :58: 274
  of 304 at one minute in 99% of their hours, 17 more in 95-99%. Across all readings :53 is half,
  then :54 (15%), :51 (9%), :56 (9%), :55 (8%), :52 (7%); KFLG uses :57, KBKF :58. So times are
  not all hh:55, and a station's minute tells you nothing about another's.
- **About 3% of hours have more than one METAR:**
  - *20-minute stations*: automated stations sending a routine METAR at :15, :35 and :55, where
    the :55 one is the hourly report. KLAM and KPNA always (about 10,400 hours each); KADM,
    KOUN, KANE, KBJC, KUNV, KLOT, KGYY, KIWA, KNQA at times. Their other hours report at :45,
    :50 or :55, so these stations have no fixed minute. The latest is right.
  - *Extra reports before the routine one* (at :00, or :05 to :52 before a :53 or :55). The
    latest is right.
  - *Extra reports a few minutes after the routine one*, mostly at military fields (KCVS, KLRF,
    KBLV, KHMN, KAFF, KGRK, KOFF, KPOE, KEND, KVBG), without the T group:

    ```
    METAR KBLV 051355Z 06008KT 3/8SM ... SN FZFG VV009 M04/M05 A3014 RMK AO2A ... SLP215 P0003 T10361049 $
    METAR KBLV 051357Z 06011KT 1/4SM ... +SN FZFG VV009 M04/M05 A3014 RMK AO2A CIG 009V011 SLP215 $
    ```

    Taking simply the latest would store -4.0 C instead of -3.6 C. That is the whole reason for
    the T-group rule (about 3,000 hours in 2025-2026).
- **3.6% of hours have no METAR with a T group at all** (mostly a few stations whose METARs
  rarely carry one); they keep the latest.
- KCYS has a second instrument in NOAA's archive at :55 next to its own :53; AWC has only the :53,
  so an AWC client needs no exception.

Mistakes made on the way, so you do not repeat them:

- Keeping every METAR: 20-minute stations then have three readings an hour.
- Keeping the hour's latest without the T-group check: loses tenths in the hours above.
- Treating an hour as covered when a stored reading is within 30 minutes of a new one, instead of
  in the same clock hour: let a reading at hh:00 and one at hh:52 share an hour.
- Expecting times to converge on hh:55.

## 4. When an hour is final: write it once

AWC receives METARs a median 4 minutes after their observation time, up to 18.5 minutes
(measured on one day, 2026-11-27, from `receiptTime - obsTime`). An hour's last METAR is at :59 at
the latest, so hour H is complete at about H+1:20. **Write hour H once the clock passes H+1:30**
(90 minutes after the hour starts), and only if that station-hour is not written yet. Then
nothing is ever replaced and the table can be append-only.

The reference harvester instead stores an hour's pick as soon as it exists, then replaces it when
a later pick of the same hour arrives (`AviationWeather.toStore`), because the site it feeds
wants the newest reading at once. A client that can wait 90 minutes should not copy that.

Suggested schedule:

- **Every hour**: fetch the last few hours for all stations (in groups), pick each hour that is
  final and not yet written, write it.
- **Once a day: the 30-day sweep.** Fetch the last 30 days per station (paging back) and write
  every final hour that is still missing: METARs that reached AWC late, hours lost while your
  client or AWC was down. Its list of filled hours is your gap report. This is
  `aviationweather.jar fill --days 30`.
- On first start, the sweep alone fills the 30 days.

Known limits of write-once:

- **Corrections.** AWC sometimes has a corrected METAR (`COR`) after the original. In one 24-hour
  comparison, about 70 of 6,651 station-times (1%) differed between AWC and a source that had
  relayed the original. Write-once keeps whatever AWC had at H+1:30. If corrections matter, let
  the daily sweep compare the last 30 days and upsert by station and hour.
- **Quiet stations.** Some stations stop reporting for days or months (KPBI since 2026-07; KAWM,
  KDPG, KVTN for days at a time, late 2026). That is the station, not AWC or your client: AWC
  answers HTTP 204 or has no newer METAR. Judge a station's health by its last `obsTime`, not by
  whether your last run succeeded.
- **Only 30 days.** For anything older, NOAA's GHCNh by-year files are the source (this repo's
  `Ghcnh.kt` loads them with the same hourly rule).

## 5. Checking your output

larsi.org stores the same series for 304 US stations (the list with WBAN ids is
`src/main/kotlin/org/larsi/util/Icao.kt`), and its API is public:

```
https://larsi.org/api/weather/data?prefix=kroc&since=<epoch>&until=<epoch>
t,s,v
1795654500,0,0.9
...
```

`t` is the epoch, `s` the channel (as in the table above), `v` the value; `since` inclusive,
`until` exclusive; page with `since` = last `t` + 1 until a response is empty. API docs:
https://larsi.org/api/weather/

What should match, station by station, for hours older than 90 minutes:

- **The epoch of each hour** across the whole 30 days: exactly one reading per station-hour on
  both sides, at the same minute. A different minute in some hour means a different pick rule.
- **The values** only for the stretch AWC filled on larsi.org: the time after the end of NOAA's
  GHCNh archive (a few days before the last download; at the end of November 2026, from about
  2026-11-24 16:00 UTC) and NOAA's gaps before it (2026-11-09 to 11-12, a few single hours).
  Values from GHCNh come from NOAA's quality-checked columns, not the raw METAR: NOAA's humidity
  is sometimes 1 lower, values that failed NOAA's checks are missing, and some clear or obscured
  hours have no cloud value.
