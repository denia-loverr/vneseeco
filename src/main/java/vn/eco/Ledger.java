package vn.eco;

import com.zaxxer.hikari.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.regex.Pattern;
import java.sql.*;
import java.util.UUID;

final class Ledger implements AutoCloseable {
    // Keep every cent distinguishable through Vault's double API.
    static final long MAX = 4_000_000_000_000_000L;
    enum Op { GIVE, TAKE, SET, RESET, PAY }
    enum Error { INVALID, SELF, FUNDS, LIMIT }
    record Result(long balance, Error error) {}
    private final HikariDataSource pool;
    private final String insert;

    Ledger(HikariConfig config, boolean mysql) throws SQLException {
        insert = "INSERT INTO vneseeco_accounts (uuid,cents) VALUES (?,0) " +
            (mysql ? "ON DUPLICATE KEY UPDATE uuid=uuid" : "ON CONFLICT(uuid) DO NOTHING");
        pool = new HikariDataSource(config);
        try (var c = pool.getConnection(); var s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS vneseeco_accounts (uuid CHAR(36) PRIMARY KEY, cents BIGINT NOT NULL CHECK(cents BETWEEN 0 AND " + MAX + "))" + (mysql ? " ENGINE=InnoDB" : ""));
            s.execute("CREATE TABLE IF NOT EXISTS vneseeco_names (uuid CHAR(36) PRIMARY KEY, username VARCHAR(64) NOT NULL UNIQUE)" + (mysql ? " ENGINE=InnoDB" : ""));
        } catch (SQLException e) { close(); throw e; }
    }

    private static final String UNITS = "KMBT";
    private static final Pattern AMOUNT = Pattern.compile("([0-9]{1,14}(?:\\.[0-9]{1,2})?)([KMBT]?)", Pattern.CASE_INSENSITIVE);

    static long parse(String text) {
        if (text == null) return -1;
        var match = AMOUNT.matcher(text);
        if (!match.matches()) return -1;
        String suffix = match.group(2);
        int unit = suffix.isEmpty() ? 0 : UNITS.indexOf(Character.toUpperCase(suffix.charAt(0))) + 1;
        var cents = new BigDecimal(match.group(1)).movePointRight(2 + 3 * unit);
        return cents.compareTo(BigDecimal.valueOf(MAX)) <= 0 ? cents.longValueExact() : -1;
    }

    static String money(long cents) {
        return money(BigDecimal.valueOf(cents, 2));
    }

    static String money(BigDecimal value) {
        int unit = 0;
        while (unit < UNITS.length() && value.abs().compareTo(BigDecimal.valueOf(1000)) >= 0) {
            value = value.movePointLeft(3);
            unit++;
        }
        // Never display a larger spendable balance than the player owns.
        return value.setScale(2, RoundingMode.DOWN).stripTrailingZeros().toPlainString()
            + (unit == 0 ? "" : UNITS.substring(unit - 1, unit));
    }

    private static long read(Connection c, UUID id) throws SQLException {
        try (var q = c.prepareStatement("SELECT cents FROM vneseeco_accounts WHERE uuid=?")) {
            q.setString(1, id.toString());
            try (var r = q.executeQuery()) { return r.next() ? r.getLong(1) : -1; }
        }
    }

    long lookup(UUID id) throws SQLException {
        try (var c = pool.getConnection()) { return read(c, id); }
    }

    private void lock(Connection c, UUID id) throws SQLException {
        try (var q = c.prepareStatement(insert)) {
            q.setString(1, id.toString());
            q.executeUpdate();
        }
    }

    void remember(UUID id, String name) throws SQLException {
        ensure(id);
        try (var c = pool.getConnection(); var q = c.prepareStatement("REPLACE INTO vneseeco_names(uuid,username) VALUES (?,?)")) {
            q.setString(1, id.toString());
            q.setString(2, name.toLowerCase(java.util.Locale.ROOT));
            q.executeUpdate();
        }
    }

    UUID find(String name) throws SQLException {
        String key = name.toLowerCase(java.util.Locale.ROOT);
        try (var c = pool.getConnection(); var q = c.prepareStatement("SELECT uuid,username FROM vneseeco_names WHERE username=?")) {
            q.setString(1, key);
            try (var r = q.executeQuery()) {
                return r.next() && key.equals(r.getString(2)) ? UUID.fromString(r.getString(1)) : null;
            }
        }
    }

    void ensure(UUID id) throws SQLException {
        try (var c = pool.getConnection()) { lock(c, id); }
    }

    private static void write(Connection c, UUID id, long value) throws SQLException {
        try (var q = c.prepareStatement("UPDATE vneseeco_accounts SET cents=? WHERE uuid=?")) {
            q.setLong(1, value);
            q.setString(2, id.toString());
            if (q.executeUpdate() != 1) throw new SQLException("Không cập nhật được tài khoản");
        }
    }

    Result change(Op op, UUID id, UUID recipient, long amount) throws SQLException {
        if (amount < 0 || amount > MAX || (amount == 0 && op != Op.SET && op != Op.RESET))
            return new Result(0, Error.INVALID);
        boolean pay = op == Op.PAY;
        if (pay && id.equals(recipient)) return new Result(0, Error.SELF);
        try (var c = pool.getConnection()) {
            c.setAutoCommit(false);
            try {
                // Acquire both write locks in UUID order before taking a read snapshot.
                if (pay && id.compareTo(recipient) > 0) lock(c, recipient);
                lock(c, id);
                if (pay && id.compareTo(recipient) < 0) lock(c, recipient);
                long old = read(c, id);
                long next = switch (op) {
                    case TAKE, PAY -> old - amount;
                    case GIVE -> old + amount;
                    case SET -> amount;
                    case RESET -> 0;
                };
                long credit = pay ? read(c, recipient) + amount : 0;
                if (next < 0 || next > MAX || credit > MAX) {
                    c.rollback();
                    return new Result(old, next < 0 ? Error.FUNDS : Error.LIMIT);
                }
                if (next != old) write(c, id, next);
                if (pay) write(c, recipient, credit);
                c.commit();
                return new Result(next, null);
            } catch (SQLException | RuntimeException e) {
                try { c.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                throw e;
            }
        }
    }

    public void close() { pool.close(); }
}
