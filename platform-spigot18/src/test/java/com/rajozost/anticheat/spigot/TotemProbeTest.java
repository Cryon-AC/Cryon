package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.autototem.TotemBaitChecks;
import com.rajozost.anticheat.core.check.autototem.TotemPopTrial;
import com.rajozost.anticheat.core.check.autototem.TotemQuestion;
import org.junit.jupiter.api.Test;

import java.util.UUID;

class TotemProbeTest {

    /** Whoever holds no totem gets no look-alike, and staff hears so in the end. */
    @Test
    void staffHearsWhenThereWasNoTotem() {
        PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
        TotemBaitChecks check = new TotemBaitChecks(CheckConfig::defaults, v -> { });
        player.addListeners(check);
        String[] said = new String[1];
        check.ask(new TotemQuestion(TotemProbe.DEALS, asked -> said[0] = TotemProbe.result(asked)));
        for (int i = 0; i < 2_000 && said[0] == null; i++) {
            player.clientFlying(i * 50_000_000L, false, 0D, 0D, 0D, false, 0F, 0F, true);
        }
        assertTrue(said[0].contains("not finished") && said[0].contains("0 of 0"), said[0]);
        assertTrue(!check.asked() && !check.asking());
    }

    @Test
    void staffReadsWhatThePopsShowed() {
        String[] said = new String[1];
        PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
        TotemPopTrial trial = new TotemPopTrial();
        trial.setTable(new TotemPopTrial.Table() {
            @Override
            public boolean pop() {
                return false;
            }

            @Override
            public void restore() {
            }
        });
        player.addListeners(trial);
        trial.ask(new TotemQuestion(TotemPopTrial.POPS, asked -> said[0] = TotemProbe.popResult(asked)));
        for (int i = 0; i < 2_000 && said[0] == null; i++) {
            player.clientFlying(i * 50_000_000L, false, 0D, 0D, 0D, false, 0F, 0F, true);
        }
        assertTrue(said[0].contains("not finished") && said[0].contains("0 of 0 pops"), said[0]);
        assertTrue(!trial.asked());
    }
}
