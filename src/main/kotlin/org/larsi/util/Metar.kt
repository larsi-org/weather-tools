package org.larsi.util

/**
 * The one METAR reader of both writers, in two independent parts: which reports of a station are
 * kept, one routine METAR per clock hour ([firstReport], [reportEpoch], [hourly];
 * doc/hourly-metars.md), and a METAR's text to the values `weather_log` stores ([parse];
 * doc/metar-values.md). Both need only the raw text. AviationWeather reads AWC's `rawOb`, Ghcnh the
 * METAR in GHCNh's `REM` column, so the archive and the live series agree by construction. Both
 * take the raw text as it comes: [firstReport] cuts it to the one report (GHCNh's `MET081`
 * prefix, a bulletin or a second METAR appended). A leading report type ("METAR KROC ...", as AWC
 * sends it) is read past like the station and time.
 */
object Metar
{
	/** The channels of `weather_log` (see doc/metar-values.md). 0-7 are what a hobby weather station can
	 *  measure too, and larsi-sensors uses the same ids for them; 8-10 only come from a METAR. */
	const val TEMPERATURE = 0
	const val DEW_POINT = 1
	const val RELATIVE_HUMIDITY = 2
	const val PRESSURE = 3
	const val WIND_DIRECTION = 4
	const val WIND_SPEED = 5
	const val RAIN = 6
	const val WIND_GUST = 7
	const val CLOUDS = 8
	const val PRESENT_WEATHER = 9
	const val VISIBILITY = 10

	/** Every channel [parse] can return, for a writer's delete before its insert. */
	const val CHANNELS = "0,1,2,3,4,5,6,7,8,9,10"

	private val CLOUD_COVER = mapOf("FEW" to 2, "SCT" to 4, "BKN" to 6, "OVC" to 10, "VV" to 10)
	private val CLEAR_SKY = setOf("CLR", "SKC", "NCD", "NSC", "CAVOK")
	private val KNOTS_TO_MPS = 1852.0 / 3600.0

	private val WIND = Regex("""^(\d{3}|VRB)(\d{2,3})(?:G(\d{2,3}))?(KT|MPS)$""")
	private val VISIBILITY_MILES = Regex("""^([MP])?(?:(\d{1,2})/(\d{1,2})|(\d{1,2}))SM$""")
	private val VISIBILITY_WHOLE_MILES = Regex("""^\d$""")
	private val VISIBILITY_METERS = Regex("""^\d{4}$""")
	private val WEATHER = Regex("""^(-|\+|VC)?(MI|PR|BC|DR|BL|SH|TS|FZ)?(?:((?:DZ|RA|SN|SG|IC|PL|GR|GS|UP)+)|(BR|FG|FU|VA|DU|SA|HZ|PY|PO|SQ|FC|SS|DS))?$""")
	private val TREND = setOf("NOSIG", "BECMG", "TEMPO")
	private val REMARK_RAIN = Regex("""^P(\d{4})$""")
	private val RAIN_GAUGE = Regex("""^A[O0]2A?$""")
	private val BODY_TEMPERATURES = Regex("""^(M?\d{2})/(M?\d{2}|//)?$""")  // 11/, 11///: no dew point
	private val CLOUD_LAYER = Regex("""^(FEW|SCT|BKN|OVC|VV)(\d{3}|///)""")
	private val REMARK_TEMPERATURES = Regex("""^T([01])(\d{3})(?:([01])(\d{3}))?$""")
	private val REMARK_SEA_LEVEL_PRESSURE = Regex("""^SLP(\d{3})$""")

	private val TIME = Regex("""^\d{6}Z$""")
	private val GHCNH_PREFIX = Regex("""^MET\d{3}\s*""")
	private val REPORT_WORDS = setOf("METAR", "SPECI", "COR")
	private val STATION = Regex("""^[A-Z][A-Z0-9]{3}$""")

	/** The first report of a raw text, as one space-separated line. GHCNh's `REM` column starts the
	 *  METAR with a message number (`MET081METAR KLAA ...`), ends it with `=`, and in a few hundred
	 *  rows of 2026 carries more after it: a ZCZC bulletin (KDRA, KSAV: `... T00941039 ZCZC
	 *  RNORR7DRA ALL .A DRA 0213 DH1600/PPH 0.00 ZCZC RNOMTRDRA ALL METAR KDRA 131653Z ...`) or the
	 *  next hour's METAR, whose remarks would otherwise overwrite this one's T, SLP and P groups.
	 *  The report ends at `=`, at `ZCZC`, or before the station (and METAR, SPECI, COR) of a second
	 *  time group; a time without a station before it is a repeat, not a new report (KNKT
	 *  2026-06-06: `METAR KNKT 061755Z COR 061755Z 21010KT ...`), and a header with nothing after
	 *  it is followed by the real report. AWC's `rawOb` comes back unchanged. */
	@JvmStatic
	fun firstReport(text: String): String {
		val tokens = text.trim().replaceFirst(GHCNH_PREFIX, "").substringBefore('=').trim().split(Regex("""\s+"""))
		val time = tokens.indexOfFirst { TIME.matches(it) }
		var end = tokens.size
		if (time >= 0) for (i in time + 1 until tokens.size) {
			if (tokens[i] == "ZCZC") { end = i; break }
			if (TIME.matches(tokens[i])) {
				var station = i - 1
				if (tokens[station] == "COR") station--           // KNKT COR 071455Z
				if (station <= time || tokens[station] in REPORT_WORDS || !STATION.matches(tokens[station])) continue
				end = station
				while (end > time + 1 && tokens[end - 1].removePrefix("$") in REPORT_WORDS) end--  // "$METAR" after the end mark
				break
			}
		}
		// only a header before the second report: a correction repeating it (KNKT 2026-04-12:
		// "METAR KNKT 120755Z COR METAR KNKT 120755Z 35016KT ..."), so the second is the report
		if (time >= 0 && end == time + 1 && end < tokens.size) return firstReport(tokens.subList(end, tokens.size).joinToString(" "))
		return tokens.subList(0, end).joinToString(" ")
	}

	private const val MAX_TIME_SHIFT = 7 * 86400

	/** The UTC epoch of the report's own time group (ddhhmmZ), which names only the day of the
	 *  month: the date with that day in the month of `near` (the source's time for the report) or
	 *  the month before or after, whichever is closest to `near`. `near` itself when the text has
	 *  no time group or it lies more than 7 days away (a broken group). The text's time is the
	 *  report's: AWC dates a report by when it arrived, so a late one gets the wrong day (KAFF's
	 *  METARs of 2026-11-08, "METAR KAFF 081955Z ...", came in on Nov 9 with obsTime Nov 9
	 *  19:55), where GHCNh's DATE matches the text in all of 2026's 2,390,773 METARs. */
	@JvmStatic
	fun reportEpoch(metar: String, near: Int): Int {
		val tokens = firstReport(metar).split(' ')
		val time = tokens.firstOrNull { TIME.matches(it) } ?: return near
		val day = time.substring(0, 2).toInt()
		val hour = time.substring(2, 4).toInt()
		val minute = time.substring(4, 6).toInt()
		if (hour > 23 || minute > 59) return near
		val month = java.time.Instant.ofEpochSecond(near.toLong()).atZone(java.time.ZoneOffset.UTC).toLocalDate().withDayOfMonth(1)
		val best = (-1L..1L).mapNotNull { offset ->
			val m = month.plusMonths(offset)
			if (day < 1 || day > m.lengthOfMonth()) null
			else m.withDayOfMonth(day).atTime(hour, minute).toEpochSecond(java.time.ZoneOffset.UTC)
		}.minByOrNull { Math.abs(it - near) } ?: return near
		return if (Math.abs(best - near) > MAX_TIME_SHIFT) near else best.toInt()
	}

	/** Stations with a second instrument's METARs at a fixed minute next to their own, by the own
	 *  METAR's minute: KCYS sends :53 and :55 in nearly every hour, with clearly different values;
	 *  AWC has only the :53 one (see Ghcnh's header). */
	val OWN_MINUTE = mapOf("kcys" to 53)

	/** Which of one station's reports `weather_log` stores: one routine METAR per clock hour (UTC). Both
	 *  writers hand over every report they have, with its raw text (`raw`), and keep what this
	 *  returns, so what is kept and what is left out is decided here only:
	 *  1. Specials are left out: a report whose text says SPECI ([isSpecial]; AWC's `rawOb` starts
	 *     with its type), and, in an hour where a report has a sea level pressure
	 *     ([hasSeaLevelPressure]), those without one. Routine METARs of a station that reports sea
	 *     level pressure carry it, specials do not; GHCNh labels many specials FM15, a routine report, and its
	 *     text has no type (KABI 2026-11-15: 23:52 "... SLP232 T00940089 ...", 23:55 "... RMK AO2
	 *     T00940089 $", a SPECI at AWC). A special's P group starts again after the routine
	 *     METAR, so keeping one lost the hour's rain (KDEN 2026-09-18 23:53 P0085, 23:59 P0000).
	 *  2. Of the rest, the one at the station's [OWN_MINUTE] when the hour has it, else the hour's
	 *     latest with a T group ([hasTGroup]), else the hour's latest. Ghcnh's header has the
	 *     measurements behind this.
	 *  Output sorted by epoch. */
	fun <T> hourly(reports: List<T>, station: String, epoch: (T) -> Int, raw: (T) -> String): List<T> {
		val own = OWN_MINUTE[station.lowercase()]
		return reports.filter { !isSpecial(raw(it)) }.groupBy { epoch(it) / 3600 }.values.map { all ->
			val withSlp = all.filter { hasSeaLevelPressure(raw(it)) }
			val h = withSlp.ifEmpty { all }
			own?.let { m -> h.filter { epoch(it) / 60 % 60 == m }.maxByOrNull(epoch) }
				?: h.filter { hasTGroup(raw(it)) }.maxByOrNull(epoch) ?: h.maxBy(epoch)
		}.sortedBy(epoch)
	}

	/** Whether the [firstReport] says it is a correction: a `COR` among its header words, the ones
	 *  up to the time group and the report modifiers right after it, `AUTO` and `COR` in either
	 *  order (`METAR KEYW 151653Z COR ...`, `METAR COR KNKT ...`, `KNKT COR 071555Z ...`,
	 *  `KBLV 270155Z AUTO COR ...`). No time group: not a correction. */
	@JvmStatic
	fun isCorrection(metar: String): Boolean {
		val tokens = firstReport(metar).split(' ')
		val time = tokens.indexOfFirst { TIME.matches(it) }
		if (time < 0) return false
		return "COR" in tokens.subList(0, time + 1) + tokens.drop(time + 1).takeWhile { it == "AUTO" || it == "COR" }
	}

	/** Whether the [firstReport] says it is a special report (SPECI, also as `SPECI COR`). */
	@JvmStatic
	fun isSpecial(metar: String): Boolean = firstReport(metar).startsWith("SPECI ")

	private val SEA_LEVEL_PRESSURE_GROUP = Regex("""^SLP\d{3}$""")

	/** Whether the remarks of the [firstReport] have a sea level pressure (SLPddd). SLPNO does not
	 *  count: a report that says it has none is no better a routine METAR (KOGD 2026-11-18 16:53,
	 *  "AUTO A3016 RMK AO2 SLPNO ...", has no wind or temperature, the full METAR of the hour is
	 *  16:57 without remarks). */
	@JvmStatic
	fun hasSeaLevelPressure(metar: String): Boolean {
		val tokens = firstReport(metar).split(' ')
		val rmk = tokens.indexOf("RMK")
		return rmk >= 0 && tokens.subList(rmk, tokens.size).any { SEA_LEVEL_PRESSURE_GROUP.matches(it) }
	}

	private val T_GROUP = Regex("""\sT[01]\d{3}(?:[01]\d{3})?(?=\s|$)""")

	/** Whether the remarks carry the T group (temperature and dew point in tenths). The regular
	 *  hourly METAR does; an extra METAR a few minutes later in the same hour mostly does not (KBLV
	 *  2025-01-05: 13:55 "... SLP215 P0003 T10361049", 13:57 "... CIG 009V011 SLP215"), so the hour
	 *  keeps the latest one with a T group ([hourly]). Stations that never send one keep the hour's
	 *  latest. Reads the [firstReport] only. */
	@JvmStatic
	fun hasTGroup(metar: String): Boolean {
		val report = firstReport(metar)
		val rmk = report.indexOf(" RMK ")
		return rmk >= 0 && T_GROUP.containsMatchIn(report.substring(rmk))
	}

	private fun tenths(value: Double): String = String.format(java.util.Locale.US, "%.1f", value).let { if (it == "-0.0") "0.0" else it }

	/** Relative humidity (%) from temperature and dew point (C), Bolton's (1980) saturation
	 *  vapor pressure over water, rounded half up, at most 100. Matches NOAA's derived GHCNh value
	 *  on 93% of kroc's 2026 METARs and is 1 lower on the rest (no standard formula matched NOAA's
	 *  exactly). */
	@JvmStatic
	fun relativeHumidity(temperature: Double, dewPoint: Double): Int {
		val rh = 100 * Math.exp(17.67 * dewPoint / (243.5 + dewPoint) - 17.67 * temperature / (243.5 + temperature))
		return minOf(100, Math.floor(rh + 0.5).toInt())
	}

	private fun hundredths(value: Double): String = String.format(java.util.Locale.US, "%.2f", value)

	/** m/s from a METAR speed, rounded to hundredths first, then tenths, as NOAA's GHCNh does for
	 *  wind speed: 17 kt = 8.745 m/s -> 8.75 -> 8.8 (one rounding would give 8.7). */
	private fun metersPerSecond(speed: Int, unit: String): Double {
		val mps = speed * (if (unit == "KT") KNOTS_TO_MPS else 1.0)
		return Math.round(Math.round(mps * 100) / 100.0 * 10) / 10.0
	}

	/** One present weather group (`-RA`, `+TSRA`, `FZFG`, `VCSH`, ...) as a WMO code table 4677
	 *  number, null for a token that is not a weather group or has no code (`UP` alone: table 4677
	 *  has no code for precipitation of unknown type). Where NOAA's GHCNh columns `pres_wx_MW1-3`
	 *  give a code for a group, this is the code it gives most (2026, all 304 stations; NOAA fills
	 *  them for only part of the METARs, so they are a guide, not a source); the rest follows the
	 *  table. A METAR does not say intermittent or continuous, so precipitation takes the
	 *  continuous codes, as NOAA does:
	 *  - obscurations: BR 10, FG 45 (MIFG 12, BCFG and PRFG 45, FZFG 49, VCFG 40), FU and VA 04,
	 *    HZ 05, DU and SA 06 (DR 07, BL 30), PY 07, PO 08, SQ 18, FC 19, SS and DS 31 (+ 34, VC 09);
	 *  - TS 17 without precipitation, 95 with it, 96 with hail (GR, GS), 97 heavy, 99 heavy with
	 *    hail; VCTS 17, VCSH and VC with precipitation 16;
	 *  - precipitation, per type, light / moderate / heavy: DZ 51/53/55, RA 61/63/65, SN 71/73/75,
	 *    FZDZ 56/57/57, FZRA 66/67/67, SHRA 80/81/81, SHSN 85/86/86, GS 87/88/88, GR 89/90/90,
	 *    IC 76, SG 77, PL 79; rain or drizzle with snow 68/69/69 (SH 83/84/84), drizzle with rain
	 *    58/59/59; BLSN 38 (+ 39), DRSN 36 (+ 37); several types: the highest code.
	 *  NOAA's own exception: a thunderstorm with hail is 96 here, where NOAA gives 89 (hail
	 *  showers) next to 17, which would rank it below a thunderstorm with rain. */
	private fun weatherCode(token: String): Int? {
		val m = WEATHER.matchEntire(token) ?: return null
		val intensity = m.groupValues[1]
		val descriptor = m.groupValues[2]
		val types = m.groupValues[3].chunked(2)
		val other = m.groupValues[4]
		val light = intensity == "-"
		val heavy = intensity == "+"
		val vicinity = intensity == "VC"
		fun byIntensity(l: Int, mod: Int, h: Int) = if (light) l else if (heavy) h else mod

		if (other.isNotEmpty()) return when (other) {
			"BR" -> 10
			"FG" -> when {
				vicinity -> 40
				descriptor == "MI" -> 12
				descriptor == "FZ" -> 49
				else -> 45
			}
			"FU", "VA" -> 4
			"HZ" -> 5
			"DU", "SA" -> when (descriptor) {
				"BL" -> 30
				"DR" -> 7
				else -> 6
			}
			"PY" -> 7
			"PO" -> 8
			"SQ" -> 18
			"FC" -> 19
			else -> if (descriptor == "TS") 98 else if (vicinity) 9 else if (heavy) 34 else 31  // SS, DS
		}
		if (descriptor == "TS") {
			if (vicinity || types.isEmpty()) return 17
			val hail = "GR" in types || "GS" in types
			return if (hail) (if (heavy) 99 else 96) else (if (heavy) 97 else 95)
		}
		if (descriptor == "BL" && "SN" in types) return if (heavy) 39 else 38
		if (descriptor == "DR" && "SN" in types) return if (heavy) 37 else 36
		if (vicinity && (descriptor == "SH" || types.isNotEmpty())) return 16
		if (types.isEmpty()) return null  // a descriptor alone ("SH", "-DR")

		val shower = descriptor == "SH"
		val freezing = descriptor == "FZ"
		val codes = mutableListOf<Int>()
		val liquid = "RA" in types || "DZ" in types
		if (liquid && "SN" in types && !freezing) {
			codes += if (shower) byIntensity(83, 84, 84) else byIntensity(68, 69, 69)
		} else if ("RA" in types && "DZ" in types && !freezing && !shower) {
			codes += byIntensity(58, 59, 59)
		} else {
			for (t in types) when (t) {
				"DZ" -> codes += if (freezing) byIntensity(56, 57, 57) else byIntensity(51, 53, 55)
				"RA" -> codes += if (freezing) byIntensity(66, 67, 67) else if (shower) byIntensity(80, 81, 81) else byIntensity(61, 63, 65)
				"SN" -> codes += if (shower) byIntensity(85, 86, 86) else byIntensity(71, 73, 75)
			}
		}
		for (t in types) when (t) {
			"IC" -> codes += 76
			"SG" -> codes += 77
			"PL" -> codes += 79
			"GS" -> codes += byIntensity(87, 88, 88)
			"GR" -> codes += byIntensity(89, 90, 90)
		}
		return codes.maxOrNull()
	}

	/** Table 4677's order for picking one code: the highest, except that 17 (thunderstorm without
	 *  precipitation) ranks above 20-49. */
	private fun weatherRank(code: Int): Double = if (code == 17) 49.5 else code.toDouble()

	/** One METAR's values by channel (the constants above), store-ready; a value the METAR does
	 *  not carry is left out.
	 *  - 0 temperature, 1 dew point (C): the remark's T group in tenths (T00281056 -> 2.8, -5.6),
	 *    else the body's whole degrees (03/M06).
	 *  - 2 relative humidity (%): computed from those two ([relativeHumidity]).
	 *  - 3 sea level pressure (hPa): the remark's SLP group (SLP338 -> 1033.8, SLP998 -> 999.8);
	 *    SLPNO or none: left out.
	 *  - 4 wind direction (degrees), 5 wind speed (m/s, NOAA's rounding): dddssKT (or MPS); a
	 *    variable (VRB) or calm (000) wind has a speed but no direction.
	 *  - 6 rain (mm): the remark's P group, hundredths of an inch since the last routine METAR, in
	 *    mm with 3 decimals, which is exact (0.01 in = 0.254 mm: P0001 -> 0.254, P0006 -> 1.524), so
	 *    sums are exact too (tenths of a mm, as GHCNh has them, put 0.01 in at 0.3 and a total of
	 *    light rain up to 18% high); P0000 (a trace) is 0.000. A station with a rain gauge (AO2,
	 *    AO2A, or the typo A02) and no P group had no rain: 0.000.
	 *    PNO (gauge out of service), and a station without a gauge (AO1, or no AOx at all) without a
	 *    P group: left out.
	 *  - 7 wind gust (m/s, rounded like wind speed): the G of the wind group (21017G39KT). None:
	 *    left out, which means no significant gusts (a METAR reports one only when the wind varies
	 *    by 10 kt or more). A gust not above the wind speed, or above 150 kt, is a typo: left out.
	 *  - 8 clouds: the most covered layer, i.e. the total cover (each METAR layer counts the ones
	 *    below it): FEW 2, SCT 4, BKN 6, OVC and VV (sky obscured) 10, CLR/SKC/NCD/NSC/CAVOK 0. No
	 *    cloud group: left out, not taken as clear.
	 *  - 9 present weather: the body's weather groups as one WMO 4677 code ([weatherCode]), the
	 *    highest by table 4677's order ([weatherRank]): -RA BR -> 61. None: left out, which means no
	 *    significant weather.
	 *  - 10 visibility (km, hundredths): the body's prevailing visibility in statute miles (10SM ->
	 *    16.09, 1 1/2SM -> 2.41) or meters (9999 -> 10.00); M1/4SM ("less than") and P6SM ("more
	 *    than") give their bound.
	 *  Only the body (before RMK) is read for wind, visibility, weather, temperatures and clouds,
	 *  so remarks such as "FEW CB" cannot pass for a layer; a trend (NOSIG, BECMG, TEMPO) ends the
	 *  body. Reads the [firstReport] only, so any raw text can be passed. */
	@JvmStatic
	fun parse(metar: String): Map<Int, String> {
		val tokens = firstReport(metar).split(Regex("""\s+"""))
		val rmk = tokens.indexOf("RMK").let { if (it < 0) tokens.size else it }
		val time = tokens.indexOfFirst { it.length == 7 && it.endsWith("Z") && it.substring(0, 6).all(Char::isDigit) }
		val trend = tokens.subList(0, rmk).indexOfFirst { it in TREND }.let { if (it < 0) rmk else it }
		val body = tokens.subList(0, trend)
		val remarks = tokens.subList(rmk, tokens.size)
		val values = sortedMapOf<Int, String>()

		var temperature: Double? = null
		var dewPoint: Double? = null
		var cover: Int? = null
		var weather: Int? = null
		for ((i, token) in body.withIndex()) {
			WIND.matchEntire(token)?.let { m ->
				val unit = m.groupValues[4]
				val speed = m.groupValues[2].toInt()
				values[WIND_SPEED] = tenths(metersPerSecond(speed, unit))
				val direction = m.groupValues[1]
				if (direction != "VRB" && direction != "000") values[WIND_DIRECTION] = direction.toInt().toString()
				m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt()?.let { gust ->
					val knots = if (unit == "KT") gust else Math.round(gust / KNOTS_TO_MPS).toInt()
					if (gust > speed && knots <= 150) values[WIND_GUST] = tenths(metersPerSecond(gust, unit))
				}
			}
			if (VISIBILITY !in values) {
				VISIBILITY_MILES.matchEntire(token)?.let { m ->
					var miles = if (m.groupValues[2].isNotEmpty()) m.groupValues[2].toDouble() / m.groupValues[3].toDouble() else m.groupValues[4].toDouble()
					if (m.groupValues[2].isNotEmpty() && i > 0 && VISIBILITY_WHOLE_MILES.matches(body[i - 1])) miles += body[i - 1].toInt()
					values[VISIBILITY] = hundredths(Math.round(miles * 1.609344 * 100) / 100.0)
				}
				if (i > time && time >= 0 && VISIBILITY_METERS.matches(token)) {
					values[VISIBILITY] = if (token == "9999") "10.00" else hundredths(token.toInt() / 1000.0)  // 9999: 10 km or more
				}
			}
			BODY_TEMPERATURES.matchEntire(token)?.let { m ->
				fun whole(s: String) = if (s.startsWith("M")) -s.substring(1).toDouble() else s.toDouble()
				temperature = whole(m.groupValues[1])
				dewPoint = m.groupValues[2].takeIf { it.isNotEmpty() && it != "//" }?.let { whole(it) }
			}
			CLOUD_LAYER.find(token)?.let { m -> cover = maxOf(cover ?: 0, CLOUD_COVER.getValue(m.groupValues[1])) }
			if (token in CLEAR_SKY) cover = maxOf(cover ?: 0, 0)
			if (i > time && time >= 0) weatherCode(token)?.let { c ->
				if (weather.let { it == null || weatherRank(c) > weatherRank(it) }) weather = c
			}
		}
		var gauge = false
		var rain: String? = null
		var gaugeOut = false
		for (token in remarks) {
			REMARK_TEMPERATURES.matchEntire(token)?.let { m ->
				fun signed(sign: String, digits: String) = (if (sign == "1") -1 else 1) * digits.toInt() / 10.0
				temperature = signed(m.groupValues[1], m.groupValues[2])
				if (m.groupValues[3].isNotEmpty()) dewPoint = signed(m.groupValues[3], m.groupValues[4])
			}
			REMARK_SEA_LEVEL_PRESSURE.matchEntire(token)?.let { m ->
				val tenthsHpa = m.groupValues[1].toInt()
				values[PRESSURE] = tenths((if (tenthsHpa < 500) 10000 + tenthsHpa else 9000 + tenthsHpa) / 10.0)
			}
			if (RAIN_GAUGE.matches(token)) gauge = true
			if (token == "PNO") gaugeOut = true
			REMARK_RAIN.matchEntire(token)?.let { m ->
				// hundredths of an inch * 0.254 mm, exactly, in integers: n * 254 thousandths of a mm
				val thousandthsMm = m.groupValues[1].toInt() * 254
				rain = "${thousandthsMm / 1000}.${"%03d".format(thousandthsMm % 1000)}"
			}
		}

		temperature?.let { values[TEMPERATURE] = tenths(it) }
		dewPoint?.let { values[DEW_POINT] = tenths(it) }
		val t = temperature
		val d = dewPoint
		if (t != null && d != null) values[RELATIVE_HUMIDITY] = relativeHumidity(t, d).toString()
		when {
			rain != null -> values[RAIN] = rain!!
			gauge && !gaugeOut -> values[RAIN] = "0.000"
		}
		cover?.let { values[CLOUDS] = it.toString() }
		weather?.let { values[PRESENT_WEATHER] = it.toString() }
		return values
	}
}
