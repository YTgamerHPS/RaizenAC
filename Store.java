package com.raizen.ac;

import com.raizen.ac.Model.Evidence;
import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Persistent history. Every database call runs on one dedicated worker thread, never on the server thread.
 * If the database cannot be opened the plugin keeps working with in-memory evidence only.
 */
final class Store {
    private final RaizenAC pl;
    private final ExecutorService ex = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "RaizenAC-DB"); t.setDaemon(true); return t; });
    private Connection con;
    private boolean mysql;
    private volatile boolean ok;

    Store(RaizenAC pl) { this.pl = pl; }

    boolean ok() { return ok; }

    void start() { ex.execute(this::open); }

    private void open() {
        try {
            String type = pl.cfg.main.getString("database.type", "sqlite").toLowerCase(Locale.ROOT);
            mysql = type.equals("mysql") || type.equals("mariadb");
            if (mysql) {
                String url = "jdbc:mysql://" + pl.cfg.main.getString("database.mysql.host", "localhost") + ":"
                        + pl.cfg.main.getInt("database.mysql.port", 3306) + "/" + pl.cfg.main.getString("database.mysql.database", "raizenac")
                        + "?useSSL=" + pl.cfg.main.getBoolean("database.mysql.ssl", false) + "&characterEncoding=utf8";
                con = DriverManager.getConnection(url, pl.cfg.main.getString("database.mysql.user", "root"), pl.cfg.main.getString("database.mysql.password", ""));
            } else {
                Class.forName("org.sqlite.JDBC");
                File f = new File(pl.getDataFolder(), pl.cfg.main.getString("database.sqlite-file", "raizenac.db"));
                con = DriverManager.getConnection("jdbc:sqlite:" + f.getAbsolutePath());
            }
            String id = mysql ? "BIGINT AUTO_INCREMENT PRIMARY KEY" : "INTEGER PRIMARY KEY AUTOINCREMENT";
            try (Statement st = con.createStatement()) {
                st.execute("CREATE TABLE IF NOT EXISTS rac_violations (id " + id + ", uuid VARCHAR(36), name VARCHAR(32), chk VARCHAR(32), vl DOUBLE, conf DOUBLE, ts BIGINT, ping INT, tps DOUBLE, evidence VARCHAR(512), world VARCHAR(64))");
                st.execute("CREATE TABLE IF NOT EXISTS rac_punishments (id " + id + ", uuid VARCHAR(36), name VARCHAR(32), chk VARCHAR(32), action VARCHAR(32), reason VARCHAR(512), by_who VARCHAR(48), ts BIGINT)");
                st.execute("CREATE TABLE IF NOT EXISTS rac_profiles (uuid VARCHAR(36) PRIMARY KEY, name VARCHAR(32), brand VARCHAR(96), risk VARCHAR(8), score INT, signals VARCHAR(1024), first_seen BIGINT, last_seen BIGINT, joins INT)");
            }
            ok = true;
            pl.getLogger().info("Database ready (" + (mysql ? "MySQL/MariaDB" : "SQLite") + ").");
        } catch (Throwable t) {
            ok = false;
            pl.getLogger().warning("Database unavailable, history is memory-only until restart: " + t);
        }
    }

    private Connection conn() throws SQLException {
        if (con == null || con.isClosed() || (mysql && !con.isValid(2))) { open(); }
        if (con == null) throw new SQLException("no connection");
        return con;
    }

    private void run(Callable<Void> c) {
        if (!ok) return;
        try { ex.execute(() -> { try { c.call(); } catch (Exception e) { pl.getLogger().warning("DB error: " + e.getMessage()); } }); }
        catch (RuntimeException ignored) { /* executor already shut down */ }
    }

    private static String cut(String s, int n) { return s == null ? "" : (s.length() > n ? s.substring(0, n) : s); }

    void violation(UUID u, String name, Evidence e) {
        run(() -> {
            try (PreparedStatement ps = conn().prepareStatement("INSERT INTO rac_violations (uuid,name,chk,vl,conf,ts,ping,tps,evidence,world) VALUES (?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, u.toString()); ps.setString(2, name); ps.setString(3, e.check()); ps.setDouble(4, e.vl());
                ps.setDouble(5, e.conf()); ps.setLong(6, e.time()); ps.setInt(7, e.ping()); ps.setDouble(8, e.tps());
                ps.setString(9, cut(e.text(), 500)); ps.setString(10, e.world());
                ps.executeUpdate();
            }
            return null;
        });
    }

    void punishment(UUID u, String name, String check, String action, String reason, String by) {
        run(() -> {
            try (PreparedStatement ps = conn().prepareStatement("INSERT INTO rac_punishments (uuid,name,chk,action,reason,by_who,ts) VALUES (?,?,?,?,?,?,?)")) {
                ps.setString(1, u.toString()); ps.setString(2, name); ps.setString(3, check); ps.setString(4, action);
                ps.setString(5, cut(reason, 500)); ps.setString(6, cut(by, 40)); ps.setLong(7, System.currentTimeMillis());
                ps.executeUpdate();
            }
            return null;
        });
    }

    void profile(UUID u, String name, String brand, String risk, int score, String signals, int joinInc) {
        run(() -> {
            long now = System.currentTimeMillis();
            try (PreparedStatement up = conn().prepareStatement("UPDATE rac_profiles SET name=?,brand=?,risk=?,score=?,signals=?,last_seen=?,joins=joins+? WHERE uuid=?")) {
                up.setString(1, name); up.setString(2, cut(brand, 90)); up.setString(3, risk); up.setInt(4, score);
                up.setString(5, cut(signals, 1000)); up.setLong(6, now); up.setInt(7, joinInc); up.setString(8, u.toString());
                if (up.executeUpdate() == 0) {
                    try (PreparedStatement in = conn().prepareStatement("INSERT INTO rac_profiles (uuid,name,brand,risk,score,signals,first_seen,last_seen,joins) VALUES (?,?,?,?,?,?,?,?,?)")) {
                        in.setString(1, u.toString()); in.setString(2, name); in.setString(3, cut(brand, 90)); in.setString(4, risk);
                        in.setInt(5, score); in.setString(6, cut(signals, 1000)); in.setLong(7, now); in.setLong(8, now); in.setInt(9, Math.max(1, joinInc));
                        in.executeUpdate();
                    }
                }
            }
            return null;
        });
    }

    private <T> CompletableFuture<T> ask(Callable<T> c, T fallback) {
        CompletableFuture<T> f = new CompletableFuture<>();
        if (!ok) { f.complete(fallback); return f; }
        try {
            ex.execute(() -> { try { f.complete(c.call()); } catch (Exception e) { pl.getLogger().warning("DB error: " + e.getMessage()); f.complete(fallback); } });
        } catch (RuntimeException e) { f.complete(fallback); }
        return f;
    }

    private static String when(long ts) { return new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(ts)); }

    /** Latest violations of a player name (case-insensitive), already formatted for chat. */
    CompletableFuture<List<String>> history(String name, int limit) {
        return ask(() -> {
            List<String> out = new ArrayList<>();
            try (PreparedStatement ps = conn().prepareStatement("SELECT chk,vl,conf,ts,ping,tps,evidence FROM rac_violations WHERE LOWER(name)=LOWER(?) ORDER BY ts DESC LIMIT ?")) {
                ps.setString(1, name); ps.setInt(2, limit);
                try (ResultSet r = ps.executeQuery()) {
                    while (r.next()) out.add(when(r.getLong(4)) + " " + r.getString(1) + " vl=" + String.format(Locale.ROOT, "%.1f", r.getDouble(2))
                            + " conf=" + String.format(Locale.ROOT, "%.0f%%", r.getDouble(3) * 100) + " ping=" + r.getInt(5) + " tps=" + String.format(Locale.ROOT, "%.1f", r.getDouble(6)) + " | " + r.getString(7));
                }
            }
            return out;
        }, List.of());
    }

    CompletableFuture<List<String>> punishments(String name, int limit) {
        return ask(() -> {
            List<String> out = new ArrayList<>();
            try (PreparedStatement ps = conn().prepareStatement("SELECT chk,action,reason,by_who,ts FROM rac_punishments WHERE LOWER(name)=LOWER(?) ORDER BY ts DESC LIMIT ?")) {
                ps.setString(1, name); ps.setInt(2, limit);
                try (ResultSet r = ps.executeQuery()) {
                    while (r.next()) out.add(when(r.getLong(5)) + " " + r.getString(2) + " [" + r.getString(1) + "] by " + r.getString(4) + " | " + r.getString(3));
                }
            }
            return out;
        }, List.of());
    }

    /** One line summary: joins, first/last seen, stored risk. */
    CompletableFuture<String> profileLine(String name) {
        return ask(() -> {
            try (PreparedStatement ps = conn().prepareStatement("SELECT risk,score,joins,first_seen,last_seen,brand FROM rac_profiles WHERE LOWER(name)=LOWER(?)")) {
                ps.setString(1, name);
                try (ResultSet r = ps.executeQuery()) {
                    if (r.next()) return "stored risk " + r.getString(1) + " (score " + r.getInt(2) + "), joins " + r.getInt(3)
                            + ", first seen " + when(r.getLong(4)) + ", last seen " + when(r.getLong(5)) + ", last brand " + r.getString(6);
                }
            }
            return "no stored profile";
        }, "database unavailable");
    }

    /** Deletes data older than the retention period. */
    void purge(int days) {
        if (days <= 0) return;
        run(() -> {
            long cut = System.currentTimeMillis() - days * 86_400_000L;
            try (PreparedStatement a = conn().prepareStatement("DELETE FROM rac_violations WHERE ts<?");
                 PreparedStatement b = conn().prepareStatement("DELETE FROM rac_punishments WHERE ts<?")) {
                a.setLong(1, cut); a.executeUpdate(); b.setLong(1, cut); b.executeUpdate();
            }
            return null;
        });
    }

    void stop() {
        ex.shutdown();
        try { ex.awaitTermination(3, TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        try { if (con != null) con.close(); } catch (SQLException ignored) { }
    }
}
