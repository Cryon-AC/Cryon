package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.check.anchoraura.AnchorBaitChecks;
import com.rajozost.anticheat.core.check.autototem.SpareTotemChecks;
import com.rajozost.anticheat.core.check.autototem.TotemBaitChecks;
import com.rajozost.anticheat.core.check.client.ClientRules;
import com.rajozost.anticheat.core.check.crystalaura.CrystalBaitChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.sight.Occluders;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Which {@link CheckType}s can judge anybody on a server at all: read off what {@link CheckSet} and
 * {@link ModernCheckSet} register for the clients that can join it, so a new check needs no entry here. For the menu;
 * it changes nothing about what runs.
 */
public final class RuleScope {

    /** Registered for every client by a class they share with other rules, but judged on a modern server only. */
    private static final Set<CheckType> MODERN_ONLY = EnumSet.of(CheckType.TRIGGERBOT_B, CheckType.KILLAURA_R,
            CheckType.AIM_R, CheckType.BADPACKETS_Z, CheckType.CLIENT_J);

    /** Releases between which the registered checks differ ({@link ModernGates}, {@link CheckSet#via}). */
    private static final int[] RELEASES = {Protocols.V1_9, Protocols.V1_12, Protocols.V1_16, Protocols.V1_21_2,
            Protocols.V26_4};

    private final Set<CheckType> types = EnumSet.noneOf(CheckType.class);

    private RuleScope() {
    }

    /**
     * @param server the server's protocol
     * @param others clients of other releases can join (ViaVersion here or a proxy in front)
     */
    public static Set<CheckType> of(int server, boolean others) {
        RuleScope scope = new RuleScope();
        if (server <= Protocols.V1_8) {
            scope.addLegacy(Protocols.V1_8);
            for (int i = 0; others && i < RELEASES.length; i++) {
                scope.addLegacy(RELEASES[i]);
            }
            scope.types.removeAll(MODERN_ONLY);
        } else {
            scope.addModern(server, server);
            for (int i = 0; others && i < RELEASES.length; i++) {
                scope.addModern(RELEASES[i], server);
            }
            if (others) {
                // A 1.8 client is judged by 1.8.8's own checks there too.
                scope.addLegacy(Protocols.V1_8);
            }
        }
        return Collections.unmodifiableSet(scope.types);
    }

    private void take(Object check) {
        if (check instanceof RuleSource) {
            ((RuleSource) check).rules(rule -> types.add(rule.type));
        }
    }

    private void addLegacy(int client) {
        CheckSet set = new CheckSet(new Legacy(), CheckConfig::defaults, v -> { });
        set.everyClient(client, "");
        if (client <= Protocols.V1_8) {
            set.native18();
        } else {
            set.via(client, 0, 0);
        }
    }

    private void addModern(int client, int server) {
        new ModernCheckSet(new Modern(), new ModernGates(client, server, true, true, false), CheckConfig::defaults,
                v -> { }).add(client);
    }

    /** A connection nobody is on: the checks are made, listed and dropped. */
    private final class Legacy implements CheckSet.Host {
        private final CameraWatch camera = new CameraWatch();

        @Override
        public void add(Object check) {
            take(check);
        }

        @Override
        public CameraWatch camera() {
            return camera;
        }

        @Override
        public Occluders occluders() {
            return Occluders.PACKETS_ONLY;
        }

        @Override
        public PredictionChecks.FallDebt fallDebt() {
            return null;
        }

        @Override
        public Supplier<ClientRules> clientRules() {
            return () -> null;
        }
    }

    private final class Modern implements ModernCheckSet.Host {
        private final CameraWatch camera = new CameraWatch();

        @Override
        public void add(Object check) {
            take(check);
        }

        @Override
        public CameraWatch camera() {
            return camera;
        }

        @Override
        public Occluders occluders() {
            return Occluders.PACKETS_ONLY;
        }

        @Override
        public Supplier<ClientRules> clientRules() {
            return () -> null;
        }

        @Override
        public ClientBlocks blocks() {
            return null;
        }

        @Override
        public void addBaits(TotemBaitChecks totems, SpareTotemChecks spares, CrystalBaitChecks crystals,
                             AnchorBaitChecks anchors) {
            take(totems);
            take(spares);
            take(crystals);
            take(anchors);
        }
    }
}
