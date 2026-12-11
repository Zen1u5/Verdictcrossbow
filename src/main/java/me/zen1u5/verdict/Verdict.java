package me.zen1u5.verdict;

import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.command.*;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.*;

public final class Verdict extends JavaPlugin implements Listener, CommandExecutor {
    private NamespacedKey weaponKey;
    private NamespacedKey slowKey;
    private NamespacedKey verdictArrowKey;

    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Map<UUID, Long> reloads = new HashMap<>();

    private static final long COOLDOWN = 90_000L;
    private static final long RELOAD = 5_000L;
    private static final double MAX_RANGE = 100.0;
    private static final double VERDICT_DAMAGE = 2048.0;
    private static final double ARROW_SPEED_MULTIPLIER = 1.6;

    @Override
    public void onEnable() {
        weaponKey = new NamespacedKey(this, "verdict");
        slowKey = new NamespacedKey(this, "verdict_slow");
        verdictArrowKey = new NamespacedKey(this, "verdict_arrow");

        loadCooldowns();
        getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("verdict")).setExecutor(this);

        new BukkitRunnable() {
            @Override
            public void run() {
                for (Player player : Bukkit.getOnlinePlayers()) {
                    updateRestrictions(player);
                }
            }
        }.runTaskTimer(this, 1L, 5L);

        getLogger().info("Verdict has been enabled.");
    }

    @Override
    public void onDisable() {
        saveCooldowns();
        for (Player player : Bukkit.getOnlinePlayers()) {
            removeSlow(player);
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("verdict.admin")) {
            sender.sendMessage(ChatColor.RED + "No permission.");
            return true;
        }

        if (args.length == 3 && args[0].equalsIgnoreCase("crossbow")
                && args[1].equalsIgnoreCase("give")) {
            Player target = Bukkit.getPlayerExact(args[2]);
            if (target == null) {
                sender.sendMessage(ChatColor.RED + "Player not found.");
                return true;
            }

            Map<Integer, ItemStack> leftovers = target.getInventory().addItem(createVerdict());
            leftovers.values().forEach(item -> target.getWorld().dropItemNaturally(target.getLocation(), item));
            sender.sendMessage(ChatColor.LIGHT_PURPLE + "Verdict given to " + target.getName());
            return true;
        }

        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            sender.sendMessage(ChatColor.GREEN + "Verdict reloaded.");
            return true;
        }

        sender.sendMessage(ChatColor.GRAY + "/verdict crossbow give <player>");
        sender.sendMessage(ChatColor.GRAY + "/verdict reload");
        return true;
    }

    private ItemStack createVerdict() {
        ItemStack item = new ItemStack(Material.CROSSBOW);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(ChatColor.DARK_PURPLE + "" + ChatColor.BOLD + "Verdict");
        meta.setLore(Arrays.asList(
                ChatColor.GRAY + "An ancient weapon forged through a forbidden pact.",
                ChatColor.RED + "One-Shot Kill (Ignores Armor & Totems)",
                ChatColor.RED + "Range: 100 Blocks",
                ChatColor.RED + "Cooldown: 90s",
                ChatColor.RED + "Reload Time: 5s",
                ChatColor.RED + "No Elytra While Equipped",
                ChatColor.RED + "-15% Movement Speed",
                ChatColor.RED + "Sprinting Disabled",
                ChatColor.RED + "Requires Unique Ammunition",
                ChatColor.RED + "Cannot Be Crafted or Repaired"
        ));
        meta.setUnbreakable(true);
        meta.addEnchant(Enchantment.QUICK_CHARGE, 5, true);
        meta.getPersistentDataContainer().set(weaponKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isVerdict(ItemStack item) {
        return item != null && item.getType() == Material.CROSSBOW && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(weaponKey, PersistentDataType.BYTE);
    }

    private boolean holdingVerdict(Player player) {
        return isVerdict(player.getInventory().getItemInMainHand())
                || isVerdict(player.getInventory().getItemInOffHand());
    }

    @EventHandler
    public void onShoot(EntityShootBowEvent event) {
        if (!(event.getEntity() instanceof Player shooter) || !isVerdict(event.getBow())) return;
        if (!(event.getProjectile() instanceof Arrow firstArrow)) {
            event.setCancelled(true);
            return;
        }

        long now = System.currentTimeMillis();
        UUID shooterId = shooter.getUniqueId();
        if (now < cooldowns.getOrDefault(shooterId, 0L)
                || now < reloads.getOrDefault(shooterId, 0L)) {
            event.setCancelled(true);
            shooter.sendMessage(ChatColor.RED + "Verdict is not ready yet.");
            return;
        }

        cooldowns.put(shooterId, now + COOLDOWN);
        reloads.put(shooterId, now + RELOAD);
        saveCooldowns();

        Vector fastVelocity = firstArrow.getVelocity().clone().multiply(ARROW_SPEED_MULTIPLIER);
        firstArrow.setVelocity(fastVelocity);
        prepareVerdictArrow(firstArrow, shooter);
        trackRange(firstArrow, firstArrow.getLocation().clone());

        Location secondSpawn = firstArrow.getLocation().clone();
        Vector secondVelocity = fastVelocity.clone();

        // Fire the second arrow one tick later so each hit gets its own Totem check.
        new BukkitRunnable() {
            @Override
            public void run() {
                if (!shooter.isOnline() || !secondSpawn.getWorld().equals(shooter.getWorld())) return;
                Arrow secondArrow = secondSpawn.getWorld().spawn(secondSpawn, Arrow.class);
                secondArrow.setShooter(shooter);
                secondArrow.setVelocity(secondVelocity);
                secondArrow.setDamage(VERDICT_DAMAGE);
                prepareVerdictArrow(secondArrow, shooter);
                trackRange(secondArrow, secondSpawn);
            }
        }.runTaskLater(this, 1L);

        shooter.sendMessage(ChatColor.DARK_PURPLE + "VERDICT FIRED.");
    }

    private void prepareVerdictArrow(Arrow arrow, Player shooter) {
        arrow.setShooter(shooter);
        arrow.setDamage(VERDICT_DAMAGE);
        arrow.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
        arrow.getPersistentDataContainer().set(verdictArrowKey, PersistentDataType.BYTE, (byte) 1);
    }

    private void trackRange(Arrow arrow, Location origin) {
        new BukkitRunnable() {
            @Override
            public void run() {
                if (!arrow.isValid() || arrow.isDead()) {
                    cancel();
                    return;
                }
                if (!arrow.getWorld().equals(origin.getWorld())
                        || arrow.getLocation().distanceSquared(origin) > MAX_RANGE * MAX_RANGE) {
                    arrow.remove();
                    cancel();
                }
            }
        }.runTaskTimer(this, 1L, 1L);
    }

    @EventHandler
    public void onVerdictHit(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Arrow arrow)
                || !arrow.getPersistentDataContainer().has(verdictArrowKey, PersistentDataType.BYTE)
                || !(event.getEntity() instanceof LivingEntity target)) {
            return;
        }

        // Only Verdict hits bypass the damage immunity window. Fire and other damage stay vanilla.
        target.setNoDamageTicks(0);
        event.setDamage(VERDICT_DAMAGE);
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        if (event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_AIR
                && event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK) return;

        Player player = event.getPlayer();
        if (!isVerdict(player.getInventory().getItemInMainHand())) return;

        if (System.currentTimeMillis() < reloads.getOrDefault(player.getUniqueId(), 0L)) {
            event.setCancelled(true);
            player.sendMessage(ChatColor.GRAY + "Reloading...");
        }
    }

    private void updateRestrictions(Player player) {
        if (!holdingVerdict(player)) {
            removeSlow(player);
            return;
        }

        if (player.isSprinting()) player.setSprinting(false);
        if (player.isGliding()) player.setGliding(false);

        var attribute = player.getAttribute(Attribute.MOVEMENT_SPEED);
        if (attribute != null && attribute.getModifier(slowKey) == null) {
            attribute.addModifier(new AttributeModifier(
                    slowKey, -0.15, AttributeModifier.Operation.MULTIPLY_SCALAR_1));
        }
    }

    private void removeSlow(Player player) {
        var attribute = player.getAttribute(Attribute.MOVEMENT_SPEED);
        if (attribute != null) attribute.removeModifier(slowKey);
    }

    @EventHandler
    public void onGlide(EntityToggleGlideEvent event) {
        if (event.getEntity() instanceof Player player && event.isGliding() && holdingVerdict(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        saveCooldowns();
        removeSlow(event.getPlayer());
    }

    private void loadCooldowns() {
        for (String key : getConfig().getKeys(false)) {
            try {
                cooldowns.put(UUID.fromString(key), getConfig().getLong(key));
            } catch (IllegalArgumentException ignored) {
                // Ignore non-UUID config keys.
            }
        }
    }

    private void saveCooldowns() {
        for (Map.Entry<UUID, Long> entry : cooldowns.entrySet()) {
            getConfig().set(entry.getKey().toString(), entry.getValue());
        }
        saveConfig();
    }
}
