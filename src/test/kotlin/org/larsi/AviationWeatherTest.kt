package org.larsi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

import org.larsi.AviationWeather.Report

/** Covers AviationWeather's pure parts: AWC's JSON, which METARs are new, and the paging past
 *  AWC's 400-report cap, against a fake AWC (no network or database involved). The JSON is a real
 *  answer of 2026-11-27, cut to the fields read. */
class AviationWeatherTest
{
	/** A fake AWC: one station's reports, answering like the real one (the newest MAX_REPORTS in the
	 *  hours before end, newest first), and keeping each request's arguments. */
	private class FakeAwc(val reports: List<Report>, val now: Int) : AviationWeather.Fetcher
	{
		val requests = mutableListOf<Triple<List<String>, Int, Int?>>()

		override fun fetch(ids: List<String>, hours: Int, end: Int?): List<Report> {
			requests += Triple(ids, hours, end)
			val to = end ?: now
			return reports.filter { it.icao in ids && it.epoch <= to && it.epoch > to - hours * 3600 }
				.sortedByDescending { it.epoch }.take(AviationWeather.MAX_REPORTS)
		}
	}

	private val now = 1_800_000_000

	/** A METAR every hour and a SPECI every second hour, `hours` back from now. */
	private fun station(icao: String, hours: Int): List<Report> = (0 until hours).flatMap { h ->
		val t = now - h * 3600 - 360
		listOf(Report(icao, t, "METAR", "METAR $icao")) + if (h % 2 == 0) listOf(Report(icao, t - 1200, "SPECI", "SPECI $icao")) else emptyList()
	}

	@Test
	fun `parseReports reads AWC's JSON and skips incomplete entries`() {
		val body = """[{"icaoId":"KROC","receiptTime":"2026-11-27T20:04:16.000Z","obsTime":1795809240,"reportTime":"2026-11-27T20:00:00.000Z","metarType":"METAR","rawOb":"METAR KROC 271954Z 20005KT 10SM FEW019 SCT024 BKN031 08/06 A2933 RMK AO2 SLP939 T00780056"},
			{"icaoId":"KROC","obsTime":1795809660,"metarType":"SPECI","rawOb":"SPECI KROC 272001Z 21006KT 10SM SCT017 BKN022 OVC027 08/06 A2934 RMK AO2 T00780056"},
			{"icaoId":"KXYZ","obsTime":null,"metarType":"METAR","rawOb":"METAR KXYZ"}]"""
		val r = AviationWeather.parseReports(body)
		assertEquals(2, r.size)
		assertEquals(Report("KROC", 1795809240, "METAR", "METAR KROC 271954Z 20005KT 10SM FEW019 SCT024 BKN031 08/06 A2933 RMK AO2 SLP939 T00780056", 1795809856), r[0])
		assertEquals(0, r[1].receipt)   // no receiptTime
		assertEquals("SPECI", r[1].type)
		assertEquals(emptyList<Report>(), AviationWeather.parseReports(""))
	}

	@Test
	fun `newReports keeps the station's reports after the last reading, oldest first, once each`() {
		val r = listOf(Report("KROC", 300, "METAR", "c"), Report("KROC", 200, "METAR", "b"), Report("KROC", 200, "METAR", "b2"),
			Report("KROC", 250, "SPECI", "s"), Report("KROC", 100, "METAR", "a"), Report("KBUF", 300, "METAR", "x"),
			Report("KROC", 400, "SPECI", "s4"), Report("KROC", 400, "METAR", "m4"))
		assertEquals(listOf(200, 250, 300, 400), AviationWeather.newReports(r, "KROC", 100).map { it.epoch })
		assertEquals("m4", AviationWeather.newReports(r, "KROC", 100).last().raw)   // a METAR before a SPECI of the same minute
	}

	@Test
	fun `newReports keeps a correction over the original, the later receipt on a tie, never a SPECI over a METAR`() {
		fun keep(vararg r: Report) = AviationWeather.newReports(r.toList(), "KEYW", 0).single().raw
		val original = Report("KEYW", 600, "METAR", "METAR KEYW 151653Z 16014G21KT 10SM FEW018 28/23 A3002", 610)
		val cor = Report("KEYW", 600, "METAR", "METAR KEYW 151653Z COR 16014G21KT 10SM FEW018 28/23 A3002", 900)
		val corFirst = Report("KEYW", 600, "METAR", "METAR COR KEYW 151653Z 16014G21KT 10SM FEW018 28/23 A3002", 500)
		val resend = Report("KEYW", 600, "METAR", "METAR KEYW 151653Z 16014KT 10SM FEW018 28/23 A3002", 700)
		val speciCor = Report("KEYW", 600, "SPECI", "SPECI COR KEYW 151653Z 16014G21KT 10SM FEW018 28/23 A3002", 950)
		assertEquals(cor.raw, keep(original, cor))
		assertEquals(cor.raw, keep(cor, original))                   // not by AWC's order
		assertEquals(corFirst.raw, keep(resend, corFirst))           // COR before the station, received earlier
		assertEquals(resend.raw, keep(original, resend))             // no COR: the later receipt
		assertEquals(cor.raw, keep(corFirst, cor))                   // two corrections: the later receipt
		assertEquals(original.raw, keep(speciCor, original))         // a SPECI COR is still a special
	}

	@Test
	fun `hourly leaves out AWC's SPECIs`() {
		val h = 1_800_000_000 / 3600 * 3600
		val m = listOf(
			Report("KABI", h + 52 * 60, "METAR", "METAR KABI 152352Z 02008KT 1 3/4SM BR BKN003 OVC007 09/09 A3023 RMK AO2 CIG 002V007 SLP232 T00940089 10128 20094 52010 \$"),
			Report("KABI", h + 55 * 60, "SPECI", "SPECI KABI 152355Z 02008KT 2SM BR BKN005 OVC010 09/09 A3023 RMK AO2 T00940089 \$"),
			Report("KABI", h + 3600 + 10 * 60, "SPECI", "SPECI KABI 160010Z 02008KT 2SM BR BKN005 OVC010 09/09 A3023 RMK AO2 T00940089 \$"))
		assertEquals(listOf(h + 52 * 60), AviationWeather.hourly(m).map { it.epoch })   // an hour of SPECIs only stores nothing
	}

	@Test
	fun `since takes one request when the answer is not full`() {
		val awc = FakeAwc(station("KROC", 720), now)
		val budget = AviationWeather.Budget(10)
		val r = AviationWeather.since("KROC", now - 10 * 3600, now, budget, awc)!!
		assertEquals(1, awc.requests.size)
		assertEquals(11, awc.requests[0].second)   // 10 hours, plus one
		assertEquals(null, awc.requests[0].third)
		assertEquals(10, AviationWeather.hourly(AviationWeather.newReports(r, "KROC", now - 10 * 3600)).size)
		assertEquals(9, budget.left)
	}

	@Test
	fun `since pages back past the cap until it reaches the last reading`() {
		// 30 days of METARs and SPECIs: about 1,080 reports, three answers' worth
		val awc = FakeAwc(station("KROC", 720), now)
		val last = now - 720 * 3600
		val r = AviationWeather.since("KROC", last, now, AviationWeather.Budget(10), awc)!!
		assertEquals(3, awc.requests.size)
		assertEquals(720, AviationWeather.hourly(AviationWeather.newReports(r, "KROC", last)).size)   // every hour, none lost
		assertEquals(awc.requests[0].third, null)
		assertEquals(r.filter { it.epoch < awc.requests[1].third!! }.isNotEmpty(), true)
	}

	@Test
	fun `since starts at most 30 days back and gives null when the budget runs out`() {
		val awc = FakeAwc(station("KROC", 720), now)
		assertNull(AviationWeather.since("KROC", 0, now, AviationWeather.Budget(2), awc))
		assertEquals(720, awc.requests[0].second)
	}

	@Test
	fun `a station AWC has nothing for costs one request`() {
		val awc = FakeAwc(emptyList(), now)
		val budget = AviationWeather.Budget(10)
		assertEquals(emptyList<Report>(), AviationWeather.since("KPBI", 0, now, budget, awc))
		assertEquals(9, budget.left)
	}

	@Test
	fun `group splits a full answer until each part fits`() {
		val ids = (1..200).map { "K%03d".format(it) }
		val awc = FakeAwc(ids.flatMap { station(it, 4) }, now)   // 6 reports each in 4 hours: 1,200
		val r = AviationWeather.group(ids, 4, AviationWeather.Budget(), awc)
		assertEquals(1200, r.size)
		assertEquals(listOf(200, 100, 50, 50, 100, 50, 50), awc.requests.map { it.first.size })
	}

	@Test
	fun `between fetches a past stretch, paging back from its end`() {
		val awc = FakeAwc(station("KROC", 720), now)
		val from = now - 400 * 3600; val to = now - 100 * 3600
		val r = AviationWeather.between("KROC", from, to, now, AviationWeather.Budget(10), awc)!!
		assertEquals(to, awc.requests[0].third)
		assertEquals(300, AviationWeather.hourly(AviationWeather.newReports(r, "KROC", from - 1)).size)   // every hour from..to
		assertEquals(true, r.all { it.epoch in from..to })
	}

	@Test
	fun `uncovered leaves out METARs in hours that have a stored reading`() {
		val h = 1_800_000_000 / 3600 * 3600
		val m = listOf(0, 1, 2, 3).map { Report("KROC", h + it * 3600 + 54 * 60, "METAR", "") }
		val stored = listOf(h + 3600, h + 3 * 3600 + 59 * 60)   // GHCNh's hh:00 in hour 1, a :59 in hour 3
		assertEquals(listOf(h + 54 * 60, h + 2 * 3600 + 54 * 60), AviationWeather.uncovered(m, stored).map { it.epoch })
		assertEquals(4, AviationWeather.uncovered(m, emptyList()).size)
	}

	@Test
	fun `daysBack stays an hour inside AWC's 30 days`() {
		assertEquals(now - 7 * 86400, AviationWeather.daysBack(7, now))
		assertEquals(now - 720 * 3600 + 3600, AviationWeather.daysBack(30, now))
	}

	@Test
	fun `hourly keeps each hour's latest METAR once the hour is over`() {
		val h = 1_800_000_000 / 3600 * 3600   // a full hour
		val m = listOf(15, 35, 55).map { Report("KLAM", h + it * 60, "METAR", "") } +   // every 20 minutes
			listOf(Report("KLAM", h + 3600 + 45 * 60, "METAR", "")) +                    // one at :45
			listOf(15, 35).map { Report("KLAM", h + 7200 + it * 60, "METAR", "") }       // an hour not over yet
		assertEquals(listOf(h + 55 * 60, h + 3600 + 45 * 60), AviationWeather.hourly(m, h + 7200 + 40 * 60).map { it.epoch })
		assertEquals(listOf(h + 55 * 60, h + 3600 + 45 * 60, h + 7200 + 35 * 60), AviationWeather.hourly(m, h + 3 * 3600).map { it.epoch })
	}

	@Test
	fun `hourly prefers the hour's latest METAR with a T group`() {
		val h = 1_800_000_000 / 3600 * 3600
		val m = listOf(
			Report("KBLV", h + 55 * 60, "METAR", "METAR KBLV 051355Z 06008KT M04/M05 A3014 RMK AO2A SLP215 P0003 T10361049"),
			Report("KBLV", h + 57 * 60, "METAR", "METAR KBLV 051357Z 06011KT M04/M05 A3014 RMK AO2A SLP215"),   // extra, no T group
			Report("KANE", h + 3600 + 15 * 60, "METAR", "METAR KANE 051415Z AUTO 00000KT M04/M05 A3014 RMK AO2"),
			Report("KANE", h + 3600 + 35 * 60, "METAR", "METAR KANE 051435Z AUTO 00000KT M04/M05 A3014 RMK AO2"))   // none has one
		assertEquals(listOf(h + 55 * 60, h + 3600 + 35 * 60), AviationWeather.hourly(m).map { it.epoch })
	}

	@Test
	fun `toStore leaves out the stored pick and replaces the hour for another`() {
		val h = 1_800_000_000 / 3600 * 3600
		fun r(min: Int, hour: Int = 0) = Report("KLAM", h + hour * 3600 + min * 60, "METAR", "")
		assertEquals(listOf(r(55, 1)) to null, AviationWeather.toStore(listOf(r(55), r(55, 1)), h + 55 * 60))   // :55 already stored
		assertEquals(listOf(r(35)) to (h until h + 3600), AviationWeather.toStore(listOf(r(35)), h + 15 * 60))   // :35 after :15
		assertEquals(listOf(r(55)) to (h until h + 3600), AviationWeather.toStore(listOf(r(55)), h + 57 * 60))   // the hourly one, an extra was stored
		assertEquals(listOf(r(55, 1)) to null, AviationWeather.toStore(listOf(r(55, 1)), h + 55 * 60))         // a new hour
		assertEquals(listOf(r(55)) to null, AviationWeather.toStore(listOf(r(55)), 0))                          // nothing stored
		assertEquals(emptyList<Report>() to null, AviationWeather.toStore(emptyList(), h))
	}

	@Test
	fun `since fetches from the start of the last stored hour`() {
		val awc = FakeAwc(station("KROC", 720), now)
		val last = now - 9 * 3600 - 360 + 180                    // a :57 reading, after the hour's :54 METAR
		val r = AviationWeather.since("KROC", last, now, AviationWeather.Budget(10), awc)!!
		assertEquals(true, r.any { it.epoch < last && it.epoch >= last / 3600 * 3600 })   // the hour's earlier reports too
	}

	@Test
	fun `fill raises last_epoch and never lowers it`() {
		assertEquals("UPDATE location SET last_epoch=GREATEST(COALESCE(last_epoch, 0), 1794000000) WHERE prefix='kdpg'",
			AviationWeather.raiseLastEpochSQL("kdpg", 1794000000))
	}
}
