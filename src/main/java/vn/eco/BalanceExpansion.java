package vn.eco;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.*;

final class BalanceExpansion extends PlaceholderExpansion {
    private final Ledger ledger;
    private final ConcurrentMap<UUID, Entry> cache = new ConcurrentHashMap<>();
    private record Entry(long cents, long time) {}

    private BalanceExpansion(Ledger ledger) { this.ledger = ledger; }

    static Runnable install(Plugin plugin, Ledger ledger) {
        var expansion = new BalanceExpansion(ledger);
        if (!expansion.register()) throw new IllegalStateException("vneseeco đã được đăng ký");
        var task = plugin.getServer().getAsyncScheduler().runAtFixedRate(plugin, ignored -> {
            long now = System.nanoTime();
            expansion.cache.values().removeIf(e -> now - e.time() > TimeUnit.MINUTES.toNanos(1));
        }, 1, 1, TimeUnit.MINUTES);
        return () -> {
            task.cancel();
            expansion.unregister();
        };
    }

    @Override public String getIdentifier() { return "vneseeco"; }
    @Override public String getAuthor() { return "VneseMC"; }
    @Override public String getVersion() { return "1.0"; }
    @Override public boolean persist() { return true; }

    @Override public String onRequest(OfflinePlayer player, String params) {
        String key = params.toLowerCase(Locale.ROOT);
        if (!key.equals("balance") && !key.equals("balance_short") && !key.equals("balance_formatted")) return null;
        if (player == null) return "";
        UUID id = player.getUniqueId();
        Entry entry = cache.get(id);
        if (entry == null || System.nanoTime() - entry.time() >= TimeUnit.SECONDS.toNanos(1)) {
            try {
                entry = new Entry(Math.max(0, ledger.lookup(id)), System.nanoTime());
                cache.put(id, entry);
            } catch (SQLException e) {
                if (entry == null) return "";
            }
        }
        long cents = entry.cents();
        return switch (key) {
            case "balance" -> BigDecimal.valueOf(cents, 2).stripTrailingZeros().toPlainString();
            case "balance_short" -> Ledger.money(cents);
            default -> "$" + Ledger.money(cents);
        };
    }
}
