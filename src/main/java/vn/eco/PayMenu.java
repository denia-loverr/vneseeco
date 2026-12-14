package vn.eco;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.*;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.*;
import net.kyori.adventure.text.object.ObjectContents;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.SkullMeta;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import static net.kyori.adventure.text.Component.text;

final class PayMenu implements Listener {
    private final Plugin plugin;
    private final List<Long> amounts;
    private final Map<UUID, Object> active = new ConcurrentHashMap<>();
    private record Target(UUID id, String name) {}

    PayMenu(Plugin plugin, List<String> presets) {
        this.plugin = plugin;
        amounts = presets.stream().map(Ledger::parse).toList();
        if (amounts.size() != 6 || amounts.stream().anyMatch(n -> n <= 0))
            throw new IllegalArgumentException("pay.yml cần sáu mức tiền hợp lệ");
    }

    void open(Player p, boolean preview) {
        view(p, preview).players(0);
    }

    void select(Player p, UUID id, String name) {
        view(p, false).choose(new Target(id, name));
    }

    private View view(Player p, boolean preview) {
        int protocol = Integer.MAX_VALUE;
        if (!preview && Bukkit.getPluginManager().isPluginEnabled("ViaVersion")) {
            protocol = com.viaversion.viaversion.api.Via.getAPI().getPlayerProtocolVersion(p.getUniqueId()).getVersion();
        }
        return new View(p, preview, protocol);
    }

    @EventHandler public void quit(PlayerQuitEvent e) { active.remove(e.getPlayer().getUniqueId()); }

    private final class View {
        final Player p;
        final boolean preview, gui, icons;
        int page;
        View(Player p, boolean preview, int protocol) {
            this.p = p;
            this.preview = preview;
            gui = preview || protocol < 771;
            icons = protocol >= 773;
        }

        Component label(Target t) {
            return icons ? Component.object(ObjectContents.playerHead(t.id())).append(text(" " + t.name())) : text(t.name());
        }

        void players(int requested) {
            var targets = new ArrayList<Target>();
            for (Player other : Bukkit.getOnlinePlayers()) {
                if (!other.equals(p) && p.canSee(other)) targets.add(new Target(other.getUniqueId(), other.getName()));
            }
            targets.sort(Comparator.comparing(Target::name, String.CASE_INSENSITIVE_ORDER));
            if (preview) for (int i = 1; i <= 46; i++) targets.add(new Target(p.getUniqueId(), "Demo_" + i));
            if (!gui) {
                var screen = new Screen();
                for (Target t : targets) screen.button(label(t), () -> choose(t));
                screen.button(text("+ Nhập tên người chơi"), this::search);
                screen.show("Chuyển tiền", text("Chọn người nhận", NamedTextColor.GRAY), null, null);
                return;
            }
            int last = Math.max(0, (targets.size() - 1) / 45);
            page = Math.clamp(requested, 0, last);
            var chest = new Chest(54, "ᴄʜᴜʏểɴ ᴛɪềɴ (Page " + (page + 1) + ")", null);
            for (int i = page * 45; i < Math.min(targets.size(), page * 45 + 45); i++) {
                Target t = targets.get(i);
                chest.item(i % 45, Material.PLAYER_HEAD, t.name(), "Chọn người nhận", () -> choose(t), t.id());
            }
            if (page > 0) chest.item(45, Material.ARROW, "← ᴛʀᴀɴɢ ᴛʀướᴄ", "Xem trang trước", () -> players(page - 1));
            if (page < last) chest.item(53, Material.ARROW, "ᴛʀᴀɴɢ sᴀᴜ →", "Xem trang sau", () -> players(page + 1));
            chest.item(49, Material.BARRIER, "đóɴɢ", preview ? "Chế độ xem thử" : "Đóng danh sách", p::closeInventory);
            chest.show();
        }

        void search() {
            var screen = new Screen();
            screen.input("Tiếp tục", name -> plugin.recipient(p, name, id -> choose(new Target(id, name))));
            screen.show("Chuyển tiền", text("Nhập tên người nhận, kể cả khi ngoại tuyến"), "Tên người chơi", screen.buttonFor("Quay lại", () -> players(0)));
        }

        void choose(Target t) {
            if (gui) {
                var chest = new Chest(36, "ɢửɪ ᴄʜᴏ " + t.name(), () -> players(page));
                int slot = 10;
                for (long amount : amounts) {
                    chest.item(slot++, Material.GOLD_INGOT, "$" + Ledger.money(amount), "Gửi cho " + t.name(), () -> pay(t, amount));
                    if (slot == 13) slot++;
                }
                chest.item(13, Material.PLAYER_HEAD, t.name(), "Người nhận tiền", () -> choose(t), t.id());
                chest.item(21, Material.NAME_TAG, "ᴛùʏ ᴄʜỉɴʜ", "Nhập số tiền", () -> keypad(t, ""));
                chest.item(23, Material.ARROW, "ǫᴜᴀʏ ʟạɪ", "Chọn người khác", () -> players(page));
                chest.show();
                return;
            }
            var screen = new Screen();
            for (long amount : amounts) screen.button(text("$ ", NamedTextColor.GREEN).append(text(Ledger.money(amount), NamedTextColor.WHITE)), () -> pay(t, amount));
            screen.button(text("Tùy chỉnh"), () -> custom(t));
            screen.show("Gửi cho " + t.name(), label(t).append(text("\n\nChọn số tiền cần gửi", NamedTextColor.GRAY)), null, screen.buttonFor("Quay lại", () -> players(0)));
        }

        void custom(Target t) {
            var screen = new Screen();
            screen.input("Tiếp tục", value -> pay(t, Ledger.parse(value)));
            screen.show("Gửi cho " + t.name(), text("Nhập số tiền gửi cho " + t.name(), NamedTextColor.GRAY), "Số tiền", screen.buttonFor("Quay lại", () -> choose(t)));
        }

        void keypad(Target t, String value) {
            var chest = new Chest(54, "số ᴛɪềɴ $" + (value.isEmpty() ? "0" : value), () -> choose(t));
            String keys = "1234567890.KMBT";
            for (int i = 0; i < keys.length(); i++) {
                String key = keys.substring(i, i + 1);
                String next = value + key;
                if (Ledger.parse(next) < 0 && !(key.equals(".") && value.matches("[0-9]{1,14}"))) continue;
                chest.item(11 + i / 5 * 9 + i % 5, Material.PAPER, key, "Thêm ký tự", () -> keypad(t, next));
            }
            chest.item(45, Material.ARROW, "ǫᴜᴀʏ ʟạɪ", "Chọn mức tiền", () -> choose(t));
            chest.item(49, Material.RED_DYE, "xóᴀ", "Xóa ký tự cuối", () -> keypad(t, value.substring(0, Math.max(0, value.length() - 1))));
            chest.item(53, Material.LIME_DYE, "ɢửɪ", "Gửi cho " + t.name(), () -> pay(t, Ledger.parse(value)));
            chest.show();
        }

        void pay(Target t, long amount) {
            if (gui) p.closeInventory();
            if (preview) plugin.reply(p, "preview");
            else if (amount <= 0) plugin.reply(p, "invalid");
            else plugin.transact(p, Ledger.Op.PAY, t.id(), t.name(), amount);
        }

        private final class Screen {
            final Object token = new Object();
            final List<ActionButton> buttons = new ArrayList<>();
            ActionButton action(Component title, int width, Consumer<String> run) {
                return ActionButton.builder(title).width(width).action(DialogAction.customClick((response, who) -> {
                    if (who != p || !active.remove(p.getUniqueId(), token)) return;
                    String input = width == 270 && response != null ? Objects.toString(response.getText("value"), "").trim() : "";
                    p.getScheduler().run(plugin, task -> run.accept(input), null);
                }, ClickCallback.Options.builder().uses(1).build())).build();
            }
            ActionButton buttonFor(String title, Runnable run) { return action(text(title), 155, ignored -> run.run()); }
            void button(Component title, Runnable run) { buttons.add(action(title, buttons.size() == 1 && buttons.getFirst().width() == 270 ? 270 : 155, ignored -> run.run())); }
            void input(String title, Consumer<String> run) { buttons.add(action(text(title, NamedTextColor.GREEN), 270, run)); }
            void show(String title, Component body, String input, ActionButton exit) {
                var base = DialogBase.builder(text(title)).canCloseWithEscape(true).afterAction(DialogBase.DialogAfterAction.CLOSE).body(List.of(DialogBody.plainMessage(body)));
                if (input != null) base.inputs(List.of(DialogInput.text("value", 270, text(input), true, "", 32, null)));
                var type = DialogType.multiAction(buttons, exit, input == null && buttons.size() > 1 ? 2 : 1);
                active.put(p.getUniqueId(), token);
                p.showDialog(Dialog.create(factory -> factory.empty().base(base.build()).type(type)));
            }
        }

        private final class Chest implements InventoryHolder {
            final Inventory inv;
            final Map<Integer, Runnable> actions = new HashMap<>();
            final Runnable back;
            Chest(int size, String name, Runnable back) {
                this.back = back;
                inv = Bukkit.createInventory(this, size, text(name, NamedTextColor.DARK_GRAY));
            }
            public Inventory getInventory() { return inv; }
            void item(int slot, Material mat, String name, String lore, Runnable action) { item(slot, mat, name, lore, action, null); }
            void item(int slot, Material mat, String name, String lore, Runnable action, UUID owner) {
                var stack = new ItemStack(mat);
                stack.editMeta(meta -> {
                    meta.displayName(text(name, TextColor.color(0x74F6B1)).decoration(TextDecoration.ITALIC, false));
                    meta.lore(List.of(text(lore, NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false)));
                    if (meta instanceof SkullMeta head && Bukkit.getPlayer(owner) instanceof Player online) head.setOwningPlayer(online);
                });
                inv.setItem(slot, stack);
                actions.put(slot, action);
            }
            void show() { p.openInventory(inv); active.put(p.getUniqueId(), this); }
        }
    }

    @EventHandler public void click(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder(false) instanceof View.Chest chest)) return;
        e.setCancelled(true);
        var action = chest.actions.get(e.getRawSlot());
        if (action == null || !e.isLeftClick() || !(e.getWhoClicked() instanceof Player p) || !active.remove(p.getUniqueId(), chest)) return;
        p.getScheduler().run(plugin, task -> {
            if (p.getOpenInventory().getTopInventory().getHolder(false) == chest) action.run();
        }, null);
    }
    @EventHandler public void drag(InventoryDragEvent e) {
        if (e.getInventory().getHolder(false) instanceof View.Chest) e.setCancelled(true);
    }
    @EventHandler public void close(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder(false) instanceof View.Chest chest) || !(e.getPlayer() instanceof Player p)) return;
        if (!active.remove(p.getUniqueId(), chest) || chest.back == null || e.getReason() != InventoryCloseEvent.Reason.PLAYER) return;
        p.getScheduler().run(plugin, task -> {
            if (!active.containsKey(p.getUniqueId()) && p.getOpenInventory().getType() == InventoryType.CRAFTING) chest.back.run();
        }, null);
    }
}
