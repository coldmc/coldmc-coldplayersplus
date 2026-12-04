package me.bill.fakePlayerPlugin.coldmc;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;

import me.bill.fakePlayerPlugin.FakePlayerPlugin;
import me.bill.fakePlayerPlugin.fakeplayer.FakePlayer;

/**
 * Keeps bots out of heavy per-player plugins that do work no bot can ever see (ColdMC, 2026-12-04):
 * <ul>
 *   <li><b>BetterHud</b>: removes the bot's {@code HudPlayer}, disables its HUD and cancels its
 *       ticker so BetterHud stops rendering bossbars/HUDs and evaluating PAPI scripts for bots.</li>
 *   <li><b>Typewriter</b>: tears down the bot's {@code PlayerSession} and removes it from
 *       {@code AudienceManager} roots so Typewriter stops running session tickers, quest objectives
 *       and path-trail streams for bots.</li>
 * </ul>
 * Switch: {@code body.skip-heavy-plugins} in {@code config.yml} (default {@code true}).
 */
public final class BotPluginGuard implements Listener {
    private final FakePlayerPlugin plugin;
    private final Map<UUID, Player> betterHudDone = new ConcurrentHashMap<>();
    private final Map<UUID, Player> typewriterDone = new ConcurrentHashMap<>();

    // BetterHud cached handles
    private Plugin betterHud;
    private Object bhPlayerMgr;
    private Method bhRemoveHudPlayer, bhSetHudEnabled, bhCancelTick;
    private boolean bhGaveUp;

    // Typewriter cached handles
    private Plugin typewriter;
    private Object twSessionMgr, twAudienceMgr;
    private Method twGetSession, twOnPlayerQuit, twRemoveRoots;
    private boolean twGaveUp;

    public BotPluginGuard(FakePlayerPlugin plugin) { this.plugin = plugin; }

    public void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::sweep, 40L, 20L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        if (!enabled()) return;
        Player p = e.getPlayer();
        // Wait a few ticks so BetterHud/Typewriter finish their join listeners, then strip the bot out.
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!p.isOnline() || plugin.getFakePlayerManager() == null) return;
            if (plugin.getFakePlayerManager().getByUuid(p.getUniqueId()) == null) return;
            stripBot(p);
        }, 5L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        betterHudDone.remove(id);
        typewriterDone.remove(id);
    }

    private boolean enabled() {
        return plugin.getConfig().getBoolean("body.skip-heavy-plugins", true);
    }

    private void sweep() {
        if (!enabled() || plugin.getFakePlayerManager() == null) return;
        var bots = plugin.getFakePlayerManager().getActivePlayers();
        if (bots.isEmpty()) return;
        for (FakePlayer fp : bots) {
            Player p = fp.getPlayer();
            if (p != null && p.isOnline()) stripBot(p);
        }
    }

    private void stripBot(Player bot) {
        stripBetterHud(bot);
        stripTypewriter(bot);
    }

    // ------------------------------------------------------------------ BetterHud

    private void stripBetterHud(Player bot) {
        Plugin p = Bukkit.getPluginManager().getPlugin("BetterHud");
        if (p == null || !p.isEnabled()) { betterHud = null; bhPlayerMgr = null; betterHudDone.clear(); return; }
        if (p != betterHud) { betterHud = p; bhPlayerMgr = null; bhGaveUp = false; betterHudDone.clear(); }
        UUID id = bot.getUniqueId();
        if (betterHudDone.get(id) == bot) return;
        if (bhPlayerMgr == null && (bhGaveUp || !initBetterHud(p))) return;
        try {
            Object hp = bhRemoveHudPlayer.invoke(bhPlayerMgr, id);
            if (hp != null) {
                bhSetHudEnabled.invoke(hp, false);
                bhCancelTick.invoke(hp);
                betterHudDone.put(id, bot);
            }
        } catch (Throwable t) {
            bhGaveUp = true;
            bhPlayerMgr = null;
            plugin.getLogger().warning("Bot BetterHud guard is OFF: " + t);
        }
    }

    private boolean initBetterHud(Plugin p) {
        try {
            ClassLoader cl = p.getClass().getClassLoader();
            Class<?> pmCls = Class.forName("kr.toxicity.hud.manager.PlayerManagerImpl", true, cl);
            Field inst = pmCls.getField("INSTANCE");
            Object mgr = inst.get(null);
            Class<?> hpCls = Class.forName("kr.toxicity.hud.api.player.HudPlayer", true, cl);
            bhRemoveHudPlayer = pmCls.getMethod("removeHudPlayer", UUID.class);
            bhSetHudEnabled = hpCls.getMethod("setHudEnabled", boolean.class);
            bhCancelTick = hpCls.getMethod("cancelTick");
            bhPlayerMgr = mgr;
            plugin.getLogger().info("Bots are kept out of BetterHud rendering and PAPI ticks.");
            return true;
        } catch (Throwable t) {
            bhGaveUp = true;
            plugin.getLogger().warning("Bot BetterHud guard is OFF: " + t);
            return false;
        }
    }

    // ------------------------------------------------------------------ Typewriter

    private void stripTypewriter(Player bot) {
        Plugin p = Bukkit.getPluginManager().getPlugin("Typewriter");
        if (p == null || !p.isEnabled()) { typewriter = null; twSessionMgr = null; twAudienceMgr = null; typewriterDone.clear(); return; }
        if (p != typewriter) { typewriter = p; twSessionMgr = null; twAudienceMgr = null; twGaveUp = false; typewriterDone.clear(); }
        UUID id = bot.getUniqueId();
        if (typewriterDone.get(id) == bot) return;
        if (twSessionMgr == null && twAudienceMgr == null && (twGaveUp || !initTypewriter(p))) return;
        try {
            boolean stripped = false;
            if (twSessionMgr != null) {
                Object session = twGetSession.invoke(twSessionMgr, bot);
                if (session != null) {
                    PlayerQuitEvent fakeQuit = new PlayerQuitEvent(bot, (net.kyori.adventure.text.Component) null, PlayerQuitEvent.QuitReason.DISCONNECTED);
                    twOnPlayerQuit.invoke(twSessionMgr, fakeQuit);
                    stripped = true;
                }
            }
            if (twAudienceMgr != null) {
                twRemoveRoots.invoke(twAudienceMgr, bot);
                stripped = true;
            }
            if (stripped) typewriterDone.put(id, bot);
        } catch (Throwable t) {
            twGaveUp = true;
            twSessionMgr = null;
            twAudienceMgr = null;
            plugin.getLogger().warning("Bot Typewriter guard is OFF: " + t);
        }
    }

    private boolean initTypewriter(Plugin p) {
        try {
            Object foundSession = null, foundAudience = null;
            for (RegisteredListener rl : PlayerJoinEvent.getHandlerList().getRegisteredListeners()) {
                if (rl.getPlugin() != p) continue;
                Listener l = rl.getListener();
                String cn = l.getClass().getName();
                if (cn.equals("com.typewritermc.engine.paper.interaction.PlayerSessionManager")) foundSession = l;
                else if (cn.equals("com.typewritermc.engine.paper.entry.AudienceManager")) foundAudience = l;
            }
            if (foundSession != null) {
                twGetSession = foundSession.getClass().getMethod("getSession", Player.class);
                twOnPlayerQuit = foundSession.getClass().getMethod("onPlayerQuit", PlayerQuitEvent.class);
                twSessionMgr = foundSession;
            }
            if (foundAudience != null) {
                twRemoveRoots = foundAudience.getClass().getMethod("removePlayerForRoots", Player.class);
                twAudienceMgr = foundAudience;
            }
            if (twSessionMgr == null && twAudienceMgr == null) {
                twGaveUp = true;
                plugin.getLogger().warning("Bot Typewriter guard is OFF: session/audience listeners not found.");
                return false;
            }
            plugin.getLogger().info("Bots are kept out of Typewriter sessions and audience displays.");
            return true;
        } catch (Throwable t) {
            twGaveUp = true;
            plugin.getLogger().warning("Bot Typewriter guard is OFF: " + t);
            return false;
        }
    }
}
