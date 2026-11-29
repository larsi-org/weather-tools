package org.larsi.dev

import java.io.File
import java.nio.charset.Charset

import org.larsi.util.Icao

object Parser
{
	val ishData = mutableMapOf<String, String>()

	@JvmStatic
	fun inStations(call: String): Icao? = Icao.entries.find { it.name == call }

	@JvmStatic
	fun parseIshHistory() {
		val duplicates = mutableMapOf<String, Int>()
		for (entry in Icao.entries)
			duplicates[entry.name] = 0

		// final URL stations =new
		// URL("ftp://ftp.ncdc.noaa.gov/pub/data/noaa/isd-history.txt");
		// BufferedReader in = new BufferedReader(new
		// InputStreamReader(stations.openStream()));
		File("doc/isd-history.txt").useLines(Charset.defaultCharset()) { lines ->
		for (l in lines) {
			if (l.length < 99)
				continue

			val usaf = l.substring(0, 6)
			val wban = l.substring(7, 12)
			val name = l.substring(13, 42).trim()
			val ctry = l.substring(43, 45).trim().uppercase()
			val state = l.substring(48, 50).trim().uppercase()
			val call = l.substring(51, 55).trim().uppercase()
			val lat = l.substring(57, 64).trim()
			val lon = l.substring(65, 73).trim()
			val elev = l.substring(74, 81).trim()
			val start = l.substring(82, 90).trim()
			val end = l.substring(91, 99).trim()

			if (start.equals("NO DATA", ignoreCase = true) || end.equals("NO DATA", ignoreCase = true) ||
					name.isEmpty() || call.isEmpty() ||
					lat == "-99.999" || lon == "-999.999" || lat == "-9999.9" ||
					usaf == "999999" || wban == "99999" ||
					!call.startsWith("K") || call.matches(Regex(".*[0-9].*")) || ctry != "US")
				continue

			val endYear = end.substring(0, 4).toInt()
			val startYear = start.substring(0, 4).toInt()
			if (endYear < 2020 || startYear >= 2015)
				continue

			val stationsEntry = inStations(call) ?: continue

			duplicates[call] = if (duplicates.containsKey(call)) 1 + duplicates[call]!! else 1

			ishData[call] =
					"${stationsEntry.priority}\"$call\", \"$usaf-$wban\", \"$ctry\", \"$state\", \"$lat\", \"$lon\", \"$elev\", \"${stationsEntry.stationName}\", \"${stationsEntry.priority}\""

		}
		}

		println("Duplicates: ")
		for (entry in duplicates.entries) {
			val key = entry.key
			val value = entry.value
			if (value != 1)
				println("$key => $value")
		}
		println()
	}

	@JvmStatic
	fun main(args: Array<String>) {
		try {
			parseIshHistory()

			for (entry in ishData.entries)
				println("\t\t{ ${entry.value} },")

		} catch (e: Exception) {
			e.printStackTrace()
		}
	}

}