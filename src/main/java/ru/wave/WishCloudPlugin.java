package ru.wave;

import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.*;

public final class WishCloudPlugin extends JavaPlugin implements Listener {

    private NamespacedKey wishKey;
    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Map<UUID, BukkitTask> flights = new HashMap<>();

    private static final double DAMAGE = 15.0;       // 15 HP = 7,5 сердец
    private static final long COOLDOWN_MS = 30_000;  // 30 секунд
    private static final int SEARCH_RADIUS = 15;     // где ищем ближайшего игрока
    private static final int RISE = 10;              // высота выброса вверх
    private static final int BOOM_RADIUS = 4;        // радиус взрыва облака

    @Override
    public void onEnable() {
        wishKey = new NamespacedKey(this, "wish_cloud");
        getServer().getPluginManager().registerEvents(this, this);

        Objects.requireNonNull(getCommand("wish")).setExecutor((sender, cmd, label, args) -> {
            if (args.length == 1 && args[0].equalsIgnoreCase("give") && sender instanceof Player p) {
                p.getInventory().addItem(createScroll());
                p.sendMessage(ChatColor.AQUA + "Вы получили свиток «Облако желаний»!");
                return true;
            }
            sender.sendMessage(ChatColor.YELLOW + "Использование: /wish give");
            return true;
        });
    }

    private ItemStack createScroll() {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(ChatColor.AQUA + "" + ChatColor.BOLD + "Облако желаний");
        meta.setLore(Arrays.asList(
                ChatColor.GRAY + "ПКМ — облако засосет ближайшего игрока",
                ChatColor.GRAY + "и выбросит его на " + RISE + " блоков вверх.",
                ChatColor.GRAY + "На падении облако взорвется.",
                ChatColor.GRAY + "Урон: 15 HP. Перезарядка: 30 сек."
        ));
        meta.getPersistentDataContainer().set(wishKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;

        ItemStack item = e.getItem();
        if (item == null || !item.hasItemMeta()) return;
        if (!item.getItemMeta().getPersistentDataContainer().has(wishKey, PersistentDataType.BYTE)) return;

        e.setCancelled(true);
        Player caster = e.getPlayer();

        long now = System.currentTimeMillis();
        long last = cooldowns.getOrDefault(caster.getUniqueId(), 0L);
        if (now - last < COOLDOWN_MS) {
            long left = (COOLDOWN_MS - (now - last)) / 1000 + 1;
            caster.sendMessage(ChatColor.RED + "Облако желаний еще не готово! Осталось " + left + " сек.");
            return;
        }

        // Ищем ближайшего игрока, кроме самого кастера
        Player target = null;
        double best = Double.MAX_VALUE;
        for (Player other : caster.getWorld().getPlayers()) {
            if (other.equals(caster) || !other.isOnline() || other.isDead()) continue;
            double d = other.getLocation().distance(caster.getLocation());
            if (d < SEARCH_RADIUS && d < best) {
                best = d;
                target = other;
            }
        }
        if (target == null) {
            caster.sendMessage(ChatColor.RED + "Поблизости нет игроков!");
            return;
        }
        if (flights.containsKey(target.getUniqueId())) {
            caster.sendMessage(ChatColor.RED + "Этот игрок уже летит в облаке!");
            return;
        }

        cooldowns.put(caster.getUniqueId(), now);
        caster.sendMessage(ChatColor.AQUA + "Облако желаний захватило " + target.getName() + "!");
        target.sendMessage(ChatColor.AQUA + "Вас засосало облако желаний!");

        // 1. Присасывание: четыре тика тянем игрока к кастеру
        Location casterLoc = caster.getLocation().clone();
        final int[] suck = {0};
        BukkitTask[] suckRef = new BukkitTask[1];
        suckRef[0] = getServer().getScheduler().runTaskTimer(this, () -> {
            suck[0]++;
            if (!target.isOnline()) { suckRef[0].cancel(); return; }
            if (suck[0] > 4) { suckRef[0].cancel(); return; }
            Vector pull = casterLoc.toVector().subtract(target.getLocation().toVector());
            if (pull.lengthSquared() > 0.01) {
                pull.normalize().multiply(0.6);
                pull.setY(0.2);
                target.setVelocity(pull);
            }
            target.getWorld().spawnParticle(Particle.CLOUD, target.getLocation(), 8, 0.3, 0.3, 0.3, 0.02);
        }, 1L, 1L);

        // 2. Выброс вверх на 10 блоков
        getServer().getScheduler().runTaskLater(this, () -> {
            if (!target.isOnline()) return;
            target.setVelocity(new Vector(0, 2.0, 0));
            target.getWorld().spawnParticle(Particle.CLOUD, target.getLocation(), 30, 0.5, 0.5, 0.5, 0.1);
            target.getWorld().playSound(target.getLocation(), Sound.ENTITY_ENDER_DRAGON_FLAP, 1f, 1.5f);

            // 3. Следим за полетом: взрыв в момент падения
            Location start = target.getLocation().clone();
            final long[] ticks = {0};
            BukkitTask[] task = new BukkitTask[1];
            task[0] = getServer().getScheduler().runTaskTimer(this, () -> {
                ticks[0] += 2;
                if (!target.isOnline() || target.isDead()) { task[0].cancel(); return; }

                target.getWorld().spawnParticle(Particle.CLOUD, target.getLocation(), 10, 0.6, 0.6, 0.6, 0.05);

                double risen = target.getLocation().getY() - start.getY();
                boolean startedFalling = target.getVelocity().getY() <= 0.05 && risen > 2;
                boolean timeout = ticks[0] > 120;
                if (startedFalling || timeout) {
                    task[0].cancel();
                    explode(target, caster);
                }
            }, 4L, 2L);
            flights.put(target.getUniqueId(), task[0]);
        }, 5L);
    }

    private void explode(Player target, Player caster) {
        flights.remove(target.getUniqueId());
        Location loc = target.getLocation();
        World w = loc.getWorld();

        w.playSound(loc, Sound.ENTITY_GENERIC_EXPLODE, 2f, 1f);
        w.spawnParticle(Particle.EXPLOSION_EMITTER, loc, 1, 0, 0, 0, 0);
        w.spawnParticle(Particle.CLOUD, loc, 100, 2.5, 1.5, 2.5, 0.2);

        // Основной урон - игроку, которого поймало облако
        target.damage(DAMAGE, caster);
        target.setFallDistance(0);
        target.setVelocity(new Vector(0, 0.6, 0));

        // Соседей в радиусе тоже накрывает взрывом
        for (Player other : w.getPlayers()) {
            if (other.equals(target) || !other.isOnline()) continue;
            if (other.getLocation().distance(loc) <= BOOM_RADIUS) {
                other.damage(DAMAGE, caster);
            }
        }
    }
}
