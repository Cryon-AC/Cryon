package com.rajozost.anticheat.spigot;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.util.Vector;

/**
 * The milder answer to a suspect ({@link SuspectRules}, off by default): its hits on players do a little less damage,
 * and players' hits push it a little further. The knockback is changed before the server writes its packet, so the
 * client and every check get the same number; only sideways, so nobody is thrown up into a longer fall. Main thread.
 */
final class SuspectHits implements Listener {

    private final CheckService checks;
    private final SessionRegistry sessions;
    /**
     * The suspect who was hit, until the knockback comes; null: none. The server fires it inside the attack, right after
     * the damage event, so a push in a later tick is not this hit's.
     */
    private Session struck;
    private long struckTick;
    /** The velocity its event began with. */
    private Vector before;

    SuspectHits(CheckService checks, SessionRegistry sessions) {
        this.checks = checks;
        this.sessions = sessions;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void weaken(EntityDamageByEntityEvent event) {
        SuspectRules rules = checks.settings().suspects();
        if (!rules.enabled || rules.damage == 1.0D || !(event.getEntity() instanceof Player)
                || event.getCause() == DamageCause.THORNS) {
            return;
        }
        Player attacker = attacker(event.getDamager());
        if (attacker == null || attacker == event.getEntity()) {
            return;
        }
        Session session = suspect(attacker, rules, System.nanoTime());
        if (session != null) {
            event.setDamage(event.getDamage() * rules.damage);
            session.penalties.countWeakenedHit();
        }
    }

    /** The hit stands: its knockback follows. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void struck(EntityDamageByEntityEvent event) {
        struck = null;
        SuspectRules rules = checks.settings().suspects();
        if (!rules.enabled || rules.knockback == 1.0D || event.getCause() != DamageCause.ENTITY_ATTACK
                || !(event.getDamager() instanceof Player) || !(event.getEntity() instanceof Player)) {
            return;
        }
        Player player = (Player) event.getEntity();
        struck = suspect(player, rules, System.nanoTime());
        struckTick = player.getWorld().getFullTime();
    }

    /** Before other plugins had their say. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void remember(PlayerVelocityEvent event) {
        if (struck != null) {
            before = event.getVelocity().clone();
        }
    }

    /**
     * 1.8.8 fires a hit's event with the motion the player had before the hit, and sends the hit's own unless a plugin
     * changed the event: so what will be sent is the player's motion now, or the event's once a plugin set it.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void push(PlayerVelocityEvent event) {
        Session session = struck;
        if (session == null) {
            return;
        }
        struck = null;
        if (event.getPlayer().getWorld().getFullTime() != struckTick
                || !event.getPlayer().getUniqueId().equals(session.context().uuid())) {
            return;
        }
        double more = checks.settings().suspects().knockback;
        Vector push = event.getVelocity().equals(before) ? event.getPlayer().getVelocity() : event.getVelocity();
        event.setVelocity(new Vector(push.getX() * more, push.getY(), push.getZ() * more));
        session.penalties.countHarderKnockback();
    }

    private Session suspect(Player player, SuspectRules rules, long now) {
        Session session = sessions.get(player.getUniqueId());
        return session != null && checks.punisher().suspect(session, rules, now) ? session : null;
    }

    private static Player attacker(Entity damager) {
        Object source = damager instanceof Projectile ? ((Projectile) damager).getShooter() : damager;
        return source instanceof Player ? (Player) source : null;
    }
}
