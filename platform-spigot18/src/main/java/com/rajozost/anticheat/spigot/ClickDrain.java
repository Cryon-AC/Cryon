package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import org.bukkit.entity.Player;

/** ScaffoldF's, ScaffoldH's and NukerB's view of one session's clicks and digs, main thread; reused for every session. */
final class ClickDrain implements BlockSync.MainThreadChanges, BlockSync.ClickJudge {

    private final RecentChanges recent;
    private Session session;
    private Player player;
    private ScaffoldChecks scaffold;
    private NukerChecks nuker;
    private long now;

    ClickDrain(RecentChanges recent) {
        this.recent = recent;
    }

    void use(Session session, Player player, ScaffoldChecks scaffold, NukerChecks nuker, long now) {
        this.session = session;
        this.player = player;
        this.scaffold = scaffold;
        this.nuker = nuker;
        this.now = now;
    }

    @Override
    public boolean changed(int x, int y, int z) {
        return recent.changedByOther(player.getWorld(), x, y, z, now, player.getUniqueId());
    }

    @Override
    public boolean unsent(int x, int y, int z) {
        return recent.unsentLately(x, y, z);
    }

    @Override
    public void clicked(int x, int y, int z, int state) {
        clicked(x, y, z, state, -1);
    }

    @Override
    public void clicked(int x, int y, int z, int state, int info) {
        if (scaffold != null) {
            scaffold.clickedBlock(session.context(), x, y, z, state, info);
        }
    }

    @Override
    public void ownClicked(int x, int y, int z, int state, int info) {
        if (scaffold != null) {
            scaffold.ownBlockClicked(session.context(), x, y, z, state, info);
        }
    }

    @Override
    public void dug(int x, int y, int z, int state, boolean finish) {
        if (nuker != null) {
            nuker.dugBlock(session.context(), x, y, z, state, finish);
        }
    }
}
