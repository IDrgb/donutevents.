package dn;

import com.mojang.brigadier.arguments.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import java.util.*;
import java.util.regex.*;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.*;

public class Events implements ClientModInitializer {
    enum Mode { NONE, RACE, GUESS, SCRAMBLE, AUCTION }
    Mode mode = Mode.NONE;
    final Random rng = new Random();
    final Map<String, Integer> racers = new LinkedHashMap<>();
    final String[] words = {"diamond", "netherite", "elytra", "beacon", "shulker", "totem", "villager", "spawner"};
    String title = "", answer = "", leader = "", result = "";
    long end, bid, minRaise, startBid, lastStep;

    // Matches "Name: msg", "Rank Name: msg" or "Name » msg". Edit if the server's format differs.
    static final Pattern CHAT = Pattern.compile("^(?:\\S+ )?(\\.?\\w{3,16})\\s*(?::|»)\\s*(.+)$");

    boolean openMenu;

    class Menu extends Screen {
        Menu() { super(Component.literal("Donut Events")); }

        @Override
        protected void init() {
            String[][] buttons = {{"Donut Race", "gw race 30"}, {"Guess 1-100", "gw guess"},
                {"Unscramble", "gw scramble"}, {"Auction held item (10k, +1k)", "auc 120 10k 1k"}, {"Stop", "gw stop"}};
            int y = height / 2 - 60;
            for (String[] b : buttons) {
                addRenderableWidget(Button.builder(Component.literal(b[0]), pressed -> {
                    onClose();
                    Minecraft.getInstance().getConnection().sendCommand(b[1]);
                }).bounds(width / 2 - 100, y, 200, 20).build());
                y += 24;
            }
        }
    }

    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (openMenu) { openMenu = false; client.gui.setScreen(new Menu()); }
        });
        ClientReceiveMessageEvents.CHAT.register((msg, signed, sender, params, time) -> {
            if (sender != null) handle(sender.name(), signed != null ? signed.signedContent() : msg.getString());
        });
        ClientReceiveMessageEvents.GAME.register((msg, overlay) -> {
            Matcher m = CHAT.matcher(msg.getString());
            var net = Minecraft.getInstance().getConnection();
            if (!overlay && m.find() && net != null && net.getPlayerInfo(m.group(1)) != null)
                handle(m.group(1), m.group(2));
        });
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("donutevents", "hud"), (g, tick) -> draw(g));

        ClientCommandRegistrationCallback.EVENT.register((d, access) -> {
            d.register(literal("gw")
                .then(literal("menu").executes(c -> { openMenu = true; return 1; }))
                .then(literal("race").then(argument("seconds", IntegerArgumentType.integer(10, 600)).executes(c -> {
                    start(Mode.RACE, "DONUT RACE", IntegerArgumentType.getInteger(c, "seconds"));
                    return copy("Free giveaway race! Type 'join' in chat to enter.");
                })))
                .then(literal("guess").executes(c -> {
                    start(Mode.GUESS, "GUESS 1-100", 120);
                    answer = String.valueOf(1 + rng.nextInt(100));
                    return copy("Free giveaway! First to guess my number (1-100) wins.");
                }))
                .then(literal("scramble").executes(c -> {
                    answer = words[rng.nextInt(words.length)];
                    List<String> l = new ArrayList<>(List.of(answer.split("")));
                    do Collections.shuffle(l); while (String.join("", l).equals(answer));
                    start(Mode.SCRAMBLE, "UNSCRAMBLE: " + String.join("", l).toUpperCase(), 90);
                    return copy("Free giveaway! Unscramble this: " + String.join("", l));
                }))
                .then(literal("stop").executes(c -> { mode = Mode.NONE; result = ""; title = ""; return 1; })));

            d.register(literal("auc").then(argument("seconds", IntegerArgumentType.integer(10, 900))
                .then(argument("start", StringArgumentType.word())
                .then(argument("raise", StringArgumentType.word()).executes(c -> {
                    var p = c.getSource().getPlayer();
                    if (p.getMainHandItem().isEmpty()) return say("Hold the item you're auctioning.");
                    long s = money(StringArgumentType.getString(c, "start"));
                    long r = money(StringArgumentType.getString(c, "raise"));
                    if (s <= 0 || r <= 0) return say("Use amounts like 500, 10k, 2.5m, 1b.");
                    String item = p.getMainHandItem().getCount() + "x " + p.getMainHandItem().getHoverName().getString();
                    start(Mode.AUCTION, "AUCTION: " + item, IntegerArgumentType.getInteger(c, "seconds"));
                    startBid = s; minRaise = r;
                    return copy("Auction: " + item + ". Type 'bid <amount>'. Start " + fmt(s) + ", raise " + fmt(r) + ". Only the winner pays.");
                })))));
        });
    }

    void start(Mode m, String t, int secs) {
        mode = m; title = t; result = ""; leader = ""; bid = 0; racers.clear();
        end = System.currentTimeMillis() + secs * 1000L;
    }

    void handle(String who, String text) {
        var me = Minecraft.getInstance().player;
        if (me == null || who.equals(me.getName().getString()) || System.currentTimeMillis() >= end) return;
        String s = text.trim().toLowerCase();
        if (mode == Mode.RACE && s.equals("join") && racers.size() < 8) racers.putIfAbsent(who, 0);
        if ((mode == Mode.GUESS || mode == Mode.SCRAMBLE) && s.equals(answer)) finish(who + " WINS!");
        if (mode == Mode.AUCTION && s.startsWith("bid ")) {
            long v = money(s.substring(4));
            if (v >= (leader.isEmpty() ? startBid : bid + minRaise)) {
                bid = v; leader = who;
                // anti-snipe: late bids extend the timer
                end = Math.max(end, System.currentTimeMillis() + 10_000);
            }
        }
    }

    void finish(String r) { result = r; mode = Mode.NONE; say(r); }

    void draw(GuiGraphicsExtractor g) {
        var mc = Minecraft.getInstance();
        if (title.isEmpty()) return;
        long now = System.currentTimeMillis();
        boolean over = now >= end;
        if (mode == Mode.RACE && over && now - lastStep > 120) {
            lastStep = now;
            for (var e : racers.entrySet()) e.setValue(e.getValue() + rng.nextInt(5));
            var top = racers.entrySet().stream().max(Map.Entry.comparingByValue());
            if (top.isEmpty()) finish("Nobody joined.");
            else if (top.get().getValue() >= 100) finish(top.get().getKey() + " WINS!");
        } else if (mode == Mode.AUCTION && over) {
            finish(leader.isEmpty() ? "No bids." : "SOLD to " + leader + " for " + fmt(bid));
        } else if ((mode == Mode.GUESS || mode == Mode.SCRAMBLE) && over) finish("Time's up! It was " + answer);

        int w = 220, x = g.guiWidth() - w - 8, y = 34, h = 46 + racers.size() * 12;
        int glow = java.awt.Color.HSBtoRGB((now % 4000) / 4000f, 0.6f, 1f);
        g.fill(x - 2, y - 2, x + w + 2, y + h + 2, glow);
        g.fill(x, y, x + w, y + h, 0xF0141019);
        g.text(mc.font, mc.font.plainSubstrByWidth(title, w - 12), x + 6, y + 6, 0xFFFF8AD8);
        String line = !result.isEmpty() ? result
            : mode == Mode.AUCTION ? (leader.isEmpty() ? "Start: " + fmt(startBid) : leader + "  " + fmt(bid))
            : mode == Mode.RACE ? (over ? "GO!" : "Type 'join'  (" + racers.size() + "/8)")
            : "Answer in chat!";
        g.text(mc.font, line, x + 6, y + 20, 0xFFFFE27A);
        if (mode != Mode.NONE) g.text(mc.font, Math.max(0, (end - now + 999) / 1000) + "s", x + 6, y + 33, 0xFFFFFFFF);
        int row = y + 46;
        for (var e : racers.entrySet()) {
            g.text(mc.font, mc.font.plainSubstrByWidth(e.getKey(), 70), x + 6, row, 0xFFFFFFFF);
            int px = x + 80 + Math.min(100, e.getValue()) * 125 / 100;
            g.fill(x + 80, row + 3, px, row + 5, glow);
            g.fill(px, row, px + 8, row + 8, 0xFFF2A65A);
            g.fill(px + 3, row + 3, px + 5, row + 5, 0xFF141019);
            row += 12;
        }
    }

    static long money(String s) {
        Matcher m = Pattern.compile("^(\\d{1,9}(?:\\.\\d{1,3})?)([kmb]?)$").matcher(s.trim().toLowerCase());
        if (!m.find()) return -1;
        long mult = switch (m.group(2)) { case "k" -> 1_000L; case "m" -> 1_000_000L; case "b" -> 1_000_000_000L; default -> 1L; };
        return Math.round(Double.parseDouble(m.group(1)) * mult);
    }
    static String fmt(long v) {
        if (v >= 1_000_000_000L) return "$" + v / 1e9 + "B";
        if (v >= 1_000_000L) return "$" + v / 1e6 + "M";
        if (v >= 1_000L) return "$" + v / 1e3 + "K";
        return "$" + v;
    }
    static int say(String s) {
        var p = Minecraft.getInstance().player;
        if (p != null) p.sendSystemMessage(Component.literal("§d[Events] §f" + s));
        return 1;
    }
    static int copy(String s) {
        Minecraft.getInstance().keyboardHandler.setClipboard(s);
        return say("Announcement copied. Paste it in chat.");
    }
}
