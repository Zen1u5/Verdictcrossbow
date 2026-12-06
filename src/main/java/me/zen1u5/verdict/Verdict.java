
package me.zen1u5.verdict;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.command.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.*;

public final class Verdict extends JavaPlugin
        implements Listener, CommandExecutor {

    private NamespacedKey weaponKey;
    private NamespacedKey slowKey;

    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Map<UUID, Long> reloads = new HashMap<>();

    private static final long COOLDOWN = 90_000;
    private static final long RELOAD = 5_000;
    private static final double MAX_RANGE = 100.0;

    @Override
    public void onEnable() {
        weaponKey = new NamespacedKey(this, "verdict");
        slowKey = new NamespacedKey(this, "verdict_slow");

        loadCooldowns();

        getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("verdict"))
                .setExecutor(this);

        new BukkitRunnable() {
            @Override
            public void run() {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    updateRestrictions(p);
                }
            }
        }.runTaskTimer(this, 1L, 5L);

        getLogger().info("Verdict has been enabled.");
    }

    @Override
    public void onDisable() {
        saveCooldowns();

        for (Player p : Bukkit.getOnlinePlayers()) {
            removeSlow(p);
        }
    }

    // COMMANDS

    @Override
    public boolean onCommand(
            CommandSender sender,
            Command command,
            String label,
            String[] args) {

        if (!sender.hasPermission("verdict.admin")) {
            sender.sendMessage(ChatColor.RED + "No permission.");
            return true;
        }

        if (args.length == 3
                && args[0].equalsIgnoreCase("crossbow")
                && args[1].equalsIgnoreCase("give")) {

            Player target = Bukkit.getPlayerExact(args[2]);

            if (target == null) {
                sender.sendMessage(ChatColor.RED + "Player not found.");
                return true;
            }

            target.getInventory().addItem(createVerdict());

            sender.sendMessage(ChatColor.LIGHT_PURPLE
                    + "Verdict given to " + target.getName());

            return true;
        }

        if (args.length == 1
                && args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            sender.sendMessage(ChatColor.GREEN + "Verdict reloaded.");
            return true;
        }

        sender.sendMessage(ChatColor.GRAY
                + "/verdict crossbow give <player>");
        sender.sendMessage(ChatColor.GRAY + "/verdict reload");

        return true;
    }

    // CREATE CROSSBOW

    private ItemStack createVerdict() {
        ItemStack item = new ItemStack(Material.CROSSBOW);
        ItemMeta meta = item.getItemMeta();

        meta.setDisplayName(ChatColor.DARK_PURPLE
                + "" + ChatColor.BOLD + "Verdict");

        meta.setLore(Arrays.asList(
                ChatColor.GRAY + "A forbidden relic of Dusk SMP.",
                "",
                ChatColor.RED + "90 second cooldown",
                ChatColor.GRAY + "5 second reload",
                ChatColor.GRAY + "100 block range"
        ));

        meta.setUnbreakable(true);

        meta.getPersistentDataContainer().set(
                weaponKey,
                PersistentDataType.BYTE,
                (byte) 1
        );

        item.setItemMeta(meta);
        return item;
    }

    private boolean isVerdict(ItemStack item) {
        return item != null
                && item.getType() == Material.CROSSBOW
                && item.hasItemMeta()
                && item.getItemMeta()
                .getPersistentDataContainer()
                .has(weaponKey, PersistentDataType.BYTE);
    }

    private boolean holdingVerdict(Player p) {
        return isVerdict(p.getInventory().getItemInMainHand())
                || isVerdict(p.getInventory().getItemInOffHand());
    }

    // FIRING

    @EventHandler
    public void onShoot(EntityShootBowEvent event) {

        if (!(event.getEntity() instanceof Player p)) return;
        if (!isVerdict(event.getBow())) return;

        if (!(event.getProjectile() instanceof Arrow arrow)) {
            event.setCancelled(true);
            return;
        }

        long now = System.currentTimeMillis();
        UUID uuid = p.getUniqueId();

        long cooldown = cooldowns.getOrDefault(uuid, 0L);
        long reload = reloads.getOrDefault(uuid, 0L);

        if (now < cooldown || now < reload) {
            event.setCancelled(true);

            p.sendMessage(ChatColor.RED
                    + "Verdict is not ready yet.");

            return;
        }

        cooldowns.put(uuid, now + COOLDOWN);
        reloads.put(uuid, now + RELOAD);

        saveCooldowns();

        Location origin = arrow.getLocation().clone();

        // Maximum projectile range: 100 blocks.
        new BukkitRunnable() {
            @Override
            public void run() {
                if (!arrow.isValid() || arrow.isDead()) {
                    cancel();
                    return;
                }

                if (!arrow.getWorld().equals(origin.getWorld())
                        || arrow.getLocation().distanceSquared(origin)
                        > MAX_RANGE * MAX_RANGE) {
                    arrow.remove();
                    cancel();
                }
            }
        }.runTaskTimer(this, 1L, 1L);

        p.sendMessage(ChatColor.DARK_PURPLE
                + "VERDICT FIRED.");
    }

    // RELOAD

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {

        if (event.getHand() != EquipmentSlot.HAND) return;

        if (event.getAction()
                != org.bukkit.event.block.Action.RIGHT_CLICK_AIR
                && event.getAction()
                != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK) {
            return;
        }

        Player p = event.getPlayer();

        if (!isVerdict(p.getInventory().getItemInMainHand())) return;

        long reload = reloads.getOrDefault(p.getUniqueId(), 0L);

        if (System.currentTimeMillis() < reload) {
            event.setCancelled(true);
            p.sendMessage(ChatColor.GRAY + "Reloading...");
        }
    }

    // MOVEMENT RESTRICTIONS

    private void updateRestrictions(Player p) {

        if (!holdingVerdict(p)) {
            removeSlow(p);
            return;
        }

        if (p.isSprinting()) {
            p.setSprinting(false);
        }

        if (p.isGliding()) {
            p.setGliding(false);
        }

        var attribute = p.getAttribute(Attribute.MOVEMENT_SPEED);

        if (attribute != null
                && attribute.getModifier(slowKey) == null) {

            attribute.addModifier(new AttributeModifier(
                    slowKey,
                    -0.15,
                    AttributeModifier.Operation.MULTIPLY_SCALAR_1
            ));
        }
    }

    private void removeSlow(Player p) {
        var attribute = p.getAttribute(Attribute.MOVEMENT_SPEED);

        if (attribute != null) {
            attribute.removeModifier(slowKey);
        }
    }

    @EventHandler
    public void onGlide(EntityToggleGlideEvent event)
        if (event.isGliding() && holdingVerdict(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        saveCooldowns();
    }

   @EventHandler
public void onGlide(EntityToggleGlideEvent event) {
    if (event.getEntity() instanceof Player player
            && event.isGliding()
            && holdingVerdict(player)) {
        event.setCancelled(true);
    }
}

    // PERSISTENT COOLDOWNS

    private void loadCooldowns() {
        for (String key : getConfig().getKeys(false)) {
            try {
                cooldowns.put(
                        UUID.fromString(key),
                        getConfig().getLong(key)
                );
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private void saveCooldowns() {
        for (Map.Entry<UUID, Long> entry : cooldowns.entrySet()) {
            getConfig().set(
                    entry.getKey().toString(),
                    entry.getValue()
            );
        }

        saveConfig();
    }
}
