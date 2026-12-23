package com.rajozost.anticheat.core.sim;

/** A client played by its own release's code (or a {@link VanillaRecording} of one), ticked by {@link VanillaClientRun}. */
public interface VanillaClient {

    int FORWARD = 1;
    int BACK = 2;
    int LEFT = 4;
    int RIGHT = 8;
    int JUMP = 16;
    int SHIFT = 32;
    int SPRINT = 64;

    /** What the client sends in a tick, in order. */
    interface Output {
        void flying(boolean pos, double x, double y, double z, boolean look, float yaw, float pitch, boolean ground);

        /** A sprint or sneak action ({@code ConnectionEvents.ACTION_*}). */
        void action(int action);

        /** 1.21.2+: the keys ({@link #FORWARD} ...). */
        void input(int keys);

        /** 1.21.2+: the end of the tick. */
        void tickEnd();
    }

    int protocol();

    /** The block of 1.8 state {@code id << 4 | data}, as ViaVersion shows it to the release. */
    void block(int x, int y, int z, int state);

    void spawn(double x, double y, double z, float yaw, float pitch);

    void depthStrider(int level);

    void velocity(double x, double y, double z);

    /** An absolute teleport ({@code handleMovePlayer}): the position, the look and no motion. */
    void teleport(double x, double y, double z, float yaw, float pitch);

    /**
     * 1.19+: the server refused the dig that emptied {@code x, y, z}; its answer brings the block back ({@code
     * ClientLevel.syncBlockState}), and a player inside it goes to {@code px, py, pz}, where it stood as it dug.
     */
    void blockBack(int x, int y, int z, int state, double px, double py, double pz);

    /** Starts or stops drawing a bow. */
    void useItem(boolean use);

    /** One client tick with {@code keys} held. */
    void tick(int keys, float yaw, float pitch, Output out);

    double x();

    double y();

    double z();

    boolean onGround();
}
