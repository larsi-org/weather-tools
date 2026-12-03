package org.larsi.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Covers Metar.parse, the METAR text into store-ready values, firstReport and hourly. The METARs are real (GeoNames,
 *  NOAA's GHCNh and AWC). No network or database involved. */
class MetarTest
{
	@Test
	fun `parse reads a full METAR, the remark's T group and SLP included`() {
		// KROC, GeoNames 2026-11-24 (its own fields: humidity 53, clouds "overcast")
		val v = Metar.parse("KROC 241754Z 33010KT 10SM OVC035 03/M06 A3050 RMK AO2 SLP338 T00281056 10033 21006 50007")
		assertEquals(mapOf(0 to "2.8", 1 to "-5.6", 2 to "54", 3 to "1033.8", 4 to "330", 5 to "5.1", 6 to "0.000", 8 to "10", 10 to "16.09"), v)
	}

	@Test
	fun `parse takes the most covered cloud layer, not the lowest`() {
		// GeoNames called these "broken clouds", "few clouds" and "broken clouds" (2026-11-24)
		assertEquals("10", Metar.parse("KSEA 241753Z 10014G25KT 10SM BKN075 BKN095 OVC120 12/00 A2982 RMK AO2 SLP105 T01220000")[Metar.CLOUDS])
		assertEquals("10", Metar.parse("KMIA 241753Z 36005KT 10SM FEW027 BKN060 OVC140 24/21 A2997 RMK AO2 SLP148 T02390211")[Metar.CLOUDS])
		assertEquals("6", Metar.parse("KORD 241651Z 35007KT 10SM BKN031 BKN250 03/M04 A3056 RMK AO2 SLP356 T00331044")[Metar.CLOUDS])
		assertEquals("2", Metar.parse("KDEN 241753Z 21010KT 10SM FEW090 FEW200 08/M09 A3028 RMK AO2 SLP252 T00831089")[Metar.CLOUDS])
		assertEquals("4", Metar.parse("KSAN 241751Z 18003KT 10SM SCT200 19/07 A3019 RMK AO2 SLP224 T01940067")[Metar.CLOUDS])
	}

	@Test
	fun `parse reads clear sky as 0 and leaves clouds out when the METAR has no cloud group`() {
		assertEquals("0", Metar.parse("KTUS 241753Z 12017G26KT 10SM CLR 18/M02 A3020 RMK AO2 SLP208 T01781022")[Metar.CLOUDS])
		assertEquals("0", Metar.parse("EDDF 241750Z 24008KT CAVOK 09/02 Q1021")[Metar.CLOUDS])
		assertNull(Metar.parse("KXYZ 241750Z 24008KT 10SM 09/02 A3001 RMK AO2")[Metar.CLOUDS])
	}

	@Test
	fun `parse reads vertical visibility as overcast and M temperatures as negative`() {
		// From NOAA's GHCNh REM column, KROC 2026-01-01 00:54 (snow and freezing fog)
		val v = Metar.parse("KROC 010054Z 25010KT 1/2SM R04/5000VP6000FT SN FZFG VV009 M04/M04 A2949 RMK AO2 SLP998 SNINCR 1/6 P0006 T10441044")
		assertEquals("-4.4", v[0])
		assertEquals("-4.4", v[1])
		assertEquals("100", v[2])
		assertEquals("999.8", v[3])  // SLP998: below 500 is 10xx.x, from 500 9xx.x
		assertEquals("1.524", v[Metar.RAIN])  // P0006
		assertEquals("10", v[Metar.CLOUDS])
		assertEquals("73", v[Metar.PRESENT_WEATHER])  // SN 73 outranks FZFG 49
		assertEquals("0.80", v[Metar.VISIBILITY])  // 1/2SM
	}

	@Test
	fun `parse falls back to whole degrees without a T group, and leaves out what is missing`() {
		val v = Metar.parse("KXYZ 241750Z VRB03KT 10SM SCT040 03/M06 A3001 RMK AO2 SLPNO")
		assertEquals("3.0", v[0])
		assertEquals("-6.0", v[1])
		assertEquals("52", v[2])
		assertNull(v[3])  // SLPNO
		assertNull(v[4])  // variable wind: no direction
		assertEquals("1.5", v[5])
		// a missing dew point as TT/ (US) or TT/// (WMO)
		for ((metar, temperature) in listOf("KXYZ 241750Z 00000KT 10SM CLR 11/ A3001" to "11.0",
				"KXYZ 241750Z 00000KT 10SM CLR 11/// A3001" to "11.0", "LFRI 021930Z AUTO 14006KT 9000 NSC M04/// Q1029" to "-4.0")) {
			val w = Metar.parse(metar)
			assertEquals(temperature, w[Metar.TEMPERATURE], metar)
			assertNull(w[Metar.DEW_POINT], metar)
			assertNull(w[Metar.RELATIVE_HUMIDITY], metar)
		}
	}

	@Test
	fun `parse gives a calm wind a speed of 0 and no direction, and reads MPS`() {
		val calm = Metar.parse("KPHX 241751Z 00000KT 10SM FEW250 19/02 A3019 RMK AO2")
		assertNull(calm[4])
		assertEquals("0.0", calm[5])
		assertEquals("6.0", Metar.parse("UUEE 241750Z 27006MPS 9999 BKN020 M02/M05 Q1015")[5])
	}

	@Test
	fun `parse rounds wind speed as NOAA does, to hundredths and then tenths`() {
		assertEquals("8.8", Metar.parse("KROC 092054Z 21017G39KT 10SM SCT035 14/09 A2966")[5])  // 8.745 m/s
		assertEquals("16.0", Metar.parse("KROC 092154Z 25031G48KT 10SM BKN040 11/04 A2977")[5])  // 15.947 m/s
	}

	@Test
	fun `parse ignores cloud words in the remarks`() {
		assertNull(Metar.parse("KXYZ 241750Z 24008KT 10SM 20/10 A3001 RMK AO2 FEW020 CB DSNT W")[Metar.CLOUDS])
	}

	@Test
	fun `parse reads past a leading report type, as AWC sends it`() {
		// AWC rawOb, KROC 2026-11-11 05:54
		val v = Metar.parse("METAR KROC 110554Z 24005KT 10SM FEW070 04/03 A2996 RMK AO2 SLP149 T00390028 10122 20039 50001 $")
		assertEquals(mapOf(0 to "3.9", 1 to "2.8", 2 to "93", 3 to "1014.9", 4 to "240", 5 to "2.6", 6 to "0.000", 8 to "2", 10 to "16.09"), v)
	}

	@Test
	fun `parse reads rain from the P group, a trace as 0, and no P group at a gauge as 0`() {
		// GHCNh 2026: KLAA 09 13:53, KLAA 19 14:53, KROC 27 04:54, KLAA 01 00:53
		assertEquals("1.778", Metar.parse("METAR KLAA 091353Z AUTO 02012G18KT 1/2SM SN FZFG VV005 M02/M02 A3000 RMK AO2 SNB1254 SLP170 P0007 T10171022 \$")[Metar.RAIN])
		assertEquals("0.254", Metar.parse("METAR KLAA 191453Z AUTO 00000KT 3/4SM -SN BR OVC021 M03/M04 A3037 RMK AO2 SLP301 P0001 60001 T10331044 53016 \$")[Metar.RAIN])
		assertEquals("0.000", Metar.parse("KROC 270454Z 34012KT 5SM -RA BR BKN010 OVC017 04/03 A2984 RMK AO2 PK WND 33026/0427 RAB52 SLP110 P0000 T00440033 4019400")[Metar.RAIN])
		assertEquals("0.000", Metar.parse("METAR KLAA 010053Z AUTO 20009KT 10SM CLR 03/M05 A3007 RMK AO2 SLP207 T00331050 \$")[Metar.RAIN])
		assertEquals("0.000", Metar.parse("METAR KBLV 051357Z 06011KT 1/4SM +SN FZFG VV009 M04/M05 A3014 RMK AO2A CIG 009V011 SLP215 \$")[Metar.RAIN])
		assertEquals("0.000", Metar.parse("KDEN 020553Z 08008KT 10SM FEW110 FEW220 19/10 A2997 RMK A02 SLP061 T01940100")[Metar.RAIN])  // A02: NOAA's typo for AO2
	}

	@Test
	fun `parse leaves rain out when the gauge is out or the station has none`() {
		assertNull(Metar.parse("METAR KEYW 151653Z COR 16014G21 10SM FEW018 28/23 A3002 RMK AO2 LTG DSNT N SLP171 T02830228 PNO \$")[Metar.RAIN])
		assertNull(Metar.parse("KXYZ 241750Z 24008KT 10SM 09/02 A3001 RMK AO1 SLP165")[Metar.RAIN])
		assertNull(Metar.parse("KXYZ 241750Z 24008KT 10SM 09/02 A3001")[Metar.RAIN])
		// a P group counts without AO2 too
		assertEquals("0.508", Metar.parse("KXYZ 241750Z 24008KT 10SM -RA OVC010 09/08 A3001 RMK P0002")[Metar.RAIN])
	}

	@Test
	fun `parse reads the gust and rounds it like the wind speed`() {
		assertEquals("20.1", Metar.parse("KROC 092054Z 21017G39KT 10SM SCT035 14/09 A2966")[Metar.WIND_GUST])  // 20.063 m/s
		assertEquals("8.8", Metar.parse("METAR KSUS 070254Z 24008G17KT 10SM CLR 22/14 A2986 RMK AO2 SLP106 T02220144")[Metar.WIND_GUST])  // 8.745 m/s
		assertEquals("26.2", Metar.parse("METAR KLAA 161853Z AUTO 35025G51KT 9SM CLR 06/M13 A3006 RMK AO2 PK WND 34051/1848 SLP183 T00561133 \$")[Metar.WIND_GUST])
		assertEquals("12.0", Metar.parse("UUEE 241750Z 27006G12MPS 9999 BKN020 M02/M05 Q1015")[Metar.WIND_GUST])
		assertNull(Metar.parse("KROC 101053Z 28010KT 10SM CLR 11/02 A2992")[Metar.WIND_GUST])
	}

	@Test
	fun `parse leaves out a gust that is a typo`() {
		// GHCNh 2026, KOUN: a gust of 250 kt, and one below the wind speed
		assertNull(Metar.parse("METAR KOUN 052245Z 18015G250KT 10SM CLR 22/06 A2970")[Metar.WIND_GUST])
		assertNull(Metar.parse("METAR KOUN 221945Z 31019G15KT 10SM CLR 08/M11 A3065")[Metar.WIND_GUST])
	}

	@Test
	fun `parse reads visibility in miles, with fractions and bounds, or in meters`() {
		fun vis(metar: String) = Metar.parse(metar)[Metar.VISIBILITY]
		assertEquals("16.09", vis("KROC 101053Z 28010KT 10SM CLR 11/02 A2992"))
		assertEquals("2.41", vis("KROC 101053Z 28010KT 1 1/2SM BR OVC004 11/11 A2992"))
		assertEquals("0.40", vis("KROC 101053Z 28010KT 1/4SM FG VV002 11/11 A2992"))
		assertEquals("0.40", vis("KROC 101053Z AUTO 28010KT M1/4SM FG VV002 11/11 A2992"))  // less than 1/4: its bound
		assertEquals("9.66", vis("KROC 101053Z 28010KT P6SM SKC 11/02 A2992"))
		assertEquals("10.00", vis("UUEE 241750Z 27006MPS 9999 BKN020 M02/M05 Q1015"))
		assertEquals("0.80", vis("EDDF 241750Z 24008KT 0800 FG VV001 02/02 Q1021"))
		assertNull(vis("KLAA 220153Z AUTO VCTS 19/14 A2989 RMK AO2"))  // no visibility group
	}

	@Test
	fun `parse codes present weather by WMO table 4677, the highest group`() {
		fun wx(group: String) = Metar.parse("KXYZ 241750Z 24008KT 3SM $group OVC010 02/01 A3001 RMK AO2")[Metar.PRESENT_WEATHER]
		// the codes NOAA gives in GHCNh (pres_wx_MW1) for these groups
		assertEquals("10", wx("BR"))
		assertEquals("61", wx("-RA"))
		assertEquals("63", wx("RA"))
		assertEquals("65", wx("+RA"))
		assertEquals("71", wx("-SN"))
		assertEquals("73", wx("SN"))
		assertEquals("75", wx("+SN"))
		assertEquals("51", wx("-DZ"))
		assertEquals("53", wx("DZ"))
		assertEquals("45", wx("FG"))
		assertEquals("12", wx("MIFG"))
		assertEquals("45", wx("BCFG"))
		assertEquals("49", wx("FZFG"))
		assertEquals("40", wx("VCFG"))
		assertEquals("5", wx("HZ"))
		assertEquals("4", wx("FU"))
		assertEquals("6", wx("DU"))
		assertEquals("30", wx("BLDU"))
		assertEquals("38", wx("BLSN"))
		assertEquals("17", wx("TS"))
		assertEquals("17", wx("VCTS"))
		assertEquals("16", wx("VCSH"))
		assertEquals("95", wx("-TSRA"))
		assertEquals("95", wx("TSRA"))
		assertEquals("97", wx("+TSRA"))
		assertEquals("80", wx("-SHRA"))
		assertEquals("81", wx("SHRA"))
		assertEquals("85", wx("-SHSN"))
		assertEquals("66", wx("-FZRA"))
		assertEquals("67", wx("FZRA"))
		assertEquals("56", wx("-FZDZ"))
		assertEquals("57", wx("FZDZ"))
		assertEquals("68", wx("-RASN"))
		assertEquals("68", wx("-SNRA"))
		assertEquals("79", wx("-PL"))
		assertEquals("89", wx("-RAGR"))
		assertEquals("18", wx("SQ"))
		assertEquals("8", wx("PO"))
		// where NOAA gives none: the table
		assertEquals("96", wx("TSRAGR"))  // NOAA: 17 and 89
		assertEquals("99", wx("+TSRAGR"))
		assertEquals("79", wx("-FZRAPL"))  // the highest type: ice pellets 79 over freezing rain 66
		assertEquals("58", wx("-DZRA"))
		assertEquals("19", wx("+FC"))
		assertEquals("95", wx("TSUP"))
		assertNull(wx("UP"))  // table 4677 has no code for unknown precipitation
		assertNull(wx("-DR"))
	}

	@Test
	fun `parse picks one code from several groups, a thunderstorm above fog`() {
		assertEquals("61", Metar.parse("KROC 270154Z 27004KT 3SM -RA BR OVC031 08/08 A2977 RMK AO2 SLP085 P0007 T00780078")[Metar.PRESENT_WEATHER])
		assertEquals("17", Metar.parse("KXYZ 241750Z 24008KT 1/2SM VCTS FG VV002 20/20 A3001 RMK AO2")[Metar.PRESENT_WEATHER])  // 17 ranks above 20-49
		assertEquals("95", Metar.parse("KXYZ 241750Z 24008KT 3SM -TSRA BR OVC010 20/19 A3001 RMK AO2")[Metar.PRESENT_WEATHER])
	}

	@Test
	fun `parse reads no present weather from the station, the remarks or a trend`() {
		assertNull(Metar.parse("KROC 101053Z 28010KT 10SM CLR 11/02 A2992 RMK AO2 RAB15E30 TSB20")[Metar.PRESENT_WEATHER])
		assertNull(Metar.parse("EDDF 241750Z 24008KT 9999 SCT020 09/02 Q1021 TEMPO 4000 -SHRA")[Metar.PRESENT_WEATHER])
		assertEquals("10", Metar.parse("METAR KDRA 301853Z AUTO 26006KT 5SM BR CLR 26/M06 A2998 RMK AO2")[Metar.PRESENT_WEATHER])
	}

	@Test
	fun `hasTGroup finds the T group in the remarks only`() {
		// KBLV 2025-01-05: the hourly METAR at :55 and an extra one at :57
		assertEquals(true, Metar.hasTGroup("METAR KBLV 051355Z 06008KT 3/8SM SN FZFG VV009 M04/M05 A3014 RMK AO2A SLP215 P0003 T10361049 \$"))
		assertEquals(false, Metar.hasTGroup("METAR KBLV 051357Z 06011KT 1/4SM +SN FZFG VV009 M04/M05 A3014 RMK AO2A CIG 009V011 SLP215 \$"))
		assertEquals(true, Metar.hasTGroup("KROC 101053Z AUTO 28010KT 10SM CLR 11/// A2992 RMK AO2 T0106"))   // no dew point
		assertEquals(false, Metar.hasTGroup("KROC 101053Z 28010KT 10SM CLR 11/02 A2992"))                    // no remarks
		assertEquals(false, Metar.hasTGroup(""))
		// the T group of a second METAR appended in GHCNh's REM is not this one's
		assertEquals(false, Metar.hasTGroup("KDRA 111753Z AUTO 18019G28KT 10SM CLR 19/M02 A2991 RMK AO2 SLP096 METAR KDRA 111853Z AUTO 18023G32KT 10SM CLR 20/M04 A2989 RMK AO2 SLP088 T02001039"))
	}

	@Test
	fun `firstReport strips GHCNh's message number and the end mark`() {
		assertEquals("METAR KLAA 010053Z AUTO 20009KT 10SM CLR 03/M05 A3007 RMK AO2 SLP207 T00331050 \$",
			Metar.firstReport("MET081METAR KLAA 010053Z AUTO 20009KT 10SM CLR 03/M05 A3007 RMK AO2 SLP207 T00331050 \$="))
		assertEquals("METAR KBLV 051355Z 06008KT RMK AO2A", Metar.firstReport("MET164 METAR KBLV 051355Z 06008KT RMK AO2A"))
		val awc = "METAR KROC 110554Z 24005KT 10SM FEW070 04/03 A2996 RMK AO2 SLP149 T00390028 10122 20039 50001 \$"
		assertEquals(awc, Metar.firstReport(awc))   // AWC's rawOb comes back unchanged
	}

	@Test
	fun `firstReport ends at a ZCZC bulletin or before a second METAR`() {
		// KSAV 2026-02-13: a bulletin after the remarks
		assertEquals("METAR KSAV 131553Z VRB06KT 10SM FEW120 FEW250 13/03 A3022 RMK AO2 SLP234 T01280033",
			Metar.firstReport("METAR KSAV 131553Z VRB06KT 10SM FEW120 FEW250 13/03 A3022 RMK AO2 SLP234 T01280033 ZCZC CAERR7SAV ALL .A SAV 0213 DH1600/PPH 0.00 ZCZC CAEMTRSAV ALL="))
		// a second METAR without a bulletin, with and without its report type, and a correction
		assertEquals("KDRA 111753Z AUTO 18019G28KT RMK AO2 SLP096",
			Metar.firstReport("KDRA 111753Z AUTO 18019G28KT RMK AO2 SLP096 METAR KDRA 111853Z AUTO 18023G32KT RMK AO2 SLP088"))
		assertEquals("KDRA 111753Z AUTO 18019G28KT RMK AO2 SLP096",
			Metar.firstReport("KDRA 111753Z AUTO 18019G28KT RMK AO2 SLP096 KDRA 111853Z AUTO 18023G32KT RMK AO2 SLP088"))
		assertEquals("KNKT 071455Z VRB06KT RMK AO2",
			Metar.firstReport("KNKT 071455Z VRB06KT RMK AO2 METAR COR KNKT 071555Z 20007KT RMK AO2"))
		assertEquals("KNKT 071455Z VRB06KT RMK AO2",
			Metar.firstReport("KNKT 071455Z VRB06KT RMK AO2 KNKT COR 071555Z 20007KT RMK AO2"))
		// a repeated time is not a second report (KNKT 2026-06-06, KBKF)
		assertEquals("METAR KNKT 061755Z COR 061755Z 21010KT 7SM BKN020 BKN100 21/16 A2995 RMK SLP139 T02060156 \$",
			Metar.firstReport("METAR KNKT 061755Z COR 061755Z 21010KT 7SM BKN020 BKN100 21/16 A2995 RMK SLP139 T02060156 \$"))
		// a correction repeating the header: the second is the report (KNKT 2026-04-12)
		assertEquals("COR METAR KNKT 120755Z 35016KT 7SM CLR 02/M08 A3033 RMK AO2 SLP268 P0000 T00221078",
			Metar.firstReport("METAR KNKT 120755Z COR METAR KNKT 120755Z 35016KT 7SM CLR 02/M08 A3033 RMK AO2 SLP268 P0000 T00221078"))
		// the next report's type glued to the end mark (KLAM 2026-03-05)
		assertEquals("KLAM 051950Z AUTO 31025G35KT RMK AO2 T02020034",
			Metar.firstReport("KLAM 051950Z AUTO 31025G35KT RMK AO2 T02020034 \$METAR KLAM 051955Z AUTO 31025G35KT RMK AO2"))
		// a stray report type after the time is not a second report (KNKT 2026-11-07)
		assertEquals("METAR COR KNKT 070755Z METAR 33013G22KT 7SM SKC 04/M01 A2976 RMK 70039101",
			Metar.firstReport("MET074METAR COR KNKT 070755Z METAR 33013G22KT 7SM SKC 04/M01 A2976 RMK 70039101="))
		assertEquals("", Metar.firstReport(""))
	}

	@Test
	fun `parse reads the first report only`() {
		// KDRA 2026-04-11: the bulletin and the next hour's METAR would give 20.0 C and 1008.8 hPa
		val v = Metar.parse("KDRA 111753Z AUTO 18019G28KT 10SM CLR 19/M02 A2991 RMK AO2 PK WND 17029/1705 SLP096 T01891017 10189 " +
			"20128 51013 ZCZC RNORR7DRA ALL .A DRA 0411 DH1800/PPH 0.00 ZCZC RNOMTRDRA ALL METAR KDRA 111853Z AUTO " +
			"18023G32KT 10SM CLR 20/M04 A2989 RMK AO2 PK WND 18034/1842 SLP088 P0002 T02001039")
		assertEquals("18.9", v[Metar.TEMPERATURE])
		assertEquals("1009.6", v[Metar.PRESSURE])
		assertEquals("0.000", v[Metar.RAIN])   // the second METAR's P0002 is not this hour's
		assertEquals(Metar.parse("METAR COR KNKT 070755Z 33013G22KT 7SM SKC 04/M01 A2976 RMK 70039101"),
			Metar.parse("MET074METAR COR KNKT 070755Z METAR 33013G22KT 7SM SKC 04/M01 A2976 RMK 70039101="))
	}

	@Test
	fun `hourly keeps the station's own minute, else the latest with a T group, else the latest`() {
		val h = 1_800_000_000 / 3600 * 3600
		data class R(val epoch: Int, val raw: String)
		fun r(min: Int, t: Boolean, slp: Boolean = true, type: String = "METAR") =
			R(h + min * 60, "$type KXYZ 01${"%04d".format(min / 60 * 100 + min % 60)}Z 24008KT 10SM 09/02 A3001 RMK AO2" +
				(if (slp) " SLP160" else "") + (if (t) " T00941022" else ""))
		fun pick(station: String, vararg r: R) = Metar.hourly(r.toList(), station, { it.epoch }, { it.raw }).map { (it.epoch - h) / 60 }
		assertEquals(listOf(55, 60 + 55), pick("KLAM", r(55, true), r(15, true), r(60 + 55, false), r(60 + 35, false)))
		assertEquals(listOf(55), pick("KBLV", r(55, true), r(57, false)))
		assertEquals(listOf(53), pick("KCYS", r(53, true), r(55, true)))
		assertEquals(listOf(53), pick("kcys", r(53, true), r(55, true)))
		assertEquals(listOf(55), pick("KCYS", r(55, true)))   // no :53 in the hour
		assertEquals(emptyList<Int>(), pick("KROC"))
	}

	@Test
	fun `hourly leaves out SPECIs, by their type or a missing SLP group`() {
		val h = 1_800_000_000 / 3600 * 3600
		data class R(val epoch: Int, val raw: String)
		fun pick(vararg r: R) = Metar.hourly(r.toList(), "KABI", { it.epoch }, { it.raw }).map { (it.epoch - h) / 60 }
		val metar = R(h + 52 * 60, "KABI 152352Z 02008KT 1 3/4SM BR BKN003 OVC007 09/09 A3023 RMK AO2 SLP232 T00940089 \$")
		val speci = R(h + 55 * 60, "SPECI KABI 152355Z 02008KT 2SM BR BKN005 OVC010 09/09 A3023 RMK AO2 SLP232 T00940089 \$")
		val unlabeled = R(h + 56 * 60, "KABI 152356Z 02008KT 2SM BR BKN005 OVC010 09/09 A3023 RMK AO2 T00940089 \$")
		val slpno = R(h + 57 * 60, "KABI 152357Z 02008KT 2SM BR BKN005 OVC010 09/09 A3023 RMK AO2 SLPNO T00940089 \$")
		assertEquals(listOf(52), pick(metar, speci))       // SPECI by its type, even with SLP
		assertEquals(listOf(52), pick(metar, unlabeled))   // no SLP where the hour has one
		assertEquals(listOf(52), pick(metar, slpno))       // SLPNO is no sea level pressure
		assertEquals(listOf(57), pick(unlabeled, slpno))   // no report of the hour has one: the latest
		assertEquals(listOf(56), pick(unlabeled))          // no report of the hour has SLP: kept
		assertEquals(emptyList<Int>(), pick(speci))        // SPECIs only: nothing
		assertEquals(true, Metar.isSpecial("SPECI COR KABI 152355Z 02008KT RMK AO2"))
		assertEquals(true, Metar.isCorrection("METAR KEYW 151653Z COR 16014G21KT 10SM"))
		assertEquals(true, Metar.isCorrection("METAR COR KNKT 070755Z 33013G22KT"))
		assertEquals(true, Metar.isCorrection("KNKT COR 071555Z 20007KT RMK AO2"))
		assertEquals(false, Metar.isCorrection("METAR KEYW 151653Z 16014G21KT 10SM RMK AO2 COR 1655"))   // only the header counts
		assertEquals(true, Metar.isCorrection("METAR KBLV 270155Z AUTO COR 22012KT 10SM CLR 27/17 A2972 RMK AO2A COR 0257"))  // GHCNh, KBLV 2026-03-27
		assertEquals(true, Metar.isCorrection("METAR EGCC 021920Z COR AUTO VRB01KT 9999 NCD 05/04 Q1030"))
		assertEquals(true, Metar.isCorrection("METAR KNKT 061755Z COR 061755Z 21010KT 7SM BKN020"))
		assertEquals(true, Metar.isCorrection("METAR KNKT 120755Z COR METAR KNKT 120755Z 35016KT 7SM CLR"))
		assertEquals(false, Metar.isCorrection("METAR COR KROC 28010KT 10SM CLR 11/02 A2992"))   // no time group
		assertEquals(false, Metar.isCorrection("KXYZ 241750Z VCSH COR 24008KT"))               // past the modifiers
		assertEquals(false, Metar.isSpecial("MET081METAR KABI 152352Z 02008KT RMK AO2 SLP232"))
		assertEquals(true, Metar.hasSeaLevelPressure("MET081METAR KABI 152352Z 02008KT RMK AO2 SLP232="))
		assertEquals(false, Metar.hasSeaLevelPressure("KABI 152352Z 02008KT RMK AO2 PRESRR"))
		// the SLP of an appended second report is not this one's
		assertEquals(false, Metar.hasSeaLevelPressure("KABI 152355Z 02008KT RMK AO2 METAR KABI 160052Z 02008KT RMK AO2 SLP232"))
	}

	@Test
	fun `reportEpoch is the text's own time, in the month nearest the source's`() {
		val nov9 = 1794254100      // 2026-11-09 19:55 UTC, AWC's obsTime of KAFF's late METAR
		assertEquals(nov9 - 86400, Metar.reportEpoch("METAR KAFF 081955Z 20008KT 10SM CLR 17/M02 A3010 RMK AO2A", nov9))
		assertEquals(nov9, Metar.reportEpoch("METAR KAFF 091955Z 20008KT 10SM CLR 17/M02 A3010 RMK AO2A", nov9))
		val jan1 = 1798761600      // 2027-01-01 00:00 UTC: a report of Dec 31 23:54
		assertEquals(jan1 - 360, Metar.reportEpoch("KROC 312354Z 24008KT RMK AO2", jan1 + 3600))
		val nov30 = 1795996800     // 2026-11-30 00:00 UTC: a report of Dec 1 00:05, the month after
		assertEquals(nov30 + 86400 + 300, Metar.reportEpoch("KROC 010005Z 24008KT RMK AO2", nov30 + 86000))
		assertEquals(nov9, Metar.reportEpoch("KROC 241954Z 24008KT RMK AO2", nov9))   // 15 days away: a broken group
		assertEquals(nov9, Metar.reportEpoch("KROC 092599Z 24008KT RMK AO2", nov9))   // no such time
		assertEquals(nov9, Metar.reportEpoch("", nov9))
	}
}
