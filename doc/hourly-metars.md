# Hourly METARs: which reports to keep

How to get one routine METAR per station and UTC clock hour out of NOAA's two sources: the
Aviation Weather Center (AWC) data API, live with 30 days of history, and the GHCNh archive, by
year, a few days behind. This is the series this repo's `AviationWeather.kt` and `Ghcnh.kt` store
for 304 US stations. Everything here was found while building and checking them (November 2026).

Turning a kept METAR into values (temperature, wind, rain, ...) is a separate step, described in
[`metar-values.md`](metar-values.md). The two only meet in the raw text: the rules here need a
report's raw text and nothing else, and the values come from the same text. A client can keep the
raw METARs of each hour and read the values later, or never.

The reference code is `src/main/kotlin/org/larsi/util/Metar.kt` (`firstReport`, `reportEpoch`,
`isSpecial`, `hasSeaLevelPressure`, `hasTGroup`, `hourly`), whose comments say the same in more
detail; `MetarTest.kt` in `src/test/kotlin/org/larsi/util/` has the test vectors.

## 1. The rule in short

For each station, take every report you have with its raw text, and:

1. Cut the text to its first report (section 3).
2. Date it by the text's own `ddhhmmZ` (section 4).
3. Leave out the specials: a report whose text starts with `SPECI`, and, in an hour where a report
   carries a sea level pressure (`SLPddd` in the remarks), the reports without one (section 5).
4. Of the rest in each UTC clock hour, keep the station's own minute where it has one (only KCYS,
   :53), else the hour's latest with a T group in the remarks, else the hour's latest (section 6).

An hour's choice depends on all of its reports, so make it once the hour is final (section 7).

## 2. The sources

### AWC's data API

`GET https://aviationweather.gov/api/data/metar?ids=KROC,KBUF&format=json&hours=N[&date=END]`

- **No key.** Send a custom User-Agent that names your client (AWC asks for one; this repo sends
  `weather-tools/1.0`).
- **`hours`**: the hours before `date` (an ISO time like `2026-11-28T17:00:00Z`), or before now
  when `date` is absent. Only documented parameters: anything else is HTTP 400.
- **30 days of history.** A `date` older than that is HTTP 400. Stay at least an hour inside the
  30 days (`AviationWeather.daysBack`), or the oldest page of a long fetch gets refused.
- **At most 400 reports per answer, the newest ones.** A full answer (exactly 400) has lost its
  oldest reports. Page back: ask again with `date` set to the oldest `obsTime` of the answer, until
  an answer is not full or reaches your start (`AviationWeather.between`). For many stations at
  once, split the station list in halves while an answer is full (`AviationWeather.group`); 60
  stations over 4 hours, METARs and SPECIs together, fit easily.
- **Rate limit 100 requests a minute.** One request a second is safe. A full 30-day pass over 304
  stations is about 870 requests (two or three pages a station) and takes about 20 minutes.
- **HTTP 204** = nothing found (a station that is not reporting). Any other non-200 status carries
  an error text.
- AWC also publishes bulk cache files for clients that fetch many stations often; check AWC's
  current documentation for whether they fit better than per-station requests.

Each JSON entry (the fields used):

```json
{"icaoId":"KROC","receiptTime":"2026-11-27T20:04:16.000Z","obsTime":1795809240,
 "metarType":"METAR","rawOb":"METAR KROC 271954Z 20005KT 10SM FEW019 SCT024 BKN031 08/06 A2933 RMK AO2 SLP939 T00780056"}
```

- `rawOb` starts with the report type (`METAR` or `SPECI`), so the text alone says what it is;
  `metarType` says the same.
- `obsTime` is UTC epoch seconds, a whole minute, but not always the report's time (section 4).
- `receiptTime` is when AWC received the report (ISO 8601, UTC). Only a tie below reads it; an
  entry without it counts as received first.
- Skip entries missing any of `icaoId`, `obsTime`, `metarType`, `rawOb`.
- The same minute can come more than once for a station (a METAR and a SPECI, an original and its
  `COR` correction, a resend). Keep one report per minute, in this order:
  1. a METAR before a SPECI; a SPECI with `COR` is still a special, so it never beats the routine
     METAR;
  2. among the rest, a report whose text has `COR` before one without: the station itself says it
     replaces the original. The marker sits in different places (`METAR KEYW 151653Z COR ...`,
     `METAR COR KNKT ...`, `KNKT COR 071555Z ...`), so look for the `COR` token among the header
     words (the words up to the time group and the report modifiers right after it, `AUTO` and
     `COR` in either order: `COR AUTO` and, rarely, `AUTO COR`, KBLV 2026-03-27), not at a fixed
     position, and without a time group the report is not a correction (`Metar.isCorrection`). `metarType` stays `METAR` on a correction, so it cannot tell them
     apart;
  3. still a tie (two corrections, or a resend without a marker): the later `receiptTime`.

  The reference is `AviationWeather.newReports`.

### NOAA's GHCNh archive

`https://www.ncei.noaa.gov/oa/global-historical-climatology-network/hourly/access/by-year/<year>/psv/GHCNh_<id>_<year>.psv`,
one file per station and year (station id `USW000` + the station's WBAN number; all 304 stations
are in GHCNh's station list). The current year's file grows and ends a few days before the
download.

GHCNh merges every source into one row per timestamp. The raw METAR is the `REM` column. Read the
rows of report type `FM15` (routine METAR); `FM16` (SPECI) and `FM12` (SYNOP) are not hourly
METARs. But NOAA labels many SPECIs `FM15` too, and their text has no report type, so the `FM15`
label alone does not make a report routine: the SLP rule (section 5) catches them. GHCNh's `DATE`
matches the text's time in every METAR of 2026.

The value columns of a row (temperature, wind, ...) and NOAA's quality codes concern the values,
not which report is kept; [`metar-values.md`](metar-values.md) says how this repo uses them.

## 3. One report out of the raw text

AWC's `rawOb` is one report. GHCNh's `REM` is not always:

- It starts with a message number and ends with `=`: `MET081METAR KLAA 010053Z ... T00331050 $=`.
- In a few hundred rows of 2026 more follows: a ZCZC bulletin (`... T01280033 ZCZC CAERR7SAV ALL
  .A SAV 0213 DH1600/PPH 0.00 ZCZC CAEMTRSAV ALL=`, a February 13 batch at many stations) or the
  next hour's METAR, mostly at military fields (`KDRA 111753Z ... SLP096 METAR KDRA 111853Z ...
  SLP088 P0002 T02001039`). Read whole, the second report's remarks would give this one a wrong T
  group, sea level pressure and rain.

`Metar.firstReport` strips the `MET###` prefix and ends the report at `=`, at `ZCZC`, or before
the station (and `METAR`, `SPECI`, `COR`) of a second time group. Two cases are not a second
report: a repeated time without a station before it (KNKT 2026-06-06: `METAR KNKT 061755Z COR
061755Z 21010KT ...`), and a header with nothing after it, which a correction repeats (KNKT
2026-04-12: `METAR KNKT 120755Z COR METAR KNKT 120755Z 35016KT ...`: the second is the report).
The next report's type can be glued to the end mark (KLAM 2026-03-05: `... T02020034 $METAR KLAM
051955Z ...`): the report ends before it, without the `$METAR`.
Every check below (`isSpecial`, `hasSeaLevelPressure`, `hasTGroup`) and `parse` reads the first
report only, so any raw text can be passed to them. Store the raw text as it came; the cut is
cheap to repeat.

## 4. The report's time

Take the time from the text's `ddhhmmZ` (`Metar.reportEpoch`). It names only the day of the month:
use the date with that day in the month of the source's time, or the month before or after,
whichever is closest. A time more than 7 days from the source's, or one that cannot exist (an
hour above 23, a minute above 59, a day that none of the three months has), is a broken group:
keep the source's.

AWC's `obsTime` is when a report arrived, for a late one: KAFF's METARs of 2026-11-08 (`METAR KAFF
081955Z ...`) came in on Nov 9 and have `obsTime` Nov 9 19:55. Keyed by `obsTime`, they land a day
late, in hours that have their own reports.

Do not round the times. Most stations report at a fixed minute of their own between :51 and :58
(section 6), and the stored time is that minute. (By aviation convention a routine report at :53 is
the observation "for" the next full hour; this repo keys by the clock hour the report was made in.
Pick one and say which.)

## 5. Leave out the specials

A SPECI is a special report on a change in the weather, not the hourly observation. Leave out:

- **A report whose text says `SPECI`** (`Metar.isSpecial`; also `SPECI COR`). That covers AWC,
  whose `rawOb` starts with the type.
- **In an hour where a report has a sea level pressure (`SLPddd` in the remarks), the reports
  without one** (`Metar.hasSeaLevelPressure`). The routine METAR of a station that reports sea
  level pressure carries it; a special does not. This is what catches the SPECIs GHCNh labels
  `FM15` without a type in the text (KABI 2026-11-15: 23:52 `... SLP232 T00940089 ...`, 23:55
  `... RMK AO2 T00940089 $`, a SPECI at AWC). `SLPNO` ("no sea level pressure") does not count:
  KOGD 2026-11-18 16:53 `AUTO A3016 RMK AO2 SLPNO ...` has no wind or temperature, and the hour's
  full METAR is 16:57, without remarks.

Why it matters beyond the time: a special's rain group starts counting again after the routine
METAR, so keeping a special loses the hour's rain (KDEN 2026-09-18: 23:53 `P0085`, a special at
23:59 `P0000`). Before this rule, 2,895 hours of 2026 kept a special over the hour's METAR.

An hour of a station that never reports sea level pressure (small automated airports) keeps its
reports; its specials, if the text does not say SPECI, cannot be told apart.

## 6. One report per hour

The key is the UTC clock hour of the report's time (`epoch / 3600`). Of the reports left after
section 5, keep:

1. the station's own minute, where it has a second instrument next to its own (`Metar.OWN_MINUTE`:
   only KCYS, :53);
2. else the hour's latest report with a T group in its remarks (`Metar.hasTGroup`: a remarks
   token `T[01]ddd`, optionally followed by `[01]ddd`, searched only after ` RMK `);
3. else the hour's latest.

Two reports at the same epoch are one minute (section 2), so the hour's latest is always one
report.

Why, measured on NOAA's 2025-2026 archive of 304 US stations (4.91 million station-hours):

- **Most stations report once an hour at a fixed minute of their own**, between :51 and :58: 274
  of 304 at one minute in 99% of their hours, 17 more in 95-99%. Across all readings :53 is half,
  then :54 (15%), :51 (9%), :56 (9%), :55 (8%), :52 (7%); KFLG uses :57, KBKF :58. So times do not
  converge on hh:55, and a station's minute tells you nothing about another's.
- **About 3% of hours have more than one routine report:**
  - *20-minute stations*: automated stations sending a routine METAR at :15, :35 and :55, where the
    :55 one is the hourly report. KLAM and KPNA always (about 10,400 hours each); KADM, KOUN, KANE,
    KBJC, KUNV, KLOT, KGYY, KIWA, KNQA at times. Their other hours report at :45, :50 or :55, so
    these stations have no fixed minute. The latest is right.
  - *Extra reports before the routine one* (at :00, or :05 to :52 before a :53 or :55). The latest
    is right.
  - *Extra reports a few minutes after the routine one*, mostly at military fields (KCVS, KLRF,
    KBLV, KHMN, KAFF, KGRK, KOFF, KPOE, KEND, KVBG), without the T group:

    ```
    METAR KBLV 051355Z 06008KT 3/8SM SN FZFG VV009 M04/M05 A3014 RMK AO2A SLP215 P0003 T10361049 $
    METAR KBLV 051357Z 06011KT 1/4SM +SN FZFG VV009 M04/M05 A3014 RMK AO2A CIG 009V011 SLP215 $
    ```

    The latest would give -4.0 C instead of -3.6 C. That is the reason for the T-group rule (about
    3,000 hours in 2025-2026).
  - *A second instrument*: KCYS has a :53 and a :55 in nearly every hour in GHCNh (14,714 hours),
    both with T groups and clearly different values (2026-06-10 10:53 10.6 C, wind 280; 10:55
    7.9 C, calm). AWC has only the :53, so the archive keeps :53 too.
- **3.6% of hours have no report with a T group at all** (mostly a few stations whose METARs
  rarely carry one: KANE, KIWA, KUNV, KOUN); they keep the latest.

## 7. When an hour is final

AWC receives METARs a median 4 minutes after their time, up to 18.5 minutes (measured on
2026-11-27 from `receiptTime - obsTime`). An hour's last report is at :59 at the latest, so hour H
is complete at about H+1:20. Since the choice (section 5 and 6) depends on every report of the
hour, **decide hour H once the clock passes H+1:30**, and write it once. Nothing is ever replaced
then, and the store can be append-only. A client that keeps every report of the hour instead can
decide at read time, with the same rule.

`AviationWeather` does not wait: the site it feeds wants the newest reading at once, so it stores
an hour's pick so far and replaces it when a later report changes the pick (`toStore`; KLAM's :35,
then its :55). A client that can wait 90 minutes should not copy that.

A schedule that works:

- **Every hour**: fetch the last few hours for all stations (in groups), decide each hour that is
  final and not yet written, write it.
- **Once a day, the 30-day sweep**: fetch the last 30 days per station (paging back) and write
  every final hour still missing: reports that reached AWC late, hours lost while your client or
  AWC was down. Its list of filled hours is your gap report. This is
  `aviationweather.jar fill --days 30`.
- On first start, the sweep alone fills the 30 days.
- For anything older than 30 days, GHCNh, with the same rule (`ghcnh.jar load`).

Known limits:

- **Corrections.** AWC sometimes has a corrected METAR (`COR`) after the original. In one 24-hour
  comparison, about 70 of 6,651 station-times (1%) differed between AWC and a source that had
  relayed the original. Write-once keeps what AWC had at H+1:30. If corrections matter, let the
  daily sweep compare the last 30 days and replace by station and hour.
- **Quiet stations.** Some stations stop reporting for days or months (KPBI since 2026-07; KAWM,
  KDPG, KVTN for days at a time in late 2026). That is the station, not AWC or your client: AWC
  answers HTTP 204 or has no newer METAR. Judge a station's health by its last report's time, not
  by whether your last run succeeded.
- **Stations without sea level pressure or remarks** (KBJC, KANE, KOGD at times): when GHCNh has a
  later report than AWC's last METAR, the text cannot tell which one is routine, and the two sources
  can keep different reports.

## 8. How well the two sources agree

With this rule, AWC's 30 days and GHCNh, fetched 2026-11-29 for all 304 stations, keep the same
report in 151,337 of the 151,402 station-hours both cover (2026-10-30 to 11-24); without the SLP
rule and the text's time, 150,402. The 65 left are mostly the stations without sea level pressure
above. Hours where the GHCNh pick has less rain than AWC's: 2 (288 without the SLP rule). One AWC
pick changes with the SLP rule: KSTL 2026-11-01, the :51 METAR with SLP over a :59 correction
without. 23,889 station-hours only AWC has are NOAA's 2026-11-09 to 11-12 outage; 631 only GHCNh
has.

## 9. Checking your output

larsi.org stores this series (the station list with WBAN ids is `src/main/kotlin/org/larsi/util/Icao.kt`),
and its API is public:

```
https://larsi.org/api/weather/data?prefix=kroc&since=<epoch>&until=<epoch>
t,s,v
1795654500,0,0.9
...
```

`t` is the epoch, `s` the channel ([`metar-values.md`](metar-values.md)), `v` the value; `since`
inclusive, `until` exclusive; page with `since` = last `t` + 1 until a response is empty. API docs:
https://larsi.org/api/weather/

For hours older than 90 minutes, there should be exactly one time per station-hour on both sides,
at the same minute. A different minute in some hour means a different rule.

## 10. Mistakes made on the way

- Keeping every METAR: 20-minute stations then have three readings an hour.
- Keeping whatever is newest when polling: often a SPECI, and the hourly METAR is missed.
- Trusting the source's type label: GHCNh labels many specials `FM15`.
- Keeping the hour's latest without the T-group check: loses the tenths in the hours above.
- Counting `SLPNO` as a sea level pressure: picks a near-empty report.
- Keying by AWC's `obsTime`: late reports land a day late.
- Reading GHCNh's `REM` whole: a second report's remarks overwrite the first's.
- Treating an hour as covered when a stored reading is within 30 minutes of a new one, instead of
  in the same clock hour: lets a reading at hh:00 and one at hh:52 share an hour.
- Expecting times to converge on hh:55.
