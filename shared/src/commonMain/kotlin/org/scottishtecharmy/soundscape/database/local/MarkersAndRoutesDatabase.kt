package org.scottishtecharmy.soundscape.database.local

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import org.scottishtecharmy.soundscape.database.local.dao.RouteDao
import org.scottishtecharmy.soundscape.database.local.model.MarkerEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteMarkerCrossRef
import org.scottishtecharmy.soundscape.database.local.model.RouteWayEntity

/**
 * The first migration this database has ever had, so it is also what establishes that it has any:
 * both platform database builders have to pass it to `addMigrations`, or an existing install throws
 * on open instead of upgrading.
 *
 * Every column is additive - nullable, or with a default - and route_ways is a new table, so every
 * row already in the database is left exactly as it was: a marker the user saved by hand has a
 * null `source`, which is what marks it as theirs, and no route is `checked`, as none has a path to
 * check. See MarkerEntity, RouteEntity and RouteWayEntity for what each one is for.
 */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE markers ADD COLUMN source TEXT")
        connection.execSQL("ALTER TABLE markers ADD COLUMN reverseDirection TEXT")
        connection.execSQL("ALTER TABLE routes ADD COLUMN checked INTEGER NOT NULL DEFAULT 0")
        // The path a recorded route was walked along - see RouteWayEntity. Copied from what Room
        // generates for the entity, which it checks the table against on open.
        connection.execSQL(
            "CREATE TABLE IF NOT EXISTS `route_ways` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`route_id` INTEGER NOT NULL, `way_order` INTEGER NOT NULL, `osm_id` INTEGER NOT NULL, " +
                "`way_class` TEXT, `way_name` TEXT, `geometry` TEXT NOT NULL, " +
                "`uncertain` INTEGER NOT NULL DEFAULT 0)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_route_ways_route_id` ON `route_ways` (`route_id`)"
        )
    }
}

@Database(
    entities = [
        RouteEntity::class, MarkerEntity::class, RouteMarkerCrossRef::class, RouteWayEntity::class
    ],
    version = 2,
    exportSchema = false
)
@ConstructedBy(MarkersAndRoutesDatabaseConstructor::class)
abstract class MarkersAndRoutesDatabase : RoomDatabase() {
    abstract fun routeDao(): RouteDao
}

// Room KMP generates the implementation via KSP
@Suppress("NO_ACTUAL_FOR_EXPECT")
expect object MarkersAndRoutesDatabaseConstructor :
    RoomDatabaseConstructor<MarkersAndRoutesDatabase> {
    override fun initialize(): MarkersAndRoutesDatabase
}
