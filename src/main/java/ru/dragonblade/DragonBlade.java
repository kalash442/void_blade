package ru.dragonblade;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class DragonBlade extends JavaPlugin implements Listener {

    private final Map<UUID, Integer> hits = new HashMap<>();
    private final Map<UUID, Integer> lastHit = new HashMap<>();
    private final Map<UUID, Long> fieldCd = new HashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
    }

    // ---------- определение меча ----------
    private boolean isSword(ItemStack item) {
        if (item == null || item.getType().isAir()) return false;
        ItemMeta meta = item.getItemMeta();
        if (meta == null || !meta.hasItemModel()) return false;
        NamespacedKey model = meta.getItemModel();
        for (String s : getConfig().getStringList("item-models")) {
            NamespacedKey k = NamespacedKey.fromString(s.trim());
            if (k != null && k.equals(model)) return true;
        }
        return false;
    }

    private void bar(Player p, String text, NamedTextColor color) {
        p.sendActionBar(Component.text(text, color));
    }

    private boolean isTarget(UUID owner, LivingEntity t) {
        if (t.getUniqueId().equals(owner) || t instanceof ArmorStand || t.isDead()) return false;
        if (t instanceof Player p && (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR)) return false;
        if (t instanceof Tameable tm && owner.equals(tm.getOwnerUniqueId())) return false;
        return true;
    }

    // ================= 1. Усиленный удар =================
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player p)) return;
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        if (!(e.getEntity() instanceof LivingEntity t) || t instanceof ArmorStand) return;
        if (!isSword(p.getInventory().getItemInMainHand())) return;

        UUID id = p.getUniqueId();
        lastHit.put(id, Bukkit.getCurrentTick());
        int need = getConfig().getInt("power-hit.hits-needed", 4);
        int n = hits.getOrDefault(id, 0);
        if (n >= need) {
            e.setDamage(e.getDamage() * getConfig().getDouble("power-hit.multiplier", 2.0));
            hits.put(id, 0);
            World w = t.getWorld();
            Location at = t.getLocation().add(0, t.getHeight() / 2, 0);
            w.spawnParticle(Particle.CRIT, at, 30, 0.4, 0.5, 0.4, 0.3);
            w.spawnParticle(Particle.PORTAL, at, 40, 0.4, 0.5, 0.4, 0.2);
            w.playSound(at, Sound.ENTITY_PLAYER_ATTACK_CRIT, 1.2f, 0.7f);
            bar(p, "Усиленный удар!", NamedTextColor.GOLD);
        } else {
            n++;
            hits.put(id, n);
            if (n >= need) bar(p, "Усиленный удар готов!", NamedTextColor.GOLD);
            else bar(p, "Серия: " + n + "/" + need, NamedTextColor.LIGHT_PURPLE);
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        Action a = e.getAction();
        if (!isSword(p.getInventory().getItemInMainHand())) return;
        UUID id = p.getUniqueId();

        // --- замах без попадания = промах ---
        boolean swing = a == Action.LEFT_CLICK_AIR
                || (a == Action.LEFT_CLICK_BLOCK && getConfig().getBoolean("power-hit.miss-on-block", true));
        if (swing) {
            if (hits.getOrDefault(id, 0) == 0) return;
            final int tick = Bukkit.getCurrentTick();
            // проверяем через тик: если за это время не было попадания по существу - это промах
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (lastHit.getOrDefault(id, -100) >= tick - 1) return;
                if (hits.getOrDefault(id, 0) > 0) {
                    hits.put(id, 0);
                    Player pl = Bukkit.getPlayer(id);
                    if (pl != null) bar(pl, "Промах: серия сброшена", NamedTextColor.GRAY);
                }
            }, 1L);
            return;
        }

        // --- ПКМ: энергетическое поле ---
        if (a != Action.RIGHT_CLICK_AIR && a != Action.RIGHT_CLICK_BLOCK) return;
        if (a == Action.RIGHT_CLICK_BLOCK && !p.isSneaking()
                && e.getClickedBlock() != null && e.getClickedBlock().getType().isInteractable()) return;

        long cd = (long) (getConfig().getDouble("field.cooldown-seconds", 20) * 1000);
        long now = System.currentTimeMillis();
        Long prev = fieldCd.get(id);
        if (cd > 0 && prev != null && now - prev < cd) {
            bar(p, String.format("Перезарядка: %d c", (long) Math.ceil((cd - (now - prev)) / 1000.0)), NamedTextColor.RED);
            return;
        }
        fieldCd.put(id, now);
        startField(p);
    }

    @EventHandler
    public void onHeld(PlayerItemHeldEvent e) {
        hits.remove(e.getPlayer().getUniqueId()); // сменил предмет - серия сброшена
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        hits.remove(id);
        lastHit.remove(id);
    }

    // ================= 2. Энергетическое поле =================
    private Color hex(String s, Color def) {
        try {
            return Color.fromRGB(Integer.parseInt(s.replace("#", "").trim(), 16));
        } catch (Exception ex) {
            return def;
        }
    }

    private void startField(Player p) {
        var c = getConfig();
        final double r = c.getDouble("field.radius", 7);
        final int delay = Math.max(1, (int) (c.getDouble("field.delay-seconds", 2) * 20));
        final double dmg = c.getDouble("field.damage", 8.0);
        final Color from = hex(c.getString("field.color-start", "#C77DFF"), Color.PURPLE);
        final Color to = hex(c.getString("field.color-end", "#4B1FA8"), Color.fromRGB(75, 31, 168));
        final Location center = p.getLocation().clone();
        final World w = center.getWorld();
        final UUID owner = p.getUniqueId();

        w.playSound(center, Sound.ENTITY_ENDER_DRAGON_GROWL, 0.9f, 1.3f);
        bar(p, "Энергетическое поле!", NamedTextColor.LIGHT_PURPLE);

        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (t % 2 == 0) draw(w, center, r, t, delay, from, to);
                if (t % 10 == 0) warn(center, r, owner);
                if (t >= delay) {
                    detonate(w, center, r, dmg, owner);
                    cancel();
                    return;
                }
                t++;
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    /** Внешнее кольцо + столбы + сжимающееся внутреннее кольцо (показывает, сколько осталось). */
    private void draw(World w, Location c, double r, int t, int delay, Color from, Color to) {
        Particle.DustTransition dust = new Particle.DustTransition(from, to, 1.3f);
        int points = (int) Math.max(24, r * 10);
        for (int i = 0; i < points; i++) {
            double ang = 2 * Math.PI * i / points;
            double x = Math.cos(ang) * r, z = Math.sin(ang) * r;
            w.spawnParticle(Particle.DUST_COLOR_TRANSITION, c.getX() + x, c.getY() + 0.15, c.getZ() + z, 1, 0, 0, 0, 0, dust);
        }
        for (int i = 0; i < 12; i++) {
            double ang = 2 * Math.PI * i / 12 + t * 0.03;
            double x = Math.cos(ang) * r, z = Math.sin(ang) * r;
            for (double y = 0.4; y <= 3.0; y += 0.6) {
                w.spawnParticle(Particle.DUST_COLOR_TRANSITION, c.getX() + x, c.getY() + y, c.getZ() + z, 1, 0, 0, 0, 0, dust);
            }
        }
        double inner = r * (1.0 - (double) t / delay);
        int ip = (int) Math.max(8, inner * 8);
        for (int i = 0; i < ip; i++) {
            double ang = 2 * Math.PI * i / ip;
            w.spawnParticle(Particle.DUST_COLOR_TRANSITION, c.getX() + Math.cos(ang) * inner, c.getY() + 0.2,
                    c.getZ() + Math.sin(ang) * inner, 1, 0, 0, 0, 0, dust);
        }
    }

    private void warn(Location c, double r, UUID owner) {
        for (Entity en : c.getWorld().getNearbyEntities(c, r, r, r)) {
            if (!(en instanceof Player pl) || !isTarget(owner, pl)) continue;
            if (center(pl).distanceSquared(c) <= r * r) bar(pl, "Вы в энергетическом поле! Выбирайтесь!", NamedTextColor.RED);
        }
    }

    private Location center(LivingEntity t) {
        return t.getLocation().add(0, t.getHeight() / 2, 0);
    }

    private void detonate(World w, Location c, double r, double dmg, UUID owner) {
        // взрыв-кольцо
        int points = (int) Math.max(30, r * 12);
        for (int i = 0; i < points; i++) {
            double ang = 2 * Math.PI * i / points;
            w.spawnParticle(Particle.PORTAL, c.getX() + Math.cos(ang) * r, c.getY() + 0.3, c.getZ() + Math.sin(ang) * r, 6, 0.2, 0.3, 0.2, 0.1);
        }
        w.spawnParticle(Particle.PORTAL, c.getX(), c.getY() + 0.5, c.getZ(), 120, r / 3, 0.6, r / 3, 0.2);
        w.playSound(c, Sound.ENTITY_GENERIC_EXPLODE, 1.2f, 1.4f);

        Player ownerPlayer = Bukkit.getPlayer(owner);
        for (Entity en : w.getNearbyEntities(c, r, r, r)) {
            if (!(en instanceof LivingEntity t) || !isTarget(owner, t)) continue;
            if (center(t).distanceSquared(c) > r * r) continue;   // успел выбраться
            if (ownerPlayer != null) t.damage(dmg, ownerPlayer);
            else t.damage(dmg);
            w.spawnParticle(Particle.PORTAL, center(t), 25, 0.3, 0.4, 0.3, 0.2);
            if (t instanceof Player pl) bar(pl, "Вас накрыло энергетическим полем!", NamedTextColor.DARK_PURPLE);
        }
    }

    // ---------- выдача меча ----------
    private String fmt(double d) {
        return d == Math.floor(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    private String fill(String s) {
        var c = getConfig();
        return s.replace("%hits%", fmt(c.getDouble("power-hit.hits-needed", 4)))
                .replace("%multiplier%", fmt(c.getDouble("power-hit.multiplier", 2.0)))
                .replace("%radius%", fmt(c.getDouble("field.radius", 7)))
                .replace("%delay%", fmt(c.getDouble("field.delay-seconds", 2)))
                .replace("%damage%", fmt(c.getDouble("field.damage", 8.0)))
                .replace("%cooldown%", fmt(c.getDouble("field.cooldown-seconds", 20)));
    }

    private ItemStack createSword() {
        var c = getConfig();
        Material mat = Material.matchMaterial(c.getString("base-material", "NETHERITE_SWORD"));
        if (mat == null) mat = Material.NETHERITE_SWORD;
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        List<String> models = c.getStringList("item-models");
        NamespacedKey key = NamespacedKey.fromString(models.isEmpty() ? "server:dragon_blade" : models.get(0).trim());
        if (key != null) meta.setItemModel(key);
        MiniMessage mm = MiniMessage.miniMessage();
        meta.displayName(mm.deserialize(fill(c.getString("item.name", "<!i><b><#C77DFF>Void Blade"))));
        List<Component> lore = new ArrayList<>();
        boolean noCd = c.getDouble("field.cooldown-seconds", 20) <= 0;
        for (String line : c.getStringList("item.lore")) {
            if (noCd && line.contains("%cooldown%")) continue;
            lore.add(mm.deserialize(fill(line)));
        }
        meta.lore(lore);
        meta.setUnbreakable(c.getBoolean("item.unbreakable", true));
        item.setItemMeta(meta);
        return item;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length >= 1 && args[0].equalsIgnoreCase("give")) {
            if (!sender.hasPermission("dragonblade.give")) {
                sender.sendMessage(Component.text("Нет прав.", NamedTextColor.RED));
                return true;
            }
            Player target = args.length >= 2 ? getServer().getPlayer(args[1])
                    : (sender instanceof Player pl ? pl : null);
            if (target == null) {
                sender.sendMessage(Component.text("Игрок не найден.", NamedTextColor.RED));
                return true;
            }
            target.getInventory().addItem(createSword());
            sender.sendMessage(Component.text("Выдан Void Blade: " + target.getName(), NamedTextColor.LIGHT_PURPLE));
            return true;
        }
        sender.sendMessage(Component.text("/dragonblade give [игрок]", NamedTextColor.GRAY));
        return true;
    }
}
