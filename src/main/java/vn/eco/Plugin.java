package vn.eco;

import com.zaxxer.hikari.HikariConfig;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import java.io.File;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Level;
import static vn.eco.Ledger.Op;

public final class Plugin extends JavaPlugin implements Listener {
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(512), Thread.ofPlatform().name("vneseeco-db").factory());
    private YamlConfiguration messages, sounds;
    private Ledger ledger;
    private PayMenu menu;
    private Runnable removeExpansion = () -> {};

    private YamlConfiguration load(String file) throws Exception {
        if (!new File(getDataFolder(), file).exists()) saveResource(file, false);
        var config = new YamlConfiguration();
        config.load(new File(getDataFolder(), file));
        try (var reader = new java.io.InputStreamReader(getResource(file), java.nio.charset.StandardCharsets.UTF_8)) {
            config.setDefaults(YamlConfiguration.loadConfiguration(reader));
        }
        return config;
    }

    @Override public void onEnable() {
        try {
            messages = load("messages.yml");
            sounds = load("sounds.yml");
            menu = new PayMenu(this, load("pay.yml").getStringList("amounts"));
            getServer().getPluginManager().registerEvents(menu, this);
            var db = load("database.yml");
            boolean mysql = switch (db.getString("type", "").toLowerCase(Locale.ROOT)) {
                case "mysql" -> true;
                case "sqlite" -> false;
                default -> throw new IllegalArgumentException("Chỉ hỗ trợ sqlite hoặc mysql");
            };
            var cfg = new HikariConfig();
            cfg.setConnectionTimeout(5000);
            if (mysql) {
                var source = new com.mysql.cj.jdbc.MysqlDataSource();
                source.setServerName(db.getString("mysql.host"));
                source.setPort(db.getInt("mysql.port"));
                source.setDatabaseName(db.getString("mysql.database"));
                cfg.setDataSource(source);
                cfg.setUsername(db.getString("mysql.username"));
                cfg.setPassword(db.getString("mysql.password"));
                cfg.setMaximumPoolSize(db.getInt("mysql.pool-size", 8));
            } else {
                var source = new org.sqlite.SQLiteDataSource();
                source.setUrl("jdbc:sqlite:" + new File(getDataFolder(), "economy.db").getAbsolutePath());
                cfg.setDataSource(source);
                cfg.setMaximumPoolSize(1);
            }
            ledger = new Ledger(cfg, mysql);
            getServer().getServicesManager().register(Economy.class, new VaultEconomy(this, ledger), this, ServicePriority.Highest);
            getServer().getPluginManager().registerEvents(this, this);
            if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
                try {
                    removeExpansion = BalanceExpansion.install(this, ledger);
                } catch (RuntimeException | LinkageError e) {
                    getLogger().log(Level.WARNING, "Không thể đăng ký PlaceholderAPI", e);
                }
            }
            for (Player p : Bukkit.getOnlinePlayers()) register(p);
        } catch (Exception ex) {
            getLogger().log(Level.SEVERE, "Không thể khởi động vneseeco", ex);
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    @Override public void onDisable() {
        removeExpansion.run();
        getServer().getServicesManager().unregisterAll(this);
        worker.shutdown();
        try { if (!worker.awaitTermination(5, TimeUnit.SECONDS)) worker.shutdownNow(); }
        catch (InterruptedException e) { worker.shutdownNow(); Thread.currentThread().interrupt(); }
        if (ledger != null) ledger.close();
    }

    @EventHandler public void join(PlayerJoinEvent event) { register(event.getPlayer()); }

    private void register(Player p) {
        UUID id = p.getUniqueId();
        String name = p.getName();
        submit(p, () -> ledger.remember(id, name));
    }

    private interface Job { void run() throws SQLException; }
    private void submit(CommandSender sender, Job job) {
        try {
            worker.execute(() -> {
                try { job.run(); }
                catch (SQLException e) {
                    getLogger().log(Level.SEVERE, "Lỗi dữ liệu tiền tệ", e);
                    reply(sender, "error");
                }
            });
        } catch (RejectedExecutionException ex) { reply(sender, "busy"); }
    }

    boolean reply(CommandSender sender, String key) { return reply(sender, key, "", 0); }
    private boolean reply(CommandSender sender, String key, String name, long cents) {
        if (!isEnabled()) return true;
        Runnable send = () -> {
            String text = messages.getString(key, "&cThiếu tin nhắn: " + key)
                .replace("<money>", Ledger.money(cents)).replace("<player>", name);
            var component = LegacyComponentSerializer.legacyAmpersand().deserialize(text);
            sender.sendMessage(component);
            if (sender instanceof Player p) {
                p.sendActionBar(component);
                String sound = sounds.getString(key, "");
                if (!sound.isBlank()) p.playSound(p.getLocation(), sound, 0.6f, 1f);
            }
        };
        if (sender instanceof Player p) p.getScheduler().run(this, task -> send.run(), null);
        else Bukkit.getGlobalRegionScheduler().run(this, task -> send.run());
        return true;
    }

    static OfflinePlayer resolve(String name) {
        if (name == null || name.isBlank()) return null;
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) return online;
        OfflinePlayer stored = Bukkit.getOfflinePlayerIfCached(name);
        return stored != null && stored.hasPlayedBefore() && name.equalsIgnoreCase(stored.getName()) ? stored : null;
    }

    private static String key(Op op) { return op.name().toLowerCase(Locale.ROOT); }
    void recipient(Player sender, String name, java.util.function.Consumer<UUID> found) {
        if (name.isBlank() || name.length() > 64) { reply(sender, "unknown"); return; }
        OfflinePlayer cached = resolve(name);
        UUID fallback = cached == null ? null : cached.getUniqueId();
        submit(sender, () -> {
            UUID saved = ledger.find(name);
            sender.getScheduler().run(this, task -> {
                Player online = Bukkit.getPlayerExact(name);
                UUID id = online != null ? online.getUniqueId() : saved != null ? saved : fallback;
                if (id == null) reply(sender, "unknown");
                else if (sender.getUniqueId().equals(id)) reply(sender, "self");
                else found.accept(id);
            }, null);
        });
    }
    private static boolean allowed(CommandSender sender, Op op) {
        return op != Op.PAY && sender.hasPermission("vneseeco.admin." + key(op));
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        String command = cmd.getName();
        boolean admin = command.equals("eco");
        if (!admin && !(sender instanceof Player)) return reply(sender, "player");
        if (command.equals("balance")) {
            if (args.length != 0) return reply(sender, "usage-balance");
            UUID id = ((Player)sender).getUniqueId();
            submit(sender, () -> reply(sender, "balance", "", Math.max(0, ledger.lookup(id))));
            return true;
        }
        if (admin && args.length == 1 && args[0].equalsIgnoreCase("gui")) {
            if (!sender.hasPermission("vneseeco.admin.gui")) return reply(sender, "denied");
            if (!(sender instanceof Player player)) return reply(sender, "player");
            menu.open(player, true);
            return true;
        }
        if (!admin && args.length == 0) {
            menu.open((Player)sender, false);
            return true;
        }
        if (!admin && args.length == 1) {
            Player p = (Player)sender;
            recipient(p, args[0], id -> menu.select(p, id, args[0]));
            return true;
        }
        Op op;
        if (admin) {
            if (Arrays.stream(Op.values()).noneMatch(o -> allowed(sender, o))) return reply(sender, "denied");
            if (args.length == 0) return reply(sender, "usage-eco");
            try { op = Op.valueOf(args[0].toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException ex) { return reply(sender, "usage-eco"); }
            if (!allowed(sender, op)) return reply(sender, "denied");
        } else op = Op.PAY;
        if (args.length != (admin && op != Op.RESET ? 3 : 2)) return reply(sender, "usage-" + command);
        long amount = op == Op.RESET ? 0 : Ledger.parse(args[args.length - 1]);
        if (amount < 0 || (amount == 0 && op != Op.SET && op != Op.RESET)) return reply(sender, "invalid");
        String name = args[admin ? 1 : 0];
        if (!admin) {
            recipient((Player)sender, name, id -> transact(sender, Op.PAY, id, name, amount));
            return true;
        }
        OfflinePlayer target = resolve(name);
        if (target == null) return reply(sender, "unknown");
        return transact(sender, op, target.getUniqueId(), name, amount);
    }

    boolean transact(CommandSender sender, Op op, UUID to, String name, long amount) {
        boolean admin = op != Op.PAY;
        UUID from = admin ? to : ((Player)sender).getUniqueId();
        String actor = sender.getName();
        submit(sender, () -> {
            var result = ledger.change(op, from, to, amount);
            if (result.error() != null) {
                reply(sender, result.error().name().toLowerCase(Locale.ROOT));
                return;
            }
            reply(sender, key(op), name, amount);
            Player online = Bukkit.getPlayer(to);
            if (online != null && online != sender) {
                if (admin) reply(online, "balance", "", result.balance());
                else reply(online, "received", actor, amount);
            }
        });
        return true;
    }

    @Override public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (cmd.getName().equals("eco")) {
            var ops = new ArrayList<>(Arrays.stream(Op.values()).filter(o -> allowed(sender, o)).map(Plugin::key).toList());
            if (sender.hasPermission("vneseeco.admin.gui")) ops.add("gui");
            if (args.length == 1) return ops.stream().filter(s -> s.startsWith(args[0])).toList();
            if (args.length == 2 && ops.contains(args[0])) return null;
        }
        if (cmd.getName().equals("pay") && args.length == 1) return null;
        return List.of();
    }
}
