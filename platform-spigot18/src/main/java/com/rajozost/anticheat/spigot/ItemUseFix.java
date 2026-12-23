package com.rajozost.anticheat.spigot;

import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Ends an item use the server still holds when the client cannot be using its item. A 1.8.9 client drops every attack
 * click while it uses one, and releases a sword block (C07 RELEASE_USE_ITEM) before it attacks. A player who attacks
 * while the server sees them blocking skipped the release (a bug or NoItemRelease) and would take half damage from
 * every hit; one who attacks while the server feeds them ended the meal for the client only
 * ({@link com.rajozost.anticheat.core.self.StaleUse}) and would eat and hit at once. The same holds for a sword block
 * around windows: the client reads no keys while one is open and releases the block once it closes.
 *
 * <p>Bukkit has no call to end item use. The server ends it on its next tick when the stack in hand is no longer the
 * stack being used ({@code EntityHuman.t_}), so the stack is replaced by an equal copy.
 */
final class ItemUseFix implements Listener {

    private final CheckService checks;
    private final SessionRegistry sessions;

    ItemUseFix(CheckService checks, SessionRegistry sessions) {
        this.checks = checks;
        this.sessions = sessions;
    }

    /** Not for thorns: the damager is the player who was hit, and may well be blocking or eating. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAttack(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player) || event.getCause() == EntityDamageEvent.DamageCause.THORNS) {
            return;
        }
        Player attacker = (Player) event.getDamager();
        if (attacker.isBlocking()) {
            release(attacker);
            return;
        }
        Session session = checks.settings().itemUseFix() ? sessions.get(attacker.getUniqueId()) : null;
        if (session != null && session.context().hand().staleUse().take()) {
            replaceHand(attacker);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        release(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        release(event.getPlayer());
    }

    private void release(HumanEntity player) {
        if (checks.settings().swordBlockFix() && player.isBlocking()) {
            replaceHand(player);
        }
    }

    private static void replaceHand(HumanEntity player) {
        ItemStack hand = player.getItemInHand();
        if (hand != null) {
            player.setItemInHand(hand.clone());
        }
    }
}
