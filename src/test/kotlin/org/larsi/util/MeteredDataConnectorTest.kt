package org.larsi.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class MeteredDataConnectorTest
{
	@Test
	fun `MySQL buildUrl includes host, db, and allowMultiQueries`()
	{
		assertEquals("jdbc:mysql://larsi.org/larsi-weather?allowMultiQueries=true", MeteredDataConnector.DataBaseType.MySQL.buildUrl("larsi.org", "larsi-weather"))
	}

	@Test
	fun `Postgres buildUrl includes host and db, no allowMultiQueries`()
	{
		assertEquals("jdbc:postgresql://larsi.org/larsi-weather", MeteredDataConnector.DataBaseType.Postgres.buildUrl("larsi.org", "larsi-weather"))
	}

	@Test
	fun `each database type has its JDBC driver class name`()
	{
		assertEquals("com.mysql.cj.jdbc.Driver", MeteredDataConnector.DataBaseType.MySQL.className)
		assertEquals("org.postgresql.Driver", MeteredDataConnector.DataBaseType.Postgres.className)
	}

	@Test
	fun `insertLogRowsSQL2 writes a whole observation as one INSERT with named columns`()
	{
		assertEquals(
			"INSERT IGNORE INTO weather_log (epoch, prefix, channel, value) VALUES (1795110720, 'kroc', 0, -1.7), (1795110720, 'kroc', 2, 81), (1795110720, 'kroc', 5, 4.6)",
			MeteredDataConnector.insertLogRowsSQL2("weather_log", "kroc", 1795110720, linkedMapOf(0 to "-1.7", 2 to "81", 5 to "4.6")))
	}

	@Test
	fun `tableOption takes --table and its name out of the arguments`()
	{
		assertEquals("weather_log" to listOf("load", "2026"), MeteredDataConnector.tableOption(listOf("load", "2026")))
		assertEquals("log" to listOf("load", "--dry-run", "2026", "kroc"),
			MeteredDataConnector.tableOption(listOf("load", "--dry-run", "--table", "log", "2026", "kroc")))
		for (bad in listOf(listOf("--table"), listOf("--table", "log; DROP"), listOf("--table", "Log"), listOf("--table", "--dry-run")))
			assertThrows(IllegalArgumentException::class.java) { MeteredDataConnector.tableOption(bad) }
	}
}
