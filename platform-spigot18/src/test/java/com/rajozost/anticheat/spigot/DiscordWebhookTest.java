package com.rajozost.anticheat.spigot;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/** No worker is started and no HTTP connection is made by these policy/queue tests. */
class DiscordWebhookTest {

    private static DiscordWebhook.Settings settings(boolean enabled, boolean alerts, boolean confirmedOnly,
                                                    int minimum, boolean bans) {
        return new DiscordWebhook.Settings(enabled, "https://example.invalid", "AC", alerts,
                confirmedOnly, minimum, bans, 10L);
    }

    @Test
    void defaultSettingsAreInactiveAndConfiguredRangesAreClamped() {
        YamlConfiguration file = new YamlConfiguration();
        DiscordWebhook.Settings defaults = DiscordWebhook.Settings.read(file);
        assertFalse(defaults.usable());
        assertTrue(defaults.confirmedOnly);
        assertEquals(10_000L, defaults.batchMillis);
        file.set("discord.enabled", true);
        file.set("discord.webhook-url", " https://example.invalid ");
        file.set("discord.min-player-percent", 101);
        file.set("discord.batch-seconds", 0);
        DiscordWebhook.Settings read = DiscordWebhook.Settings.read(file);
        assertTrue(read.usable());
        assertEquals(100, read.minPlayerPercent);
        assertEquals(2000L, read.batchMillis);
        file.set("discord.min-player-percent", -1);
        file.set("discord.webhook-url", "http://example.invalid");
        read = DiscordWebhook.Settings.read(file);
        assertEquals(0, read.minPlayerPercent);
        assertFalse(read.usable());
    }

    @Test
    void confirmedAndRatingBoundariesRespectDeliveryPolicy() {
        DiscordWebhook webhook = new DiscordWebhook(Logger.getAnonymousLogger());
        assertFalse(webhook.wantsAlert(true, 100));
        assertFalse(webhook.wantsBans());
        assertFalse(webhook.test("test"));
        webhook.configure(settings(true, true, true, 50, true));
        assertFalse(webhook.wantsAlert(true, 49));
        assertFalse(webhook.wantsAlert(false, 50));
        assertTrue(webhook.wantsAlert(true, 50));
        assertTrue(webhook.wantsBans());
        webhook.configure(settings(true, true, false, 50, false));
        assertTrue(webhook.wantsAlert(false, 50));
        assertFalse(webhook.wantsBans());
        webhook.configure(settings(true, false, false, 0, false));
        assertFalse(webhook.wantsAlert(true, 100));
        assertTrue(webhook.test("test"), "staff test bypasses alert switches but requires an active webhook");
    }

    private static Object field(DiscordWebhook webhook, String name) throws Exception {
        Field f = DiscordWebhook.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(webhook);
    }

    @Test
    void queueIsBoundedAndDropsInsteadOfBlocking() throws Exception {
        DiscordWebhook webhook = new DiscordWebhook(Logger.getAnonymousLogger());
        webhook.configure(settings(true, true, false, 0, true));
        for (int i = 0; i < DiscordWebhook.ALERT_BUFFER + 3; i++) {
            webhook.alert("evidence " + i);
        }
        BlockingQueue<?> alerts = (BlockingQueue<?>) field(webhook, "alertLines");
        assertEquals(DiscordWebhook.ALERT_BUFFER, alerts.size());
        assertEquals(3, ((AtomicInteger) field(webhook, "droppedAlerts")).get());
        assertEquals("evidence 0", alerts.peek());
        for (int i = 0; i < DiscordWebhook.EMBED_BUFFER; i++) {
            assertTrue(webhook.test("test"));
        }
        assertFalse(webhook.test("queue full"));
        assertEquals(DiscordWebhook.EMBED_BUFFER, ((BlockingQueue<?>) field(webhook, "embeds")).size());
    }

    @Test
    void banEmbedsRespectTheSwitchAndTheSameQueueBound() throws Exception {
        DiscordWebhook webhook = new DiscordWebhook(Logger.getAnonymousLogger());
        webhook.configure(settings(true, true, true, 0, false));
        webhook.embed("test", "disabled", 0);
        BlockingQueue<?> embeds = (BlockingQueue<?>) field(webhook, "embeds");
        assertTrue(embeds.isEmpty());
        webhook.configure(settings(true, true, true, 0, true));
        for (int i = 0; i < DiscordWebhook.EMBED_BUFFER + 1; i++) {
            webhook.embed("test", "queued", 0);
        }
        assertEquals(DiscordWebhook.EMBED_BUFFER, embeds.size());
        assertEquals(1, ((AtomicInteger) field(webhook, "droppedEmbeds")).get());
    }

}
