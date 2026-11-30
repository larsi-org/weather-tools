# Plan: partition weather_log by year

Status (2026-11-30): written down, not started. Nothing needs it yet: one table is fine at about
1 GB a year. Start it when there is a concrete reason, such as loading 2025 (or earlier) or dropping
an old year. Nothing in the site, the API or the harvesters changes; this is one `ALTER TABLE` on
prod and one small `ALTER` a year after that.

## 1. Why partitions, and not a table per year

`weather_log` in `larsi-weather2` (prod, 2026-11-30): 21.2M rows for Jan-Nov 2026, 255 MB data,
696 MB index (MyISAM, MariaDB 10.11, 512 MB key cache). So a year is about 23M rows and 1 GB.

A table per year (`weather2026_log`, ...) was considered and rejected:

- It makes no query faster. Every read seeks `(prefix, channel, epoch)` and reads a range; the
  depth of that index barely changes between 1 GB and 5 GB, and the key cache holds what is read
  (the last days and weeks), whatever else the table holds.
- Every reader whose range crosses a New Year would have to query two tables and merge them: the
  CYD's 3 days, the report page's 30 days, the history graphs, a paged API read. The API is a
  stable interface whose `since`/`until` paging works on any range; a year-only API would move that
  splitting into every client.
- The writers would have to pick a table per row; GHCNh files and `fill` span year ends.

MariaDB's `PARTITION BY RANGE (epoch)` stores each year in its own files (`.MYD`/`.MYI` per
partition) under the one table name, so the code keeps querying `weather_log`. What a year table
would have given, partitions give too:

- **Dropping a year** is `ALTER TABLE weather_log DROP PARTITION p2025`: instant, no long `DELETE`.
- **Adding an old year** (2025) is one more partition; queries on 2026 never read it.
- **Maintenance per year**: `OPTIMIZE`/`REBUILD PARTITION` one year; a reload of a year could go
  into a copy and be swapped in with `EXCHANGE PARTITION`.
- **Pruning**: a query with an `epoch` range reads only the partitions it covers.

## 2. What the queries do with partitions

The partition key `epoch` is in the unique key `uniq_station_sensor_epoch (prefix, channel,
epoch)`, which MariaDB requires of every unique key; `idx_station_epoch` is not unique. So both
indexes stay as they are, one copy per partition.

| Query | Has an epoch range | With partitions |
|---|---|---|
| `api/weather/data` (`lib/api/csv-data.php`), `history`, AviationWeather's `DELETE ... BETWEEN`, Ghcnh's `DELETE`/`COUNT` on its runs | yes | pruned to the years in range |
| `api/weather/current` (join on `epoch = location.last_epoch`) | no, an equality from a join | one index seek per partition |
| `api/weather/sensors` (count, min, max per channel), `yyyymm` (MIN/MAX epoch, months), Zeus's `MAX(epoch)` per prefix | no | every partition, the same rows as today |

The last two rows cost one extra index seek per year, nothing that shows at a few partitions.

## 3. Steps

1. **Check on the local copy** (`reseed-local-db.sh` first; local is MariaDB 11.8, prod 10.11, so
   check the plan output on prod too with read-only `EXPLAIN PARTITIONS`):
   - the `ALTER` below runs and the row count is unchanged;
   - `EXPLAIN PARTITIONS` of a `data` page, `history` and a harvester `DELETE` lists only the
     partitions in range;
   - every weather page and API endpoint answers the same as before (compare the CSV/JSON);
   - whether a write to an old partition locks only that partition (MyISAM takes table locks; with
     partitions MariaDB may lock all of them - run a long `UPDATE` on p2025-like data in one
     session and an `INSERT` into the current year in another). This decides whether "maintenance
     on an old year does not block the harvester" holds.
2. **On prod, between the :15 and :45 runs** (the `ALTER` copies the whole table, about 1 GB, so
   expect a few minutes with the table locked; time it on local first). Lars runs it; show the SQL
   and the check queries first:

   ```sql
   USE `larsi-weather2`;
   SELECT COUNT(*), MIN(epoch), MAX(epoch) FROM weather_log;   -- before

   ALTER TABLE weather_log PARTITION BY RANGE (epoch) (
     PARTITION p2026 VALUES LESS THAN (1798761600),  -- 2027-01-01 00:00 UTC
     PARTITION p2027 VALUES LESS THAN (1830297600),  -- 2028-01-01
     PARTITION pmax  VALUES LESS THAN MAXVALUE
   );

   SELECT COUNT(*), MIN(epoch), MAX(epoch) FROM weather_log;   -- after: the same
   SELECT PARTITION_NAME, TABLE_ROWS FROM information_schema.PARTITIONS
   WHERE TABLE_SCHEMA = 'larsi-weather2' AND TABLE_NAME = 'weather_log';
   ```

   Data before 2026 (if 2025 is ever loaded) needs a partition below p2026 first:
   `PARTITION p2025 VALUES LESS THAN (1767225600)` (2026-01-01). Years are cut in UTC, like every
   `epoch`.
3. **Every December**, while the coming year's partition is still empty, add the year after it.
   `pmax` holds no rows then, so this rewrites nothing:

   ```sql
   ALTER TABLE weather_log REORGANIZE PARTITION pmax INTO (
     PARTITION p2028 VALUES LESS THAN (1861920000),  -- 2029-01-01
     PARTITION pmax  VALUES LESS THAN MAXVALUE
   );
   ```

   Forgetting it is harmless: rows land in `pmax` and the reorganize then copies them.
4. **Afterwards**: `sql/weather2.sql` gets the `PARTITION BY` clause; `reseed-local-db.sh` copies
   the schema with `mariadb-dump --no-data`, which keeps the partitions, so the local copy is
   partitioned too (check it).

## 4. Rollback

`ALTER TABLE weather_log REMOVE PARTITIONING` puts the rows back into one table (a full copy again,
so between runs).
