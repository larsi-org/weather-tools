# weather-tools

A small set of standalone Kotlin/Maven tools that harvest and monitor weather station data,
feeding a MySQL-backed weather website.

## What's here

Package root `org.larsi`. Most tools live directly in that package (one or two files each, not
worth their own subdirectory); `dev/` and `util/` are the exceptions since they hold several files
each:

- **`AviationWeather.kt`** — the live harvester: METAR-derived observations per weather station
  from NOAA's [Aviation Weather Center](https://aviationweather.gov/data/api/) data API, stored in
  MySQL (`larsi-weather2`): a few requests per run for all stations, only the routine hourly
  METARs, and a catch-up that fills everything after each station's last reading, up to 30 days back, after a
  missed run (`java -jar aviationweather.jar [--dry-run]`; its header comment is the reference).
  `fill --days 30` finds and fills holes before the last reading too (meant as a daily job).
  Both writers read a METAR with `util/Metar.kt` (see [METARs](#metars) below).
- **`NDFD2.kt`** — supplements measured observations with
  [NOAA NDFD](https://graphical.weather.gov/) forecast data via SOAP. Written but currently
  unsupported: the site's display layer (`larsi-org/html`'s `api/weather/sensors.php`,
  `api/weather/graphs.php`, `weather/report.php`) dropped its predicted-sensor-ID entries as of
  2026-08-30, since nothing had ever logged to them. Running NDFD2 today would insert predicted
  rows with nowhere to display them; re-enabling it needs those channel entries added back to
  the display layer first (see this repo's `CLAUDE.md` for the exact list).
- **`Ghcnh.kt`** — the manual backfill tool: downloads NOAA's GHCNh (Global Historical
  Climatology Network hourly) station-year files and replaces each station's rows with the
  archived METARs wherever the file has them, so a live reading stays after the archive's last
  one and in the archive's own gaps (`java -jar ghcnh.jar download <year | from-to> [prefix ...]`, then
  `java -jar ghcnh.jar load [--dry-run] [<year | from-to>] [prefix ...]`, 2026 to now by default;
  its header comment is the reference).
- **`Zeus.kt`** — a monitoring job that tracks data freshness for both `larsi-sensors` (per-device)
  and `larsi-weather2` (per-station), flagging anything that's stopped reporting, and separately
  alerting if it can't connect to either database at all.
- **`dev/`** — assorted one-off developer utilities (station-list generation, data export/import,
  etc.).
- **`util/`** — shared helpers: config loading, a JDBC connection/query helper, and
  push-notification alerting.

## METARs

`util/Metar.kt` does two separate jobs for both writers, each with its own guide:

- **Which reports to keep** - [`doc/hourly-metars.md`](doc/hourly-metars.md): one routine METAR
  per station and UTC clock hour out of AWC's API or NOAA's GHCNh archive (the first report of the
  raw text, the text's own time, specials left out, the hour's pick), when an hour is final, and
  what was measured to get there. It needs only the raw text.
- **How to read a report** - [`doc/metar-values.md`](doc/metar-values.md): one METAR's raw text to
  the channels below, rule by rule, with what a missing value means and how it compares with
  NOAA's own columns.

## Channels

Each stored quantity is a numbered channel (the `channel` column of `weather_log`):

| id | Channel | Unit |
|---|---|---|
| 0 | Temperature | C |
| 1 | Dew Point | C |
| 2 | Relative Humidity | % |
| 3 | Sea Level Pressure | hPa |
| 4 | Wind Direction | degrees |
| 5 | Wind Speed | m/s |
| 6 | Rain Fall (since the previous routine report) | mm |
| 7 | Wind Gust | m/s |
| 8 | Clouds (total cover) | tenths of the sky |
| 9 | Present Weather | WMO 4677 code |
| 10 | Visibility | km |

NDFD2 would write predicted IDs at `measured + 16` (no pressure counterpart, since NDFD doesn't
forecast it) -- see the NDFD2 note above; currently unsupported, so these IDs aren't in live use.

## Requirements

- JDK 11+
- Maven
- A MySQL server (schema not included in this repo)

## Building

```sh
mvn clean package
```

This produces four runnable jars in `target/`, each bundling the full project plus dependencies:

| Jar | Runs |
|---|---|
| `target/ndfd.jar` | `org.larsi.NDFD2` |
| `target/zeus.jar` | `org.larsi.Zeus` |
| `target/ghcnh.jar` | `org.larsi.Ghcnh` |
| `target/aviationweather.jar` | `org.larsi.AviationWeather` |

Run any of them with `java -jar target/<jar>` from a directory containing `credentials.json`
(`ghcnh.jar download` doesn't need one, since it only downloads files — no DB access; run it
before `ghcnh.jar load`, which imports the files on disk).

## Configuration

Every tool reads a `credentials.json` file from its working directory at startup. This file is
**not** included in the repo (it's gitignored) — create your own alongside whichever jar you run:

```json
{
	"database": {
		"host": "your-db-host",
		"username": "your-db-user",
		"password": "your-db-password"
	},
	"googleMaps": {
		"apiKey": "your-google-maps-static-api-key"
	}
}
```

`googleMaps` is only needed by `dev/GetIcons.kt`; every other tool only needs `database`.

## Testing

```sh
mvn test
```

Unit tests cover the pure-logic pieces of this codebase (METAR parsing, AWC's
responses, AWC's paging, GHCNh row parsing and runs, and database URL building). Code that talks to a real database, network,
or file system isn't covered by automated tests.

## License

MIT - see [LICENSE](LICENSE). It covers the original code in this repository. These
files are not mine to license and stay under their own terms:

- `doc/stations.txt` - station list compiled by Greg Thompson, NCAR/RAP
- `doc/isd-history.txt` - NOAA Integrated Surface Database station history (US government data)
