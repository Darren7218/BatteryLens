package com.darren.batterylens;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Bounded local SQLite storage for readings, sessions, chargers, gaming, alerts, and resistance. */
final class TrendRepository extends SQLiteOpenHelper {
    private static final String TABLE = "readings";
    private static final String SESSIONS_TABLE = "sessions";
    private static final String CHARGERS_TABLE = "charger_profiles";
    private static final String GAMING_TABLE = "gaming_sessions";
    private static final String ALERTS_TABLE = "alert_history";
    private static final String RESISTANCE_TABLE = "resistance_samples";

    private static final String OLD_KEY = "live_trends_v1";
    private static final String MIGRATED = "trend_database_migrated_v1";
    private static final String SESSIONS_KEY = "calibration_sessions_v2";
    private static final String LEGACY_CALIBRATIONS = "calibrations";
    private static final String SESSIONS_MIGRATED = "session_database_migrated_v1";
    private static final int DEFAULT_MAX_POINTS = 10_000;
    private static final int MAX_SESSIONS = 120;
    private static final int MAX_GAMING_SESSIONS = 120;
    private static final int MAX_ALERTS = 60;
    private static final int MAX_RESISTANCE = 120;
    private static final int PRUNE_INTERVAL = 24;

    private final Context context;
    private boolean trendMigrationChecked;
    private boolean sessionMigrationChecked;
    private int insertsSincePrune;
    private SQLiteStatement insertReadingStmt;
    private SQLiteStatement insertSessionStmt;

    TrendRepository(Context context) {
        super(context, "battery_trends.db", null, 4);
        this.context = context.getApplicationContext();
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE readings (time INTEGER PRIMARY KEY, elapsed INTEGER NOT NULL, "
                + "boot INTEGER NOT NULL, soc REAL, ma REAL, temp REAL, plugged INTEGER NOT NULL, "
                + "screen INTEGER, hotspot INTEGER NOT NULL, power_w REAL, volt_mv INTEGER, bypass INTEGER NOT NULL DEFAULT 0)");
        createSessionsTable(db);
        createV4Tables(db);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            createSessionsTable(db);
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE readings ADD COLUMN power_w REAL");
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE readings ADD COLUMN volt_mv INTEGER");
            db.execSQL("ALTER TABLE readings ADD COLUMN bypass INTEGER NOT NULL DEFAULT 0");
            createV4Tables(db);
        }
    }

    private static void createSessionsTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS sessions ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "end_time INTEGER NOT NULL, "
                + "json TEXT NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sessions_end_time ON sessions(end_time)");
    }

    private static void createV4Tables(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS " + CHARGERS_TABLE + " ("
                + "key TEXT PRIMARY KEY, "
                + "custom_name TEXT, "
                + "plug_type INTEGER NOT NULL DEFAULT 0, "
                + "max_w REAL, "
                + "max_mv INTEGER NOT NULL DEFAULT 0, "
                + "last_seen INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE IF NOT EXISTS " + GAMING_TABLE + " ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "start_time INTEGER NOT NULL, "
                + "end_time INTEGER NOT NULL, "
                + "json TEXT NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_gaming_end_time ON " + GAMING_TABLE + "(end_time)");
        db.execSQL("CREATE TABLE IF NOT EXISTS " + ALERTS_TABLE + " ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "time INTEGER NOT NULL, "
                + "kind TEXT NOT NULL, "
                + "title TEXT NOT NULL, "
                + "message TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS " + RESISTANCE_TABLE + " ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "time INTEGER NOT NULL, "
                + "ohm REAL NOT NULL, "
                + "delta_mv REAL NOT NULL, "
                + "delta_ma REAL NOT NULL, "
                + "soc REAL, "
                + "temp_c REAL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_resistance_time ON " + RESISTANCE_TABLE + "(time)");
    }

    private SQLiteDatabase database() {
        SQLiteDatabase db = getWritableDatabase();
        if (!trendMigrationChecked) {
            SharedPreferences p = context.getSharedPreferences(CalibrationStore.PREFS, 0);
            if (!p.getBoolean(MIGRATED, false)) {
                String old = p.getString(OLD_KEY, "[]");
                db.beginTransactionNonExclusive();
                try {
                    JSONArray entries = new JSONArray(old == null ? "[]" : old);
                    for (int i = 0; i < entries.length(); i++) {
                        TrendPoint point = TrendPoint.fromJson(entries.optJSONObject(i));
                        if (point != null) insertReading(db, point);
                    }
                    db.setTransactionSuccessful();
                } catch (org.json.JSONException e) {
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
                p.edit().putBoolean(MIGRATED, true).remove(OLD_KEY).apply();
            }
            trendMigrationChecked = true;
        }
        return db;
    }

    private SQLiteDatabase sessionDatabase() {
        SQLiteDatabase db = database();
        if (!sessionMigrationChecked) {
            SharedPreferences p = context.getSharedPreferences(CalibrationStore.PREFS, 0);
            if (!p.getBoolean(SESSIONS_MIGRATED, false)) {
                migrateSessionsFromPrefs(db, p);
            }
            sessionMigrationChecked = true;
        }
        return db;
    }

    private void migrateSessionsFromPrefs(SQLiteDatabase db, SharedPreferences p) {
        db.beginTransactionNonExclusive();
        try {
            if (p.contains(SESSIONS_KEY)) {
                String raw = p.getString(SESSIONS_KEY, "[]");
                JSONArray arr = new JSONArray(raw == null ? "[]" : raw);
                int start = Math.max(0, arr.length() - MAX_SESSIONS);
                for (int i = start; i < arr.length(); i++) {
                    JSONObject obj = arr.optJSONObject(i);
                    CalibrationStore.Session s = CalibrationStore.Session.fromJson(obj);
                    if (s != null) insertSession(db, s);
                }
            } else if (p.contains(LEGACY_CALIBRATIONS)) {
                List<CalibrationStore.Session> legacy = CalibrationStore.parseLegacyString(p.getString(LEGACY_CALIBRATIONS, ""));
                int start = Math.max(0, legacy.size() - MAX_SESSIONS);
                for (int i = start; i < legacy.size(); i++) {
                    insertSession(db, legacy.get(i));
                }
            }
            db.setTransactionSuccessful();
        } catch (Exception ignored) {
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        p.edit().putBoolean(SESSIONS_MIGRATED, true).remove(SESSIONS_KEY).remove(LEGACY_CALIBRATIONS).apply();
    }

    private void insertReading(SQLiteDatabase db, TrendPoint p) {
        if (insertReadingStmt == null) {
            insertReadingStmt = db.compileStatement(
                    "INSERT OR REPLACE INTO readings (time,elapsed,boot,soc,ma,temp,plugged,screen,hotspot,power_w,volt_mv,bypass) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?)");
        }
        insertReadingStmt.clearBindings();
        insertReadingStmt.bindLong(1, p.time);
        insertReadingStmt.bindLong(2, p.elapsed);
        insertReadingStmt.bindLong(3, p.boot);
        if (MeasurementRules.validSoc(p.soc)) insertReadingStmt.bindDouble(4, p.soc); else insertReadingStmt.bindNull(4);
        if (Double.isFinite(p.currentMa)) insertReadingStmt.bindDouble(5, p.currentMa); else insertReadingStmt.bindNull(5);
        if (Double.isFinite(p.temperatureC)) insertReadingStmt.bindDouble(6, p.temperatureC); else insertReadingStmt.bindNull(6);
        insertReadingStmt.bindLong(7, p.plugged ? 1L : 0L);
        if (p.screenKnown) insertReadingStmt.bindLong(8, p.interactive ? 1L : 0L); else insertReadingStmt.bindNull(8);
        insertReadingStmt.bindLong(9, p.hotspotMarked ? 1L : 0L);
        if (Double.isFinite(p.powerW)) insertReadingStmt.bindDouble(10, p.powerW); else insertReadingStmt.bindNull(10);
        if (p.voltageMv > 0) insertReadingStmt.bindLong(11, p.voltageMv); else insertReadingStmt.bindNull(11);
        insertReadingStmt.bindLong(12, p.bypassActive ? 1L : 0L);
        insertReadingStmt.executeInsert();
    }

    private void insertSession(SQLiteDatabase db, CalibrationStore.Session s) {
        if (insertSessionStmt == null) {
            insertSessionStmt = db.compileStatement("INSERT INTO sessions (end_time, json) VALUES (?, ?)");
        }
        insertSessionStmt.clearBindings();
        insertSessionStmt.bindLong(1, s.endTime);
        insertSessionStmt.bindString(2, s.toJson().toString());
        insertSessionStmt.executeInsert();
    }

    void add(TrendPoint p, long earliest, long now) {
        add(p, earliest, now, DEFAULT_MAX_POINTS);
    }

    void add(TrendPoint p, long earliest, long now, int maxPoints) {
        SQLiteDatabase db = database();
        boolean prune = insertsSincePrune == 0 || insertsSincePrune >= PRUNE_INTERVAL;
        int limit = Math.max(500, maxPoints);
        db.beginTransactionNonExclusive();
        try {
            insertReading(db, p);
            if (prune) {
                pruneReadings(db, earliest, now, limit);
                insertsSincePrune = 1;
            } else {
                insertsSincePrune++;
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        SelfMetrics.recordDbWrite(context);
    }

    private void pruneReadings(SQLiteDatabase db, long earliest, long now, int maxPoints) {
        db.delete(TABLE, "time < ? OR time > ?", new String[]{Long.toString(earliest), Long.toString(now)});
        try (Cursor cutoff = db.rawQuery("SELECT time FROM readings ORDER BY time DESC LIMIT 1 OFFSET "
                + (maxPoints - 1), null)) {
            if (cutoff.moveToFirst()) db.delete(TABLE, "time < ?", new String[]{Long.toString(cutoff.getLong(0))});
        }
    }

    int purgeOlderThan(long earliest, int maxPoints) {
        SQLiteDatabase db = database();
        long now = System.currentTimeMillis();
        int removed = db.delete(TABLE, "time < ? OR time > ?", new String[]{Long.toString(earliest), Long.toString(now)});
        pruneReadings(db, earliest, now, Math.max(500, maxPoints));
        insertsSincePrune = 1;
        return removed;
    }

    TrendPoint latest() {
        try (Cursor cursor = database().rawQuery("SELECT time,elapsed,boot,soc,ma,temp,plugged,screen,hotspot,power_w,volt_mv,bypass "
                + "FROM readings ORDER BY time DESC LIMIT 1", null)) {
            return cursor.moveToFirst() ? fromCursor(cursor) : null;
        }
    }

    List<TrendPoint> points(long now, long windowMs) {
        List<TrendPoint> result = new ArrayList<>();
        try (Cursor cursor = database().rawQuery("SELECT time,elapsed,boot,soc,ma,temp,plugged,screen,hotspot,power_w,volt_mv,bypass "
                + "FROM readings WHERE time BETWEEN ? AND ? ORDER BY time ASC",
                new String[]{Long.toString(now - windowMs), Long.toString(now)})) {
            while (cursor.moveToNext()) result.add(fromCursor(cursor));
        }
        return result;
    }

    void clear() {
        database().delete(TABLE, null, null);
        insertsSincePrune = 0;
        context.getSharedPreferences(CalibrationStore.PREFS, 0).edit().remove(OLD_KEY)
                .putBoolean(MIGRATED, true).apply();
    }

    List<CalibrationStore.Session> loadSessions() {
        SQLiteDatabase db = sessionDatabase();
        List<CalibrationStore.Session> out = new ArrayList<>();
        try (Cursor cursor = db.rawQuery("SELECT id, json FROM sessions ORDER BY id ASC", null)) {
            while (cursor.moveToNext()) {
                long rowId = cursor.getLong(0);
                String raw = cursor.getString(1);
                if (raw == null || raw.isEmpty()) continue;
                try {
                    CalibrationStore.Session s = CalibrationStore.Session.fromJson(new JSONObject(raw));
                    if (s != null) {
                        s.dbId = rowId;
                        out.add(s);
                    }
                } catch (Exception ignored) { }
            }
        }
        return out;
    }

    boolean deleteSession(long dbId, long startTime, long endTime) {
        SQLiteDatabase db = sessionDatabase();
        if (dbId > 0L) {
            int deleted = db.delete(SESSIONS_TABLE, "id = ?", new String[]{Long.toString(dbId)});
            if (deleted > 0) return true;
        }
        if (endTime > 0L) {
            long matchId = -1L;
            try (Cursor cursor = db.rawQuery("SELECT id, json FROM sessions WHERE end_time = ?",
                    new String[]{Long.toString(endTime)})) {
                while (cursor.moveToNext()) {
                    long candidateId = cursor.getLong(0);
                    String raw = cursor.getString(1);
                    if (raw == null || raw.isEmpty()) continue;
                    try {
                        JSONObject obj = new JSONObject(raw);
                        if (startTime <= 0L || obj.optLong("st", 0L) == startTime) {
                            matchId = candidateId;
                            break;
                        }
                    } catch (Exception ignored) { }
                }
            }
            if (matchId > 0L) {
                return db.delete(SESSIONS_TABLE, "id = ?", new String[]{Long.toString(matchId)}) > 0;
            }
        }
        return false;
    }

    void appendSession(CalibrationStore.Session s) {
        if (s == null) return;
        SQLiteDatabase db = sessionDatabase();
        db.beginTransactionNonExclusive();
        try {
            insertSession(db, s);
            db.execSQL("DELETE FROM sessions WHERE id NOT IN (SELECT id FROM sessions ORDER BY id DESC LIMIT " + MAX_SESSIONS + ")");
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        SelfMetrics.recordDbWrite(context);
    }

    void clearSessions() {
        SQLiteDatabase db = sessionDatabase();
        db.delete(SESSIONS_TABLE, null, null);
        context.getSharedPreferences(CalibrationStore.PREFS, 0).edit()
                .remove(SESSIONS_KEY).remove(LEGACY_CALIBRATIONS)
                .putBoolean(SESSIONS_MIGRATED, true).apply();
    }

    Map<String, ChargerProfiles.Profile> loadChargerProfiles() {
        SQLiteDatabase db = database();
        Map<String, ChargerProfiles.Profile> map = new LinkedHashMap<>();
        try (Cursor c = db.rawQuery("SELECT key, custom_name, plug_type, max_w, max_mv, last_seen FROM " + CHARGERS_TABLE, null)) {
            while (c.moveToNext()) {
                String key = c.getString(0);
                if (key == null || key.isEmpty()) continue;
                ChargerProfiles.Profile p = new ChargerProfiles.Profile(
                        key, c.getString(1), c.getInt(2),
                        c.isNull(3) ? Double.NaN : c.getDouble(3),
                        c.getInt(4), 0, Double.NaN, Double.NaN, Double.NaN, c.getLong(5));
                map.put(key, p);
            }
        }
        return map;
    }

    void upsertChargerProfile(String key, String customName, int plugType, double maxW, int maxMv, long lastSeen) {
        if (key == null || key.isEmpty()) return;
        SQLiteDatabase db = database();
        ContentValues cv = new ContentValues();
        cv.put("key", key);
        cv.put("custom_name", customName == null ? "" : customName.trim());
        cv.put("plug_type", plugType);
        if (Double.isFinite(maxW) && maxW > 0) cv.put("max_w", maxW); else cv.putNull("max_w");
        cv.put("max_mv", maxMv);
        cv.put("last_seen", lastSeen);
        db.insertWithOnConflict(CHARGERS_TABLE, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        SelfMetrics.recordDbWrite(context);
    }

    List<GamingSessionTracker.GamingSession> loadGamingSessions() {
        SQLiteDatabase db = database();
        List<GamingSessionTracker.GamingSession> out = new ArrayList<>();
        try (Cursor c = db.rawQuery("SELECT id, json FROM " + GAMING_TABLE + " ORDER BY end_time DESC LIMIT " + MAX_GAMING_SESSIONS, null)) {
            while (c.moveToNext()) {
                long rowId = c.getLong(0);
                String raw = c.getString(1);
                if (raw == null || raw.isEmpty()) continue;
                try {
                    GamingSessionTracker.GamingSession gs = GamingSessionTracker.GamingSession.fromJson(new JSONObject(raw));
                    if (gs != null) {
                        gs.dbId = rowId;
                        out.add(gs);
                    }
                } catch (Exception ignored) { }
            }
        }
        return out;
    }

    void upsertGamingSession(GamingSessionTracker.GamingSession s) {
        if (s == null || s.durationMs < GamingSessionTracker.MIN_SESSION_MS) return;
        SQLiteDatabase db = database();
        db.beginTransactionNonExclusive();
        try {
            db.delete(GAMING_TABLE, "ABS(start_time - ?) <= ?",
                    new String[]{Long.toString(s.startTime), Long.toString(5 * 60_000L)});
            ContentValues cv = new ContentValues();
            cv.put("start_time", s.startTime);
            cv.put("end_time", s.endTime);
            cv.put("json", s.toJson().toString());
            db.insert(GAMING_TABLE, null, cv);
            db.execSQL("DELETE FROM " + GAMING_TABLE + " WHERE id NOT IN (SELECT id FROM " + GAMING_TABLE + " ORDER BY end_time DESC LIMIT " + MAX_GAMING_SESSIONS + ")");
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    List<AlertRules.AlertEntry> loadAlertHistory() {
        SQLiteDatabase db = database();
        List<AlertRules.AlertEntry> out = new ArrayList<>();
        try (Cursor c = db.rawQuery("SELECT time, kind, title, message FROM " + ALERTS_TABLE + " ORDER BY time DESC LIMIT " + MAX_ALERTS, null)) {
            while (c.moveToNext()) {
                out.add(new AlertRules.AlertEntry(c.getLong(0), c.getString(1), c.getString(2), c.getString(3)));
            }
        }
        return out;
    }

    void appendAlertHistory(long timeMs, String kind, String title, String message) {
        SQLiteDatabase db = database();
        db.beginTransactionNonExclusive();
        try {
            ContentValues cv = new ContentValues();
            cv.put("time", timeMs);
            cv.put("kind", kind == null ? "" : kind);
            cv.put("title", title == null ? "" : title);
            cv.put("message", message == null ? "" : message);
            db.insert(ALERTS_TABLE, null, cv);
            db.execSQL("DELETE FROM " + ALERTS_TABLE + " WHERE id NOT IN (SELECT id FROM " + ALERTS_TABLE + " ORDER BY time DESC LIMIT " + MAX_ALERTS + ")");
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    void clearAlertHistory() {
        database().delete(ALERTS_TABLE, null, null);
    }

    List<BatteryHealthAnalysis.ResistanceSample> loadResistanceSamples() {
        SQLiteDatabase db = database();
        List<BatteryHealthAnalysis.ResistanceSample> out = new ArrayList<>();
        try (Cursor c = db.rawQuery("SELECT time, ohm, delta_mv, delta_ma, soc, temp_c FROM " + RESISTANCE_TABLE + " ORDER BY time ASC", null)) {
            while (c.moveToNext()) {
                out.add(new BatteryHealthAnalysis.ResistanceSample(
                        c.getLong(0), c.getDouble(1), c.getDouble(2), c.getDouble(3),
                        c.isNull(4) ? Double.NaN : c.getDouble(4),
                        c.isNull(5) ? Double.NaN : c.getDouble(5)));
            }
        }
        return out;
    }

    void appendResistanceSample(BatteryHealthAnalysis.ResistanceSample s) {
        if (s == null || !Double.isFinite(s.ohm)) return;
        SQLiteDatabase db = database();
        db.beginTransactionNonExclusive();
        try {
            ContentValues cv = new ContentValues();
            cv.put("time", s.timeMs);
            cv.put("ohm", s.ohm);
            cv.put("delta_mv", s.deltaMv);
            cv.put("delta_ma", s.deltaMa);
            if (Double.isFinite(s.soc)) cv.put("soc", s.soc); else cv.putNull("soc");
            if (Double.isFinite(s.tempC)) cv.put("temp_c", s.tempC); else cv.putNull("temp_c");
            db.insert(RESISTANCE_TABLE, null, cv);
            db.execSQL("DELETE FROM " + RESISTANCE_TABLE + " WHERE id NOT IN (SELECT id FROM " + RESISTANCE_TABLE + " ORDER BY time DESC LIMIT " + MAX_RESISTANCE + ")");
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        SelfMetrics.recordDbWrite(context);
    }

    List<TrendPoint> allPoints() {
        return points(System.currentTimeMillis(), AppSettings.retentionMs(context));
    }

    void replaceAll(List<CalibrationStore.Session> sessions, List<TrendPoint> points) {
        replaceAll(sessions, points, null, null, null);
    }

    void replaceAll(
            List<CalibrationStore.Session> sessions,
            List<TrendPoint> points,
            List<ChargerProfiles.Profile> profiles,
            List<GamingSessionTracker.GamingSession> gamingSessions,
            List<BatteryHealthAnalysis.ResistanceSample> resistanceSamples) {
        SQLiteDatabase db = sessionDatabase();
        long now = System.currentTimeMillis();
        int days = AppSettings.retentionDays(context);
        long earliest = now - (days * 86_400_000L);
        int maxPoints = AppSettings.maxPointsForRetention(days);
        db.beginTransactionNonExclusive();
        try {
            db.delete(SESSIONS_TABLE, null, null);
            if (sessions != null && !sessions.isEmpty()) {
                int sStart = Math.max(0, sessions.size() - MAX_SESSIONS);
                for (int i = sStart; i < sessions.size(); i++) {
                    CalibrationStore.Session s = sessions.get(i);
                    if (s != null) insertSession(db, s);
                }
            }
            db.delete(TABLE, null, null);
            if (points != null && !points.isEmpty()) {
                int pStart = Math.max(0, points.size() - maxPoints);
                for (int i = pStart; i < points.size(); i++) {
                    TrendPoint p = points.get(i);
                    if (p != null && p.time >= earliest && p.time <= now) {
                        insertReading(db, p);
                    }
                }
            }
            if (profiles != null) {
                db.delete(CHARGERS_TABLE, null, null);
                for (ChargerProfiles.Profile p : profiles) {
                    if (p == null || p.key.isEmpty()) continue;
                    ContentValues cv = new ContentValues();
                    cv.put("key", p.key);
                    cv.put("custom_name", p.customName == null ? "" : p.customName);
                    cv.put("plug_type", p.plugType);
                    if (Double.isFinite(p.negotiatedMaxW) && p.negotiatedMaxW > 0) cv.put("max_w", p.negotiatedMaxW);
                    cv.put("max_mv", p.maxVoltageMv);
                    cv.put("last_seen", p.lastSeenMs);
                    db.insertWithOnConflict(CHARGERS_TABLE, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
                }
            }
            if (gamingSessions != null) {
                db.delete(GAMING_TABLE, null, null);
                int gStart = Math.max(0, gamingSessions.size() - MAX_GAMING_SESSIONS);
                for (int i = gStart; i < gamingSessions.size(); i++) {
                    GamingSessionTracker.GamingSession gs = gamingSessions.get(i);
                    if (gs == null || gs.durationMs < GamingSessionTracker.MIN_SESSION_MS) continue;
                    ContentValues cv = new ContentValues();
                    cv.put("start_time", gs.startTime);
                    cv.put("end_time", gs.endTime);
                    cv.put("json", gs.toJson().toString());
                    db.insert(GAMING_TABLE, null, cv);
                }
            }
            if (resistanceSamples != null) {
                db.delete(RESISTANCE_TABLE, null, null);
                int rStart = Math.max(0, resistanceSamples.size() - MAX_RESISTANCE);
                for (int i = rStart; i < resistanceSamples.size(); i++) {
                    BatteryHealthAnalysis.ResistanceSample rs = resistanceSamples.get(i);
                    if (rs == null || !Double.isFinite(rs.ohm)) continue;
                    ContentValues cv = new ContentValues();
                    cv.put("time", rs.timeMs);
                    cv.put("ohm", rs.ohm);
                    cv.put("delta_mv", rs.deltaMv);
                    cv.put("delta_ma", rs.deltaMa);
                    if (Double.isFinite(rs.soc)) cv.put("soc", rs.soc);
                    if (Double.isFinite(rs.tempC)) cv.put("temp_c", rs.tempC);
                    db.insert(RESISTANCE_TABLE, null, cv);
                }
            }
            insertsSincePrune = 0;
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        context.getSharedPreferences(CalibrationStore.PREFS, 0).edit()
                .remove(OLD_KEY).remove(SESSIONS_KEY).remove(LEGACY_CALIBRATIONS)
                .putBoolean(MIGRATED, true).putBoolean(SESSIONS_MIGRATED, true).apply();
    }

    private static TrendPoint fromCursor(Cursor c) {
        return new TrendPoint(c.getLong(0), c.getLong(1), c.getInt(2),
                c.isNull(3) ? Double.NaN : c.getDouble(3),
                c.isNull(4) ? Double.NaN : c.getDouble(4),
                c.isNull(5) ? Double.NaN : c.getDouble(5), c.getInt(6) != 0,
                c.getInt(7) != 0, !c.isNull(7), c.getInt(8) != 0,
                c.isNull(9) ? Double.NaN : c.getDouble(9),
                c.isNull(10) ? 0 : c.getInt(10),
                !c.isNull(11) && c.getInt(11) != 0);
    }
}
