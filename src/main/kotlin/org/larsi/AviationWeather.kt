package org.larsi

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.TimeZone

import com.google.gson.JsonParser

import org.larsi.util.Metar
import org.larsi.util.MeteredDataConnector
import org.larsi.util.Ntfy

/**
 * Live hourly METARs from NOAA's Aviation Weather Center data API, for every station in
 * `location`, into `weather_log`: one METAR per station and clock hour (UTC), channels 0-10 read
 * from the raw METAR by [Metar.parse]. The same series Ghcnh loads from NOAA's GHCNh archive, which
 * lags a few days; this fills the time since and keeps it current.
 *
 *   java -jar aviationweather.jar [--dry-run] [--table <name>]
 *   java -jar aviationweather.jar fill [--dry-run] [--table <name>] <from> <to> [prefix ...]
 *   java -jar aviationweather.jar fill [--dry-run] [--table <name>] --days <n> [prefix ...]
 *
 * --table writes and reads another table of the same layout instead of `weather_log`
 * (MeteredDataConnector.tableOption).
 *
 * The normal run (Jenkins, at :15 and :45) catches each station up from its last stored reading,
 * so a missed run (Jenkins or the network down) is made up by the next one, as far back as AWC
 * keeps reports (30 days):
 * - Stations stored within RECENT_HOURS are asked for together, GROUP_SIZE per request, the last
 *   RECENT_HOURS + 1 hours: about 6 requests for all 304.
 * - A station further behind is asked for alone, from the start of the hour of its last reading.
 *   AWC answers at most MAX_REPORTS, the newest ones, so a full answer is followed by a request for
 *   the time before its oldest report, until that hour is reached (30 days are about 3 requests). A
 *   station is written only once its whole stretch is fetched: when the run's MAX_REQUESTS are used
 *   up first, it waits for the next run, so a cut-off run never leaves a hole. Least behind first,
 *   so one long outage does not hold up the rest; a station AWC has nothing for (HTTP 204, KPBI
 *   since 2026-07) costs one request.
 * Each station's new METARs go in one batch (`location.last_epoch` set to its newest, which the
 * site's station health reads); every insert is INSERT IGNORE, so a rerun never doubles a reading.
 *
 * fill: writes AWC's METARs from <from> to <to> (UTC, yyyy-MM-dd or yyyy-MM-ddTHH:mm, within the
 * last 30 days; --days n: the last n days) into the clock hours where the station has no reading,
 * for holes the normal run cannot see because they lie before a station's last reading (NOAA's
 * 2026-11-09 to 11-12 outage, a station's hours missing from GHCNh). Only hours that are over;
 * what is stored always stays. `location.last_epoch` moves up to the newest METAR filled, never
 * back. A daily Jenkins job runs `fill --days 30` (about 870 requests, 20 minutes), and its log
 * lists every hole it filled.
 *
 * --dry-run fetches and prints what would be stored, and writes nothing.
 *
 * Which METAR an hour keeps ([hourly], by [Metar.hourly], the rule Ghcnh uses too; Ghcnh's header has the
 * full counts, measured on the 2025-2026 archive of all 304 stations, 4.91 million station-hours):
 * - Only METARs are stored; SPECIs (special reports on a change in the weather) are left out
 *   ([Metar.hourly]: by the text, which at AWC starts with the type, and at GHCNh, which labels
 *   many SPECIs routine, by the missing SLP group).
 * - Most stations send one routine METAR an hour at a fixed minute of their own, between :51 and
 *   :58: 274 of 304 at one minute in 99% of their hours. :53 is half of all readings, then :54, :51,
 *   :56, :55 and :52. So the stored times are each station's own minute, not hh:55, and are kept
 *   as they are (whole minutes: METAR times are ddhhmmZ).
 * - About 3% of hours have more than one METAR. Automated 20-minute stations send :15, :35 and :55,
 *   and the :55 one is the hourly report (KLAM and KPNA always, KADM, KOUN, KANE, KBJC, KUNV, KLOT,
 *   KGYY, KIWA and KNQA at times). Some stations send an extra METAR before the routine one (at :00,
 *   or :05 to :52 before a :53 or :55). For both the hour's latest is right.
 * - Some stations, mostly military fields (KCVS, KLRF, KBLV, KHMN), send extra METARs a few
 *   minutes after the routine one, without the T group, the remark with temperature and dew point
 *   in tenths: KBLV 2025-01-05 13:55 "... SLP215 P0003 T10361049", 13:57 "... CIG 009V011 SLP215".
 *   Taking the latest would store -4.0 C instead of -3.6 C (about 3,000 hours in 2025-2026). So the
 *   hour keeps its latest METAR WITH a T group ([Metar.hasTGroup]), and the latest when none has one
 *   (3.6% of hours, mostly a few stations whose METARs rarely carry it). The one station rule,
 *   KCYS's own :53 next to a second instrument at :55 ([Metar.OWN_MINUTE]), changes nothing
 *   here: AWC has only the :53 one.
 *
 * Why an hour can change after it is stored: the normal run stores an hour's pick so far, before
 * the hour is over, so the newest reading is as recent as AWC's. The 13:45 run stores KLAM's 13:35;
 * its 13:55 reaches AWC after that (AWC receives METARs a median 4 minutes after their time, up to
 * 18.5 minutes), so the 14:15 run must replace it. Each run therefore fetches from the start of the
 * last stored hour and picks that hour again; when the pick differs from the stored reading, the
 * hour's readings are deleted and the pick inserted in the same batch ([toStore]). An extra METAR
 * without a T group after a stored :55 changes nothing.
 *
 * AWC's rules (aviationweather.gov/data/api): 100 requests a minute (PAUSE_MS keeps a run at 60),
 * at most 400 reports per answer, a custom User-Agent, only documented query parameters (anything
 * else is HTTP 400), history up to 30 days. No key.
 */
object AviationWeather
{
	private const val BASE = "https://aviationweather.gov/api/data/metar"
	private const val USER_AGENT = "weather-tools/1.0"
	const val MAX_REPORTS = 400       // AWC's cap per answer: the newest are kept
	const val MAX_HOURS = 720         // AWC keeps 30 days
	const val RECENT_HOURS = 3        // a station stored this recently is asked for in a group
	const val GROUP_SIZE = 60         // stations per group request: 4 hours of METARs and SPECIs stay well under 400
	const val MAX_REQUESTS = 90       // per run
	private const val PAUSE_MS = 1000L
	private const val CHANNELS = Metar.CHANNELS

	/** One report as AWC sends it: station, observation time (UTC seconds), METAR or SPECI, raw text,
	 *  and when AWC received it (UTC seconds, 0 when unknown). */
	data class Report(val icao: String, val epoch: Int, val type: String, val raw: String, val receipt: Int = 0)

	/** Fetches the reports of `ids` for the `hours` before `end` (UTC seconds; null: now). */
	fun interface Fetcher
	{
		fun fetch(ids: List<String>, hours: Int, end: Int?): List<Report>
	}

	/** Counts a run's requests against MAX_REQUESTS. */
	class Budget(var left: Int = MAX_REQUESTS)

	/** AWC's JSON answer as reports; an entry without station, time, type or text is skipped. The
	 *  epoch is the text's own time ([Metar.reportEpoch]), not AWC's `obsTime`, which is a day late
	 *  for a report that arrived late. */
	@JvmStatic
	fun parseReports(body: String): List<Report> {
		if (body.isBlank()) return emptyList()
		return JsonParser.parseString(body).asJsonArray.mapNotNull { e ->
			val o = e.asJsonObject
			val icao = o.get("icaoId")?.takeIf { !it.isJsonNull }?.asString ?: return@mapNotNull null
			val epoch = o.get("obsTime")?.takeIf { !it.isJsonNull }?.asInt ?: return@mapNotNull null
			val type = o.get("metarType")?.takeIf { !it.isJsonNull }?.asString ?: return@mapNotNull null
			val raw = o.get("rawOb")?.takeIf { !it.isJsonNull }?.asString ?: return@mapNotNull null
			val receipt = o.get("receiptTime")?.takeIf { !it.isJsonNull }?.asString
				?.let { runCatching { java.time.Instant.parse(it).epochSecond.toInt() }.getOrNull() } ?: 0
			Report(icao, Metar.reportEpoch(raw, epoch), type, raw, receipt)
		}
	}

	/** The reports of `icao` after `after`, oldest first, one per epoch. Of the same minute: a METAR
	 *  before a SPECI (a SPECI COR is still a special), then a correction ([Metar.isCorrection])
	 *  before one without, then the later receipt. [hourly] leaves out the SPECIs. */
	@JvmStatic
	fun newReports(reports: List<Report>, icao: String, after: Int): List<Report> =
		reports.filter { it.icao == icao && it.epoch > after }
			.sortedWith(compareBy({ it.epoch }, { it.type != "METAR" }, { !Metar.isCorrection(it.raw) }, { -it.receipt }))
			.distinctBy { it.epoch }

	/** One METAR per clock hour (UTC) of one station's reports, by [Metar.hourly] (the rule both
	 *  writers share, which leaves out the SPECIs), and only for hours over by `until` (null: every
	 *  hour, an hour still running gives its pick so far). Output oldest first. */
	@JvmStatic
	fun hourly(metars: List<Report>, until: Int? = null): List<Report> =
		Metar.hourly(metars.filter { until == null || (it.epoch / 3600 + 1) * 3600 <= until },
			metars.firstOrNull()?.icao ?: "", { it.epoch }, { it.raw })

	/** The start of the clock hour (UTC) of `epoch`. */
	fun hourStart(epoch: Int): Int = epoch / 3600 * 3600

	/** What the normal run writes of `picked` (the [hourly] picks from the start of the hour of the
	 *  station's last reading `last`, oldest first): when the pick for that hour is the stored
	 *  reading it is left out; when it is another METAR, it replaces the hour (see the header). The
	 *  METARs to store, and the hour to delete first (null: none). */
	@JvmStatic
	fun toStore(picked: List<Report>, last: Int): Pair<List<Report>, IntRange?> {
		val first = picked.firstOrNull() ?: return picked to null
		if (last <= 0 || first.epoch / 3600 != last / 3600) return picked to null
		if (first.epoch == last) return picked.drop(1) to null
		return picked to (hourStart(last) until hourStart(last) + 3600)
	}

	private fun hoursBetween(from: Int, to: Int): Int = minOf(MAX_HOURS, (to - from + 3599) / 3600 + 1)

	/** Every report of one station from the start of the hour of `last` up to `now`, paging back past
	 *  AWC's cap: null when the budget ran out before the whole stretch was fetched (nothing of it is
	 *  to be written). */
	@JvmStatic
	fun since(icao: String, last: Int, now: Int, budget: Budget, fetcher: Fetcher): List<Report>? =
		between(icao, maxOf(hourStart(last), now - MAX_HOURS * 3600), null, now, budget, fetcher)

	/** Every report of one station from `from` to `to` (null: now), paging back past AWC's cap;
	 *  null when the budget ran out first. */
	@JvmStatic
	fun between(icao: String, from: Int, to: Int?, now: Int, budget: Budget, fetcher: Fetcher): List<Report>? {
		val reports = mutableListOf<Report>()
		var end: Int? = to
		while (true) {
			if (budget.left <= 0) return null
			budget.left--
			val page = fetcher.fetch(listOf(icao), hoursBetween(from, end ?: now), end)
			reports += page
			if (page.size < MAX_REPORTS) return reports.filter { it.epoch >= from }
			val oldest = page.minOf { it.epoch }
			if (oldest <= from || (end != null && oldest >= end)) return reports.filter { it.epoch >= from }
			end = oldest
		}
	}

	/** The METARs of `metars` in clock hours (UTC) with no epoch of `stored`. */
	@JvmStatic
	fun uncovered(metars: List<Report>, stored: List<Int>): List<Report> {
		val hours = stored.map { it / 3600 }.toSet()
		return metars.filter { it.epoch / 3600 !in hours }
	}

	/** The reports of a group of stations for the last `hours`, split in halves while an answer is
	 *  full (a full answer may have lost its oldest reports). */
	@JvmStatic
	fun group(ids: List<String>, hours: Int, budget: Budget, fetcher: Fetcher): List<Report> {
		budget.left--
		val page = fetcher.fetch(ids, hours, null)
		if (page.size < MAX_REPORTS || ids.size == 1) return page
		val half = ids.size / 2
		return group(ids.subList(0, half), hours, budget, fetcher) + group(ids.subList(half, ids.size), hours, budget, fetcher)
	}

	private fun iso(epoch: Int): String {
		val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'")
		f.timeZone = TimeZone.getTimeZone("UTC")
		return f.format(epoch * 1000L)
	}

	private fun utc(epoch: Int): String {
		val f = SimpleDateFormat("yyyy-MM-dd HH:mm")
		f.timeZone = TimeZone.getTimeZone("UTC")
		return f.format(epoch * 1000L)
	}

	/** The real AWC request, PAUSE_MS after the previous one. HTTP 204 (nothing found) is an empty
	 *  list; any other answer than 200 throws, with AWC's error text. */
	private object Http : Fetcher
	{
		private var lastRequest = 0L

		override fun fetch(ids: List<String>, hours: Int, end: Int?): List<Report> {
			val wait = lastRequest + PAUSE_MS - System.currentTimeMillis()
			if (wait > 0) Thread.sleep(wait)
			lastRequest = System.currentTimeMillis()
			val url = "$BASE?ids=${ids.joinToString(",")}&format=json&hours=$hours" + (end?.let { "&date=${iso(it)}" } ?: "")
			val connection = URL(url).openConnection() as HttpURLConnection
			connection.setRequestProperty("User-Agent", USER_AGENT)
			connection.connectTimeout = 20_000
			connection.readTimeout = 60_000
			try {
				val code = connection.responseCode
				if (code == 204) return emptyList()
				if (code != 200) {
					val error = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
					throw IOException("HTTP $code ${error.take(200)}")
				}
				return parseReports(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
			} finally {
				connection.disconnect()
			}
		}
	}

	@JvmStatic
	fun check(dryRun: Boolean, fetcher: Fetcher = Http, table: String = MeteredDataConnector.WEATHER_LOG) {
		val now = (System.currentTimeMillis() / 1000).toInt()
		val budget = Budget()
		var requests = 0
		var failed = 0
		var firstError: String? = null

		try {
			MeteredDataConnector("larsi-weather2", table).use { md ->
				val prefixes = md.queryList("SELECT prefix FROM location;") { it.getString(1) }
				val last = prefixes.associateWith { md.getMaxDateTimeLog2(it, CHANNELS) }
				val number = prefixes.withIndex().associate { (i, p) -> p to "${String.format("%4s", i + 1)} / ${String.format("%4s", prefixes.size)} - ${p.uppercase()}:" }

				/** The hourly picks of the station's METARs from the start of its last stored hour. */
				fun picks(reports: List<Report>, prefix: String): List<Report> =
					hourly(newReports(reports, prefix.uppercase(), hourStart(last.getValue(prefix)) - 1))

				fun store(prefix: String, picked: List<Report>, note: String) {
					val header = number.getValue(prefix)
					val (metars, hour) = toStore(picked, last.getValue(prefix))
					val rows = metars.map { it.epoch to Metar.parse(it.raw) }.filter { it.second.isNotEmpty() }
					if (rows.isEmpty()) {
						println("$header up to date$note")
						return
					}
					val span = "${utc(rows.first().first)}" + (if (rows.size > 1) " to ${utc(rows.last().first)}" else "") + " UTC"
					val gone = hour?.takeIf { rows.first().first in it }
					val replacing = gone?.let { ", replacing the reading of ${utc(last.getValue(prefix))} UTC" } ?: ""
					if (dryRun) {
						println("$header would add ${rows.size} METAR${if (rows.size > 1) "s" else ""} ($span)$replacing$note")
						return
					}
					md.clearBatch()
					if (gone != null) md.addBatch("DELETE FROM $table WHERE prefix='$prefix' AND channel IN ($CHANNELS) AND epoch BETWEEN ${gone.first} AND ${gone.last}")
					for ((epoch, values) in rows) md.addBatch(MeteredDataConnector.insertLogRowsSQL2(table, prefix, epoch, values))
					md.executeBatch()
					md.executeUpdate(md.updateLastEpochSQL2(prefix, rows.last().first))
					println("$header added ${rows.size} METAR${if (rows.size > 1) "s" else ""} ($span)$replacing$note")
				}

				// stations stored recently: asked for together
				val recent = prefixes.filter { last.getValue(it) >= now - RECENT_HOURS * 3600 }
				for (chunk in recent.chunked(GROUP_SIZE)) {
					val before = budget.left
					try {
						val reports = group(chunk.map { it.uppercase() }, RECENT_HOURS + 1, budget, fetcher)
						for (prefix in chunk) store(prefix, picks(reports, prefix), "")
					} catch (e: Exception) {
						failed++
						firstError = firstError ?: e.message
						println("group of ${chunk.size} from ${chunk.first().uppercase()}: request failed (${e.message}), left for the next run")
					}
					requests += before - budget.left
				}

				// stations further behind: one at a time, least behind first
				val behind = prefixes.filter { last.getValue(it) < now - RECENT_HOURS * 3600 }.sortedByDescending { last.getValue(it) }
				for (prefix in behind) {
					val header = number.getValue(prefix)
					val since = last.getValue(prefix).let { if (it > 0) "since ${utc(it)} UTC" else "nothing stored" }
					val before = budget.left
					try {
						val reports = since(prefix.uppercase(), last.getValue(prefix), now, budget, fetcher)
						val metars = reports?.let { picks(it, prefix) }
						if (metars == null) println("$header behind, $since: left for the next run (request budget used up)")
						else if (toStore(metars, last.getValue(prefix)).first.isEmpty()) println("$header behind, $since: AWC has no newer METAR")
						else store(prefix, metars, ", behind $since, ${before - budget.left} request${if (before - budget.left > 1) "s" else ""}")
					} catch (e: Exception) {
						failed++
						firstError = firstError ?: e.message
						println("$header behind, $since: request failed (${e.message}), left for the next run")
					}
					requests += before - budget.left
				}
			}
		} catch (e: Exception) {
			e.printStackTrace()
			if (!dryRun) Ntfy.publish(Zeus.NTFY_TOPIC, "AviationWeather DB Error", "DB connection was refused (larsi-weather2)", priority = "urgent", tags = "rotating_light")
			return
		}

		println("$requests requests, $failed failed${if (budget.left <= 0) ", budget of $MAX_REQUESTS used up" else ""}")
		if (failed > 0 && !dryRun) {
			Ntfy.publish(Zeus.NTFY_TOPIC, "AviationWeather Request Error",
				"$failed of $requests AWC requests failed this run (first: $firstError)", priority = "high", tags = "warning")
		}
	}

	private fun parseTime(s: String): Int {
		val f = SimpleDateFormat(if (s.length > 10) "yyyy-MM-dd'T'HH:mm" else "yyyy-MM-dd")
		f.timeZone = TimeZone.getTimeZone("UTC")
		f.isLenient = false
		return (f.parse(s).time / 1000).toInt()
	}

	/** The start of `fill --days n`: n days before now, but at least an hour inside AWC's 30 days, so
	 *  the oldest page's `date` is never refused. */
	fun daysBack(days: Int, now: Int): Int = maxOf(now - days * 86400, now - MAX_HOURS * 3600 + 3600)

	/** Moves `location.last_epoch` up to `epoch`, never back (NULL counts as nothing stored). */
	fun raiseLastEpochSQL(prefix: String, epoch: Int): String =
		"UPDATE location SET last_epoch=GREATEST(COALESCE(last_epoch, 0), $epoch) WHERE prefix='$prefix'"

	@JvmStatic
	fun fill(from: Int, to: Int, only: List<String>, dryRun: Boolean, fetcher: Fetcher = Http, table: String = MeteredDataConnector.WEATHER_LOG) {
		val now = (System.currentTimeMillis() / 1000).toInt()
		require(from < to) { "fill: <from> must be before <to>" }
		require(from > now - MAX_HOURS * 3600) { "fill: AWC keeps 30 days, ${utc(from)} is older" }
		val budget = Budget(Int.MAX_VALUE)
		var added = 0; var skipped = 0
		MeteredDataConnector("larsi-weather2", table).use { md ->
			val all = md.queryList("SELECT prefix FROM location;") { it.getString(1) }
			val unknown = only.map { it.lowercase() } - all.toSet()
			require(unknown.isEmpty()) { "unknown station(s): $unknown" }
			val prefixes = if (only.isEmpty()) all else all.filter { it in only.map { o -> o.lowercase() } }
			println("fill ${utc(from)} to ${utc(to)} UTC${if (dryRun) " (dry run)" else ""}")
			for ((i, prefix) in prefixes.withIndex()) {
				val header = "${String.format("%4s", i + 1)} / ${String.format("%4s", prefixes.size)} - ${prefix.uppercase()}:"
				try {
					val metars = hourly(newReports(between(prefix.uppercase(), from, to, now, budget, fetcher)!!, prefix.uppercase(), from - 1)
						.filter { it.epoch <= to }, minOf(to, now))
					val stored = md.queryList("SELECT DISTINCT epoch FROM $table WHERE prefix='$prefix' AND channel IN ($CHANNELS) " +
						"AND epoch BETWEEN ${hourStart(from)} AND ${hourStart(to) + 3599}") { it.getInt(1) }
					val rows = uncovered(metars, stored).map { it.epoch to Metar.parse(it.raw) }.filter { it.second.isNotEmpty() }
					skipped += metars.size - rows.size
					if (rows.isEmpty()) {
						println("$header nothing to fill (${metars.size} METARs at AWC, all in hours already stored)")
						continue
					}
					val holes = Ghcnh.runs(rows.map { it.first }).joinToString(", ") {
						if (it.first == it.last) utc(it.first) else "${utc(it.first)} to ${utc(it.last)}" }
					val span = "$holes UTC"
					if (!dryRun) {
						md.clearBatch()
						for ((epoch, values) in rows) md.addBatch(MeteredDataConnector.insertLogRowsSQL2(table, prefix, epoch, values))
						md.addBatch(raiseLastEpochSQL(prefix, rows.last().first))
						md.executeBatch()
					}
					added += rows.size
					println("$header ${if (dryRun) "would fill" else "filled"} ${rows.size} of ${metars.size} METARs ($span)")
				} catch (e: Exception) {
					println("$header request failed (${e.message})")
				}
			}
		}
		println("${if (dryRun) "would fill" else "filled"} $added METARs, $skipped left out in hours already stored, ${Int.MAX_VALUE - budget.left} requests")
	}

	@JvmStatic
	fun main(args: Array<String>) {
		val dryRun = "--dry-run" in args
		try {
			val (table, others) = MeteredDataConnector.tableOption(args.toList())
			val rest = others.filter { !it.startsWith("--") }
			if (rest.firstOrNull() == "fill" && "--days" in args) {
				val days = args.getOrNull(args.indexOf("--days") + 1)?.toIntOrNull()
				require(days != null && days in 1..MAX_HOURS / 24) { "fill --days takes 1 to ${MAX_HOURS / 24}" }
				val now = (System.currentTimeMillis() / 1000).toInt()
				fill(daysBack(days, now), now, rest.drop(1) - days.toString(), dryRun, table = table)
			} else if (rest.firstOrNull() == "fill") {
				if (rest.size < 3) { System.err.println("usage: aviationweather.jar fill [--dry-run] [--table <name>] <from> <to> [prefix ...]\n" +
					"       aviationweather.jar fill [--dry-run] [--table <name>] --days <n> [prefix ...]"); return }
				fill(parseTime(rest[1]), parseTime(rest[2]), rest.drop(3), dryRun, table = table)
			} else {
				check(dryRun, table = table)
			}
		} catch (e: IllegalArgumentException) {
			System.err.println(e.message)
			return
		}
		println("Done")
	}
}
