package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;

/** Legit: stands where it was put and looks around now and then (a target that takes the knockback it gets). */
public class Dummy implements Bot.Script {

    private Aim aim;
    private float lookYaw;
    private float lookPitch;

    @Override
    public void start(Bot b) {
        aim = new Aim(b.random);
        lookYaw = b.yaw;
    }

    @Override
    public void tick(Bot b) {
        if (b.random.nextInt(60) == 0) {
            lookYaw = b.yaw + (float) (b.random.nextGaussian() * 40.0D);
            lookPitch = (float) (b.random.nextGaussian() * 10.0D);
        }
        aim.toward(b, lookYaw, lookPitch);
        b.forward = 0;
        b.strafe = 0;
    }
}
