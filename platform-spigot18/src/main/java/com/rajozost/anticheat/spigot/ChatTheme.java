package com.rajozost.anticheat.spigot;

import org.bukkit.ChatColor;

/**
 * Cryon's chat colours. Text is white and values are Cryon blue, so nothing important is grey on the chat background;
 * grey is only for brackets and separators.
 */
public final class ChatTheme {

    /** {@code [Cryon] } in Cryon blue, followed by white text. */
    public static final String PREFIX = ChatColor.DARK_AQUA + "[" + ChatColor.AQUA + "Cryon" + ChatColor.DARK_AQUA
            + "] " + ChatColor.WHITE;

    private ChatTheme() {
    }
}
