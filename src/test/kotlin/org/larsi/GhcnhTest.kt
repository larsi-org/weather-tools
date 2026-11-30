package org.larsi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

import org.larsi.util.Icao
import org.larsi.util.Metar

/** Covers Ghcnh's pure parsing (station ids, quality codes, one PSV row read by Metar.parse and
 *  filtered by GHCNh's checks) and the runs a load deletes; no file, network or database involved. */
class GhcnhTest
{
	private val header = listOf(
		"STATION", "DATE",
		"temperature", "temperature_Quality_Code", "temperature_Report_Type",
		"dew_point_temperature", "dew_point_temperature_Quality_Code", "dew_point_temperature_Report_Type",
		"relative_humidity", "relative_humidity_Quality_Code", "relative_humidity_Report_Type",
		"sea_level_pressure", "sea_level_pressure_Quality_Code", "sea_level_pressure_Report_Type",
		"wind_direction", "wind_direction_Quality_Code", "wind_direction_Report_Type",
		"wind_speed", "wind_speed_Quality_Code", "wind_speed_Report_Type", "REM")
	private val col = header.withIndex().associate { (i, name) -> name to i }

	private fun row(vararg pairs: Pair<String, String>): List<String> {
		val m = pairs.toMap()
		return header.map { m[it] ?: "" }
	}

	private fun metar(vararg overrides: Pair<String, String>) = row(
		"STATION" to "USW00014768", "DATE" to "2024-01-03T15:54:00",
		"temperature" to "1.7", "temperature_Quality_Code" to "5", "temperature_Report_Type" to "FM15",
		"dew_point_temperature" to "-1.1", "dew_point_temperature_Quality_Code" to "5", "dew_point_temperature_Report_Type" to "FM15",
		"relative_humidity" to "82", "relative_humidity_Report_Type" to "FM15",
		"sea_level_pressure" to "1016.0", "sea_level_pressure_Quality_Code" to "5", "sea_level_pressure_Report_Type" to "FM15",
		"wind_direction" to "230", "wind_direction_Quality_Code" to "5", "wind_direction_Report_Type" to "FM15",
		"wind_speed" to "3.1", "wind_speed_Quality_Code" to "5", "wind_speed_Report_Type" to "FM15",
		"REM" to KROC, *overrides)

	private val KROC = "MET081METAR KROC 031554Z 23006KT 10SM FEW020 BKN070 02/M01 A3001 RMK AO2 SLP160 T00171011 \$="
	private val ALL = mapOf(0 to "1.7", 1 to "-1.1", 2 to "82", 3 to "1016.0", 4 to "230", 5 to "3.1", 6 to "0.000",
		8 to "6", 10 to "16.09")

	@Test
	fun stationIdIsUsw000PlusWban() {
		assertEquals("USW00014768", Ghcnh.stationId(Icao.KROC))
	}

	@Test
	fun qualityCodes() {
		for (good in listOf("", "0", "1", "4", "5", "9", "A", "U", "R")) assertTrue(Ghcnh.goodQuality(good), good)
		for (bad in listOf("2", "3", "6", "7", "s", "c", "z")) assertFalse(Ghcnh.goodQuality(bad), bad)
	}

	@Test
	fun epochIsUtc() {
		assertEquals(1704297240, Ghcnh.parseEpoch("2024-01-03T15:54:00"))
	}

	@Test
	fun `a METAR row is Metar parse of its REM`() {
		val o = Ghcnh.parseRow(metar(), col)!!
		assertEquals(1704297240, o.epoch)
		assertEquals(ALL, o.values)
		assertEquals(Metar.parse(KROC), o.values)
	}

	@Test
	fun `GHCNh's value columns are not read`() {
		// the columns disagree with the METAR (a calm hour stored as direction 0, no clouds): the METAR wins
		val o = Ghcnh.parseRow(metar("wind_direction" to "0", "temperature" to "9.9",
			"REM" to "MET081METAR KROC 031554Z 00000KT 10SM CLR 02/M01 A3001 RMK AO2 SLP160 T00171011 \$="), col)!!
		assertFalse(Metar.WIND_DIRECTION in o.values)
		assertEquals("0.0", o.values[Metar.WIND_SPEED])
		assertEquals("1.7", o.values[Metar.TEMPERATURE])
		assertEquals("0", o.values[Metar.CLOUDS])
	}

	@Test
	fun nonMetarRowsAreSkipped() {
		assertNull(Ghcnh.parseRow(metar("temperature_Report_Type" to "FM12"), col))
		assertNull(Ghcnh.parseRow(row("DATE" to "2026-01-01T00:05:00"), col)) // a 5-minute precipitation row
		assertNull(Ghcnh.parseRow(metar("REM" to ""), col))                    // no METAR text
	}

	@Test
	fun `a value GHCNh's checks failed is dropped`() {
		val o = Ghcnh.parseRow(metar("sea_level_pressure_Quality_Code" to "7", "wind_direction_Quality_Code" to "c"), col)!!
		assertEquals(ALL - Metar.PRESSURE - Metar.WIND_DIRECTION, o.values)
	}

	@Test
	fun `a failed temperature or dew point drops the humidity too`() {
		assertEquals(ALL - Metar.DEW_POINT - Metar.RELATIVE_HUMIDITY,
			Ghcnh.parseRow(metar("dew_point_temperature_Quality_Code" to "s"), col)!!.values)
		assertEquals(ALL - Metar.TEMPERATURE - Metar.RELATIVE_HUMIDITY,
			Ghcnh.parseRow(metar("temperature_Quality_Code" to "2"), col)!!.values)
		assertEquals(ALL - Metar.RELATIVE_HUMIDITY,
			Ghcnh.parseRow(metar("relative_humidity_Quality_Code" to "f"), col)!!.values)
	}

	@Test
	fun `a quality code of another source's value is ignored`() {
		// the column holds a SYNOP's value: its check says nothing about the METAR's
		val o = Ghcnh.parseRow(metar("sea_level_pressure_Report_Type" to "FM12", "sea_level_pressure_Quality_Code" to "7"), col)!!
		assertEquals(ALL, o.values)
	}

	@Test
	fun `a bulletin or a second METAR in REM is cut off`() {
		val kdra = "KDRA 111753Z AUTO 18019G28KT 10SM CLR 19/M02 A2991 RMK AO2 PK WND 17029/1705 SLP096 T01891017 10189 " +
			"20128 51013 ZCZC RNORR7DRA ALL .A DRA 0411 DH1800/PPH 0.00 ZCZC RNOMTRDRA ALL METAR KDRA 111853Z AUTO " +
			"18023G32KT 10SM CLR 20/M04 A2989 RMK AO2 PK WND 18034/1842 SLP088 T02001039"
		val o = Ghcnh.parseRow(metar("REM" to kdra), col)!!
		assertEquals("18.9", o.values[Metar.TEMPERATURE])
		assertEquals("1009.6", o.values[Metar.PRESSURE])
	}

	@Test
	fun hourlyMetarsAreOneRun() {
		assertEquals(listOf(0..3 * 3600), Ghcnh.runs(listOf(0, 3600, 7200, 3 * 3600)))
	}

	@Test
	fun aMissingHourSplitsTheRuns() {
		// 1:00 missing: 0:00 and 2:00 are 7200 apart, so the hour between keeps what the DB has
		assertEquals(listOf(0..0, 7200..10800), Ghcnh.runs(listOf(0, 7200, 10800)))
	}

	@Test
	fun aSpecialOrLateMetarStaysInTheRun() {
		// 0:54, 1:30 (FM15 off the usual minute), 2:54: neighbors within MAX_STEP
		assertEquals(listOf(3240..10440), Ghcnh.runs(listOf(3240, 5400, 10440)))
	}

	@Test
	fun noEpochsNoRuns() {
		assertEquals(emptyList<IntRange>(), Ghcnh.runs(emptyList()))
		assertEquals(listOf(5..5), Ghcnh.runs(listOf(5)))
	}

	@Test
	fun `hourly keeps the hour's latest METAR, or the station's own minute`() {
		val h = 1_800_000_000 / 3600 * 3600
		fun o(min: Int, hour: Int = 0) = Ghcnh.Observation(h + hour * 3600 + min * 60, emptyMap())
		val twenty = listOf(o(15), o(35), o(55), o(48, 1), o(53, 1))       // 20-minute METARs; an extra before :53
		assertEquals(listOf(o(55), o(53, 1)), Ghcnh.hourly(twenty, "klam"))
		val kcys = listOf(o(53), o(55), o(55, 1))                           // second instrument at :55
		assertEquals(listOf(o(53), o(55, 1)), Ghcnh.hourly(kcys, "kcys"))   // :53 when the hour has it
		assertEquals(listOf(o(55), o(55, 1)), Ghcnh.hourly(kcys, "klam"))   // only KCYS's own minute
	}

	@Test
	fun `hourly prefers the hour's latest METAR with a T group`() {
		val h = 1_800_000_000 / 3600 * 3600
		fun o(min: Int, t: Boolean, hour: Int = 0) = Ghcnh.Observation(h + hour * 3600 + min * 60, emptyMap(),
			"KBLV 05${13 + hour}${"%02d".format(min)}Z 06008KT M04/M05 A3014 RMK AO2A SLP215" + if (t) " T10361049" else "")
		val kblv = listOf(o(55, true), o(57, false), o(15, false, 1), o(35, false, 1), o(55, false, 1))
		assertEquals(listOf(o(55, true), o(55, false, 1)), Ghcnh.hourly(kblv, "kblv"))   // no T group in the hour: the latest
	}

	@Test
	fun `hourly leaves out the SPECIs GHCNh labels FM15`() {
		// KABI 2026-11-15 and KDEN 2026-09-18: a SPECI after the routine METAR, no SLP group, a new P group
		val h = 1_800_000_000 / 3600 * 3600
		val metar = Ghcnh.Observation(h + 52 * 60, emptyMap(), "KABI 152352Z 02008KT 1 3/4SM BR BKN003 OVC007 09/09 A3023 RMK AO2 CIG 002V007 SLP232 T00940089 10128 20094 52010 \$")
		val speci = Ghcnh.Observation(h + 55 * 60, emptyMap(), "KABI 152355Z 02008KT 2SM BR BKN005 OVC010 09/09 A3023 RMK AO2 T00940089 \$")
		assertEquals(listOf(metar), Ghcnh.hourly(listOf(metar, speci), "kabi"))
		val kden = listOf(
			Ghcnh.Observation(h + 53 * 60, emptyMap(), "KDEN 182353Z 01007KT 10SM -TSRA SCT040 BKN070CB BKN130 17/13 A3017 RMK AO2 SLP155 P0085 60085 T01670128 10300 20156 53015 \$"),
			Ghcnh.Observation(h + 59 * 60, emptyMap(), "KDEN 182359Z 36010KT 10SM -RA SCT045 BKN080 BKN130 17/14 A3016 RMK AO2 TSE57 P0000 T01670139 \$"))
		assertEquals("21.590", Metar.parse(Ghcnh.hourly(kden, "kden").single().raw)[Metar.RAIN])
		// a station without SLP: every report counts, the latest with a T group
		val awos = listOf(Ghcnh.Observation(h + 15 * 60, emptyMap(), "KXYZ 151815Z AUTO 00000KT 10SM CLR 09/09 A3023 RMK AO2 T00940089"),
			Ghcnh.Observation(h + 35 * 60, emptyMap(), "KXYZ 151835Z AUTO 00000KT 10SM CLR 09/09 A3023 RMK AO2 T00940089"))
		assertEquals(listOf(awos[1]), Ghcnh.hourly(awos, "kxyz"))
	}

	@Test
	fun `parseRow keeps the raw METAR for the hour's pick`() {
		assertEquals(KROC, Ghcnh.parseRow(metar(), col)!!.raw)
	}
}
