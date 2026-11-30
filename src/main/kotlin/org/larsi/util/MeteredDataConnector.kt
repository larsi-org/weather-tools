package org.larsi.util

import java.io.Closeable
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Statement
import java.util.logging.Logger

class MeteredDataConnector : Closeable
{
	enum class DataBaseType(
		val className: String,
		val buildUrl: (host: String, db: String) -> String)
	{
		MySQL(
	        className = "com.mysql.cj.jdbc.Driver",
	        buildUrl = { host, db -> "jdbc:mysql://$host/$db?allowMultiQueries=true" }),
		Postgres(
	        className = "org.postgresql.Driver",
	        buildUrl = { host, db -> "jdbc:postgresql://$host/$db" })
	}

	companion object {
		private val LOG = Logger.getLogger(MeteredDataConnector::class.java.name)

		val DATA_BASE_TYPE = DataBaseType.MySQL

		/** larsi-weather2's table of readings, named like larsi-sensors' `{prefix}_log` tables. It
		 *  replaces `log` (doc/channels-plan.md: loaded next to it, then the site and the writers
		 *  switch over, and `log` is dropped). */
		const val WEATHER_LOG = "weather_log"

		private val TABLE_NAME = Regex("""^[a-z][a-z0-9_]*$""")

		/** `--table <name>` taken out of a command line: the table to write and read instead of
		 *  [WEATHER_LOG], and the other arguments. Only a lowercase name ([a-z0-9_]) is accepted,
		 *  since it goes into SQL as is. */
		@JvmStatic
		fun tableOption(args: List<String>): Pair<String, List<String>> {
			val i = args.indexOf("--table")
			if (i < 0) return WEATHER_LOG to args
			val name = args.getOrNull(i + 1)
			require(name != null && TABLE_NAME.matches(name)) { "--table takes a lowercase table name" }
			return name to args.filterIndexed { j, _ -> j != i && j != i + 1 }
		}

		/** All of one station's values for one observation as a single multi-row INSERT into
		 *  `table`. The table is MyISAM (no transactions), but a reader sees one statement's rows
		 *  all together or not at all, so a reader never gets part of an observation: the unit a
		 *  client can rely on is one station at one epoch. Named columns, so an added column cannot
		 *  break it. IGNORE: a value whose (prefix, channel, epoch) is already logged is skipped,
		 *  not added twice (the table's unique key), so a rerun never duplicates a reading. */
		@JvmStatic
		fun insertLogRowsSQL2(table: String, prefix: String, epoch: Int, values: Map<Int, Any?>): String =
			"INSERT IGNORE INTO $table (epoch, prefix, channel, value) VALUES " +
				values.entries.joinToString(", ") { (sensorID, value) -> "($epoch, '$prefix', $sensorID, $value)" }
	}

	private var sqlConnection: Connection? = null

	private var sqlStatement: Statement? = null

	/** The weather readings table the log methods below use ([WEATHER_LOG] unless a tool's
	 *  `--table` names another). */
	val logTable: String

	constructor(db: String, logTable: String = WEATHER_LOG) {
		this.logTable = logTable
		connect(db)
	}

	/**
	 * Reads the credentials and attempts to make a connection to the correct database.<br></br>
	 */
	private fun connect(db: String) {
		val credentials = WeatherToolsConfig.database!!
		connect(
			DATA_BASE_TYPE.className,
			DATA_BASE_TYPE.buildUrl(credentials["host"]!!, db),
			credentials["username"],
			credentials["password"]
		)
	}

	/**
	 * Reads the credentials and attempts to make a connection to the correct database.<br></br>
	 */
	private fun connect(className: String, url: String, username: String?, password: String?) {
		LOG.info("Connecting to \"$url\"")

		Class.forName(className)
		sqlConnection = if (username == null || password == null) DriverManager.getConnection(url) else DriverManager.getConnection(url, username, password)
		sqlStatement = sqlConnection!!.createStatement()
	}

	/**
	 * Attempts to submit the statement given<br></br>
	 * Usually a 'SELECT' statement
	 */
	@Throws(SQLException::class)
	fun executeQuery(s: String): ResultSet =
		sqlStatement!!.executeQuery(s)

	/**
	 * Attempts to submit the statement given<br></br>
	 * Usually an 'INSERT' 'DELETE' or 'UPDATE' statement
	 */
	@Throws(SQLException::class)
	fun executeUpdate(s: String): Int =
		sqlStatement!!.executeUpdate(s)

	@Throws(SQLException::class)
	fun clearBatch() =
		sqlStatement!!.clearBatch()

	@Throws(SQLException::class)
	fun addBatch(sqlString: String) =
		sqlStatement!!.addBatch(sqlString)

	@Throws(SQLException::class)
	fun executeBatch(): IntArray =
		sqlStatement!!.executeBatch()

	/**
	 * Close the statement and connection
	 */
	@Throws(SQLException::class)
	override fun close()
	{
		sqlStatement!!.close()
		sqlConnection!!.close()
	}

	fun insertLogSQL2(stationId: String, dateTime: Int, sensorID: Int, value: Any?): String =
		"INSERT IGNORE INTO $logTable VALUES ($dateTime, '$stationId', $sensorID, $value)"

	fun emptyLogSQL2(prefix: String, sensorID: Int): String =
		"DELETE FROM $logTable WHERE prefix='$prefix' AND channel=$sensorID"

	fun cleanLogSQL2(prefix: String, sensorIDs: String, timeMin: Int, timeMax: Int): String =
		"DELETE FROM $logTable WHERE prefix='$prefix' AND channel IN ($sensorIDs) AND epoch >= $timeMin AND epoch <= $timeMax"

	fun updateLastEpochSQL2(prefix: String, epoch: Int): String =
		"UPDATE location SET last_epoch=$epoch WHERE prefix='$prefix'"

	fun optimizeTable(name: String): String =
		"OPTIMIZE TABLE $name"

	@Throws(SQLException::class)
	fun getMaxDateTimeLog2(prefix: String, sensorID: Int): Int =
		queryList("SELECT MAX(epoch) FROM $logTable WHERE prefix='$prefix' AND channel=$sensorID") { it.getInt(1) }.first()

	@Throws(SQLException::class)
	fun getMaxDateTimeLog2(prefix: String, sensorIDs: String): Int =
		queryList("SELECT MAX(epoch) FROM $logTable WHERE prefix='$prefix' AND channel IN ($sensorIDs)") { it.getInt(1) }.first()

	@Throws(SQLException::class)
	fun <T> queryList(statement: String, mapper: (ResultSet) -> T): List<T> {
		val result = executeQuery(statement)
		val list = mutableListOf<T>()
		while (result.next())
			list.add(mapper(result))
		result.close()
		return list
	}
}
