// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.tabs;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.ColumnInfo;
import androidx.room.Database;
import androidx.room.Ignore;
import androidx.room.Entity;
import androidx.room.PrimaryKey;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

@Database(entities = {
        TabDatabase.Status.class, TabDatabase.OpenTab.class, TabDatabase.Details.class,
        TabDatabase.Group.class, TabDatabase.Recent.class,
        TabDatabase.Reading.class, TabDatabase.Finding.class
}, version = TabDatabase.VERSION)
public abstract class TabDatabase extends RoomDatabase {
    public static final int VERSION = 4;
    public static final String FILE_NAME = "manual-personal-tabs.db";
    public static final String V1_IDENTITY = "697aa6a892fa96e046af1c45addfb052";

    public static final String STATUS_V1 = "CREATE TABLE IF NOT EXISTS `tab_snapshot` ("
            + "`singleton` INTEGER NOT NULL, `revision` INTEGER NOT NULL, `selected` TEXT NOT NULL, "
            + "PRIMARY KEY(`singleton`))";
    public static final String OPEN_TABS_V1 = "CREATE TABLE IF NOT EXISTS `open_tabs` ("
            + "`id` TEXT NOT NULL, `address` TEXT, `position` INTEGER NOT NULL, PRIMARY KEY(`id`))";

    static final String ADD_DETAILS = "CREATE TABLE IF NOT EXISTS `tab_details` ("
            + "`id` TEXT NOT NULL, `title` TEXT NOT NULL, `lastTouchedAt` INTEGER NOT NULL, "
            + "`pinned` INTEGER NOT NULL, `groupId` TEXT, PRIMARY KEY(`id`))";
    static final String ADD_GROUPS = "CREATE TABLE IF NOT EXISTS `tab_groups` ("
            + "`id` TEXT NOT NULL, `name` TEXT NOT NULL, `colour` TEXT NOT NULL, `badge` TEXT, "
            + "`collapsed` INTEGER NOT NULL, `position` INTEGER NOT NULL, PRIMARY KEY(`id`))";
    static final String ADD_RECENT = "CREATE TABLE IF NOT EXISTS `recently_closed_tabs` ("
            + "`id` TEXT NOT NULL, `position` INTEGER NOT NULL, `payload` TEXT NOT NULL, PRIMARY KEY(`id`))";
    static final String INITIAL_DETAILS = "INSERT INTO `tab_details` (`id`, `title`, `lastTouchedAt`, "
            + "`pinned`, `groupId`) SELECT `id`, '', CAST(strftime('%s', 'now') AS INTEGER) * 1000, "
            + "0, NULL FROM `open_tabs`";

    public static final Migration MIGRATION_1_2 = new Migration(1, 2) {
        @Override public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL(ADD_DETAILS);
            db.execSQL(ADD_GROUPS);
            db.execSQL(ADD_RECENT);
            db.execSQL(INITIAL_DETAILS);
        }
    };

    static final String PUT_AWAY_PAGE = "ALTER TABLE `tab_details` ADD COLUMN `putAwayAt` INTEGER";
    static final String PUT_AWAY_GROUP = "ALTER TABLE `tab_groups` ADD COLUMN `putAwayAt` INTEGER";
    static final String GROUP_MADE_AT = "ALTER TABLE `tab_groups` ADD COLUMN `madeAt` INTEGER";
    static final String GROUP_FROM_TRAIL = "ALTER TABLE `tab_groups` ADD COLUMN `fromTrail` INTEGER NOT NULL DEFAULT 0";

    public static final Migration MIGRATION_2_3 = new Migration(2, 3) {
        @Override public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL(PUT_AWAY_PAGE);
            db.execSQL(PUT_AWAY_GROUP);
            db.execSQL(GROUP_MADE_AT);
            db.execSQL(GROUP_FROM_TRAIL);
        }
    };

    static final String ADD_READING = "CREATE TABLE IF NOT EXISTS `group_reading` ("
            + "`groupId` TEXT NOT NULL, `what` TEXT NOT NULL, `word` TEXT, `changedOnly` INTEGER NOT NULL, "
            + "`weekdays` INTEGER NOT NULL, `minute` INTEGER NOT NULL, `enabled` INTEGER NOT NULL, PRIMARY KEY(`groupId`))";
    static final String ADD_RESULT = "CREATE TABLE IF NOT EXISTS `group_reading_page` ("
            + "`groupId` TEXT NOT NULL, `readAt` INTEGER NOT NULL, `position` INTEGER NOT NULL, "
            + "`address` TEXT NOT NULL, `name` TEXT NOT NULL, `what` TEXT NOT NULL, `word` TEXT, "
            + "`value` TEXT, `state` TEXT NOT NULL, `signature` BLOB, PRIMARY KEY(`groupId`, `readAt`, `position`))";

    public static final Migration MIGRATION_3_4 = new Migration(3, VERSION) {
        @Override public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL(ADD_READING);
            db.execSQL(ADD_RESULT);
        }
    };

    public abstract TabDao snapshot();

    @Entity(tableName = "group_reading")
    public static class Reading {
        @NonNull @PrimaryKey public final String groupId;
        @NonNull public final String what;
        @Nullable public final String word;
        public final boolean changedOnly;
        public final int weekdays;
        public final int minute;
        public final boolean enabled;

        public Reading(@NonNull String groupId, @NonNull String what, @Nullable String word,
                boolean changedOnly, int weekdays, int minute, boolean enabled) {
            this.groupId = groupId;
            this.what = what;
            this.word = word;
            this.changedOnly = changedOnly;
            this.weekdays = weekdays;
            this.minute = minute;
            this.enabled = enabled;
        }
    }

    @Entity(tableName = "group_reading_page", primaryKeys = {"groupId", "readAt", "position"})
    public static class Finding {
        @NonNull public final String groupId;
        public final long readAt;
        public final int position;
        @NonNull public final String address;
        @NonNull public final String name;
        @NonNull public final String what;
        @Nullable public final String word;
        @Nullable public final String value;
        @NonNull public final String state;
        @Nullable public final byte[] signature;

        public Finding(@NonNull String groupId, long readAt, int position, @NonNull String address,
                @NonNull String name, @NonNull String what, @Nullable String word,
                @Nullable String value, @NonNull String state, @Nullable byte[] signature) {
            this.groupId = groupId;
            this.readAt = readAt;
            this.position = position;
            this.address = address;
            this.name = name;
            this.what = what;
            this.word = word;
            this.value = value;
            this.state = state;
            this.signature = signature;
        }
    }

    @Entity(tableName = "tab_snapshot")
    public static class Status {
        @PrimaryKey public final int singleton;
        public final long revision;
        @NonNull public final String selected;

        public Status(int singleton, long revision, @NonNull String selected) {
            this.singleton = singleton;
            this.revision = revision;
            this.selected = selected;
        }
    }

    @Entity(tableName = "open_tabs")
    public static class OpenTab {
        @NonNull @PrimaryKey public final String id;
        @Nullable public final String address;
        public final int position;

        public OpenTab(@NonNull String id, @Nullable String address, int position) {
            this.id = id;
            this.address = address;
            this.position = position;
        }
    }

    @Entity(tableName = "tab_details")
    public static class Details {
        @NonNull @PrimaryKey public final String id;
        @NonNull public final String title;
        public final long lastTouchedAt;
        public final boolean pinned;
        @Nullable public final String groupId;

        @Nullable public final Long putAwayAt;

        @Ignore public Details(@NonNull String id, @NonNull String title, long lastTouchedAt,
                boolean pinned, @Nullable String groupId) {
            this(id, title, lastTouchedAt, pinned, groupId, null);
        }

        public Details(@NonNull String id, @NonNull String title, long lastTouchedAt,
                boolean pinned, @Nullable String groupId, @Nullable Long putAwayAt) {
            this.putAwayAt = putAwayAt;
            this.id = id;
            this.title = title;
            this.lastTouchedAt = lastTouchedAt;
            this.pinned = pinned;
            this.groupId = groupId;
        }
    }

    @Entity(tableName = "tab_groups")
    public static class Group {
        @NonNull @PrimaryKey public final String id;
        @NonNull public final String name;
        @NonNull public final String colour;
        @Nullable public final String badge;
        public final boolean collapsed;
        public final int position;

        @Nullable public final Long putAwayAt;
        @Nullable public final Long madeAt;
        @ColumnInfo(defaultValue = "0") public final boolean fromTrail;

        @Ignore public Group(@NonNull String id, @NonNull String name, @NonNull String colour, @Nullable String badge,
                boolean collapsed, int position) {
            this(id, name, colour, badge, collapsed, position, null, null, false);
        }

        public Group(@NonNull String id, @NonNull String name, @NonNull String colour, @Nullable String badge,
                boolean collapsed, int position, @Nullable Long putAwayAt, @Nullable Long madeAt, boolean fromTrail) {
            this.putAwayAt = putAwayAt;
            this.madeAt = madeAt;
            this.fromTrail = fromTrail;
            this.id = id;
            this.name = name;
            this.colour = colour;
            this.badge = badge;
            this.collapsed = collapsed;
            this.position = position;
        }
    }

    @Entity(tableName = "recently_closed_tabs")
    public static class Recent {
        @NonNull @PrimaryKey public final String id;
        public final int position;
        @NonNull public final String payload;

        public Recent(@NonNull String id, int position, @NonNull String payload) {
            this.id = id;
            this.position = position;
            this.payload = payload;
        }
    }
}
