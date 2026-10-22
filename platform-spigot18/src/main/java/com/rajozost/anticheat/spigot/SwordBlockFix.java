package com.rajozost.anticheat.spigot;

import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.ItemStack;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Ends a sword block the server still holds when the client cannot be blocking. A 1.8.9 client releases the block
 * (C07 RELEASE_USE_ITEM) before it attacks: while the use key is held it drops every attack click. A player who
 * attacks while the server sees them blocking skipped the release (a bug or NoItemRelease) and would take half damage
 * from every hit. The same holds around windows: the client reads no keys while one is open and releases the block
 * once it closes.
 *
 * <p>Bukkit has no call to end item use. The server ends it on its next tick when the stack in hand is no longer the
 * stack being used ({@code EntityHuman.t_}), so the stack is replaced by an equal copy.
 */
final class SwordBlockFix implements Listener {

    private final CheckService checks;
    private final AtomicLong released = new AtomicLong();

    SwordBlockFix(CheckService checks) {
        this.checks = checks;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAttack(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player) {
            release((Player) event.getDamager());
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
        if (!checks.swordBlockFix() || !player.isBlocking()) {
            return;
        }
        ItemStack hand = player.getItemInHand();
        if (hand != null) {
            player.setItemInHand(hand.clone());
            released.incrementAndGet();
        }
    }

    /** Sword blocks ended since the server started. */
    long released() {
        return released.get();
    }
}
