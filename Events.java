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
import net.minecraft.client.input.KeyEvent;
import net.fabricmc.loader.api.FabricLoader;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.objects.PlayerSprite;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.resources.Identifier;
import java.util.*;
import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.SSLSocketFactory;
import java.util.regex.*;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.*;

public class Events implements ClientModInitializer {
    enum Mode { NONE, RACE, GUESS, SCRAMBLE, AUCTION, BRIDGE, LAST, SWEEPER, TUMBLE, HILL, WARDEN, CREEPER, LAVA }
    Mode mode = Mode.NONE;
    final Random rng = new Random();
    final Map<String, Integer> racers = new LinkedHashMap<>();
    final String[] words = {"diamond", "netherite", "elytra", "beacon", "shulker", "totem", "villager", "spawner"};
    String title = "", answer = "", leader = "", result = "";
    long end, bid, minRaise, startBid, lastStep;

    // Matches "Name: msg", "Rank Name: msg" or "Name » msg". Edit if the server's format differs.
    static final Pattern CHAT = Pattern.compile("^(?:\\S+ )?(\\.?\\w{3,16})\\s*(?::|»)\\s*(.+)$");

    boolean openMenu, bridge;
    final boolean[] safeLeft = new boolean[5];
    int jumper, pos, shown; // who is jumping, panes crossed, panes revealed

    static final String[] TABS = {"All", "Elim", "Race", "Brain", "Other"};
    // label, command, tab, preview text
    static final String[][] GAMES = {
        {"Warden Escape", "gw warden", "Elim", "Loud players get boomed"}, {"Creeper Panic", "gw creeper", "Elim", "Creeper blows you out"},
        {"Lava Floor", "gw lava", "Elim", "Don't fall in the lava"}, {"Sweeper", "gw sweeper", "Elim", "Jump the spinning bar"},
        {"Last Standing", "gw last", "Elim", "Survive every round"}, {"Glass Bridge", "gw bridge", "Elim", "Pick the safe pane"},
        {"Donut Race", "gw race 60", "Race", "First to the end"}, {"Tumble Run", "gw tumble", "Race", "Dodge the hammers"},
        {"King of Hill", "gw hill", "Race", "Hold the hill to win"}, {"Quick Maths", "gw math", "Brain", "Solve it first"},
        {"Type Race", "gw type", "Brain", "Type the code first"}, {"Trivia", "gw trivia", "Brain", "Minecraft questions"},
        {"Guess 1-100", "gw guess", "Brain", "Guess the number"}, {"Unscramble", "gw scramble", "Brain", "Fix the word"},
        {"Auction (10k)", "auc 120 10k 1k", "Other", "Auction your held item"}, {"Stop", "gw stop", "Other", "Cancel the game"}};
    String tab = "All", winner = "";
    long winnerUntil;
    int menuKey = InputConstants.KEY_M;
    boolean keyWasDown;

    static java.nio.file.Path keyFile() { return FabricLoader.getInstance().getConfigDir().resolve("donutevents.key"); }

    static String keyName(int key) { return InputConstants.Type.KEYSYM.getOrCreate(key).getDisplayName().getString(); }

    class Menu extends Screen {
        final Map<Button, String[]> shown = new LinkedHashMap<>();
        boolean picking;
        Menu() { super(Component.literal("Donut Events")); }

        @Override
        public boolean keyPressed(KeyEvent event) {
            if (!picking) return super.keyPressed(event);
            picking = false;
            if (!event.isEscape()) {
                menuKey = event.key();
                keyWasDown = true;
                try { java.nio.file.Files.writeString(keyFile(), String.valueOf(menuKey)); } catch (IOException ignored) {}
            }
            rebuildWidgets();
            return true;
        }

        @Override
        protected void init() {
            shown.clear();
            int x = width / 2 - 190, y = height / 2 - 120;
            for (int t = 0; t < TABS.length; t++) {
                String name = TABS[t];
                addRenderableWidget(Button.builder(Component.literal((name.equals(tab) ? "§e§l" : "§7") + name), b -> {
                    tab = name;
                    rebuildWidgets();
                }).bounds(x + 8 + t * 74, y + 30, 68, 18).build());
            }
            addRenderableWidget(Button.builder(Component.literal(picking ? "§ePress a key" : "⚙ Key: " + keyName(menuKey)), b -> {
                picking = true;
                b.setMessage(Component.literal("§ePress a key"));
            }).bounds(x + 286, y + 3, 90, 18).build());
            int i = 0;
            for (String[] game : GAMES) {
                if (!tab.equals("All") && !tab.equals(game[2])) continue;
                String colour = game[2].equals("Elim") ? "§c" : game[2].equals("Race") ? "§a" : game[2].equals("Brain") ? "§b" : "§6";
                Button button = addRenderableWidget(Button.builder(Component.literal(colour + "◆ §f" + game[0]), b -> {
                    onClose();
                    Minecraft.getInstance().getConnection().sendCommand(game[1]);
                }).bounds(x + 8 + i % 2 * 116, y + 56 + i / 2 * 22, 112, 20).build());
                shown.put(button, game);
                i++;
            }
        }

        @Override
        public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
            var mc = Minecraft.getInstance();
            int x = width / 2 - 190, y = height / 2 - 120;
            long now = System.currentTimeMillis();
            int glow = java.awt.Color.HSBtoRGB((now % 4000) / 4000f, 0.6f, 1f);
            g.fill(x - 2, y - 2, x + 382, y + 242, glow);
            g.fill(x, y, x + 380, y + 240, 0xF5141019);
            g.fill(x, y, x + 380, y + 24, 0xFF3A1F4D);
            g.text(mc.font, "★ DONUT EVENTS ★", x + 110, y + 8, glow);
            g.fill(x + 244, y + 56, x + 372, y + 230, 0xFF231B2E);
            super.extractRenderState(g, mouseX, mouseY, delta);
            String[] game = null;
            for (var e : shown.entrySet()) if (e.getKey().isHovered()) game = e.getValue();
            if (game == null) { g.text(mc.font, "Hover a game", x + 272, y + 138, 0xFF9A8FAA); return; }
            g.text(mc.font, game[0], x + 250, y + 62, 0xFFFF8AD8);
            preview(g, game, x + 248, y + 78, now);
            g.text(mc.font, mc.font.plainSubstrByWidth(game[3], 122), x + 250, y + 216, 0xFFFFE27A);
        }

        // A 120x130 animated sketch of the game, starring you
        void preview(GuiGraphicsExtractor g, String[] game, int x, int y, long now) {
            var mc = Minecraft.getInstance();
            String me = mc.player.getName().getString();
            String cmd = game[1].split(" ")[1];
            int t = (int) (now % 2000), hop = (int) (Math.abs(Math.sin(now / 200.0)) * 8);
            int cx = x + 60, cy = y + 65;
            if (cmd.equals("warden") || cmd.equals("creeper")) {
                face(g, cx, y + 40, cmd.equals("warden"), now);
                body(g, me, cx - 4 + (t > 1400 ? (t - 1400) / 12 : 0), y + 95 - (t > 1400 ? (t - 1400) / 10 : 0), true);
            } else if (cmd.equals("lava")) {
                g.fill(x, y + 90, x + 120, y + 120, 0xFFE8621A);
                g.fill(cx - 14, cy + 10, cx + 14, cy + 16, 0xFF777777);
                body(g, me, cx - 4, cy - 6 - hop, true);
            } else if (cmd.equals("sweeper")) {
                double a = t / 2000.0 * Math.PI * 2;
                for (int r = -45; r <= 45; r += 3) {
                    int bx = cx + (int) (Math.cos(a) * r), by = cy + (int) (Math.sin(a) * r);
                    g.fill(bx - 2, by - 2, bx + 2, by + 2, 0xFFFF4D9A);
                }
                body(g, me, cx + 30, cy - 8 - (Math.abs(Math.sin(a)) < 0.4 ? 12 : 0), false);
            } else if (cmd.equals("bridge")) {
                for (int i = 0; i < 4; i++) {
                    g.fill(x + 8 + i * 28, cy, x + 30 + i * 28, cy + 10, 0xFF7FD8FF);
                    g.fill(x + 8 + i * 28, cy + 24, x + 30 + i * 28, cy + 34, 0xFF7FD8FF);
                }
                body(g, me, x + 15 + t / 500 * 28, cy - 16 - hop, true);
            } else if (cmd.equals("race") || cmd.equals("tumble")) {
                g.fill(x + 110, y + 20, x + 114, y + 100, 0xFF4CE06A);
                body(g, me, x + 4 + t / 20, cy - hop / 2, true);
                if (cmd.equals("tumble")) g.fill(cx, cy - 30 + hop * 3, cx + 8, cy - 14 + hop * 3, 0xFFFF4D9A);
            } else if (cmd.equals("hill")) {
                for (int i = 0; i < 3; i++) g.fill(cx - 50 + i * 16, cy + 30 - i * 14, cx + 50 - i * 16, cy + 44 - i * 14, 0xFF7A3FD0);
                g.text(mc.font, "♛", cx - 3, cy - 30 - hop, 0xFFFFE27A);
                body(g, me, cx - 4, cy - 18 - hop, true);
            } else {
                String big = cmd.equals("math") ? "17 x 4 = ?" : cmd.equals("type") ? "qzkvbnm" : cmd.equals("trivia") ? "? ? ?"
                    : cmd.equals("guess") ? String.valueOf(1 + now / 100 % 100) : cmd.equals("scramble") ? "MONDIAD"
                    : cmd.equals("10k") || cmd.equals("120") ? "SOLD!" : cmd.equals("last") ? "3... 2... 1" : "STOP";
                g.text(mc.font, big, cx - mc.font.width(big) / 2, cy - 20, 0xFFFFFFFF);
                body(g, me, cx - 4, cy + 10 - hop, true);
            }
        }
    }

    @Override
    public void onInitializeClient() {
        try { menuKey = Integer.parseInt(java.nio.file.Files.readString(keyFile()).trim()); }
        catch (IOException | NumberFormatException ignored) {} // first run: keep M
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            boolean down = InputConstants.isKeyDown(client.getWindow(), menuKey);
            if (down && !keyWasDown && client.player != null && client.gui.screen() == null) openMenu = true;
            keyWasDown = down;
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
                .then(literal("bridge").executes(c -> {
                    start(Mode.BRIDGE, "GLASS BRIDGE", 60);
                    bridge = true; jumper = 0; pos = 0; shown = 0;
                    for (int i = 0; i < safeLeft.length; i++) safeLeft[i] = rng.nextBoolean();
                    return copy("Free giveaway Glass Bridge! Type 'join' in chat to enter.");
                }))
                .then(literal("twitch")
                    .then(literal("off").executes(c -> { disconnect(); return say("Twitch chat off."); }))
                    .then(argument("channel", StringArgumentType.word()).executes(c -> connect(StringArgumentType.getString(c, "channel")))))
                .then(literal("warden").executes(c -> party(Mode.WARDEN, "WARDEN ESCAPE")))
                .then(literal("creeper").executes(c -> party(Mode.CREEPER, "CREEPER PANIC")))
                .then(literal("lava").executes(c -> party(Mode.LAVA, "LAVA FLOOR")))
                .then(literal("sweeper").executes(c -> party(Mode.SWEEPER, "SWEEPER")))
                .then(literal("tumble").executes(c -> party(Mode.TUMBLE, "TUMBLE RUN")))
                .then(literal("hill").executes(c -> party(Mode.HILL, "KING OF THE HILL")))
                .then(literal("last").executes(c -> {
                    start(Mode.LAST, "LAST DONUT STANDING", 60);
                    return copy("Free giveaway! Type 'join' in chat. Last one standing wins.");
                }))
                .then(literal("math").executes(c -> {
                    int a = 11 + rng.nextInt(39), b = 3 + rng.nextInt(7), x = 1 + rng.nextInt(50);
                    String q = a + " x " + b + " + " + x;
                    answer = String.valueOf(a * b + x);
                    start(Mode.SCRAMBLE, "QUICK MATHS: " + q, 60);
                    return copy("Free giveaway! First to solve " + q + " wins.");
                }))
                .then(literal("type").executes(c -> {
                    StringBuilder code = new StringBuilder();
                    for (int i = 0; i < 7; i++) code.append((char) ('a' + rng.nextInt(26)));
                    answer = code.toString();
                    start(Mode.SCRAMBLE, "TYPE RACE: " + answer, 60);
                    return copy("Free giveaway! First to type " + answer + " wins.");
                }))
                .then(literal("trivia").executes(c -> {
                    String[][] quiz = {{"Which mob drops blaze rods?", "blaze"}, {"Which dimension has elytra?", "end"},
                        {"What do pandas eat?", "bamboo"}, {"What do you milk for milk?", "cow"},
                        {"What ore gives netherite?", "ancient debris"}, {"What boss drops a nether star?", "wither"}};
                    String[] q = quiz[rng.nextInt(quiz.length)];
                    answer = q[1];
                    start(Mode.SCRAMBLE, q[0], 60);
                    return copy("Free giveaway trivia! " + q[0]);
                }))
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

    int party(Mode m, String name) {
        start(m, name, 60);
        return copy("Free giveaway " + name + "! Type 'join' in chat to enter.");
    }

    boolean knockout() { return mode == Mode.WARDEN || mode == Mode.CREEPER || mode == Mode.LAVA; }
    final Map<String, Long> flying = new HashMap<>(); // knocked out name -> when

    // One round of the luck games, run after joining closes
    void round() {
        var names = new ArrayList<>(racers.keySet());
        if (names.isEmpty()) finish("Nobody joined.");
        else if (knockout()) {
            if (names.size() == 1) { finish(names.get(0) + " WINS!"); return; }
            String out = names.get(rng.nextInt(names.size()));
            racers.remove(out);
            flying.put(out, System.currentTimeMillis());
            say(out + (mode == Mode.WARDEN ? " was too loud and got sonic boomed!"
                : mode == Mode.CREEPER ? " got blown up!" : " fell in the lava!"));
        }
        else if (mode == Mode.SWEEPER) {
            if (names.size() == 1) { finish(names.get(0) + " WINS!"); return; }
            var hit = new ArrayList<String>();
            for (String n : names) if (rng.nextInt(4) == 0) hit.add(n);
            if (hit.size() == names.size()) return; // everyone jumped late: replay the sweep
            for (String n : hit) { racers.remove(n); say(n + " got swept!"); }
        } else if (mode == Mode.TUMBLE) {
            for (String n : names) {
                if (racers.get(n) > 0 && rng.nextInt(20) == 0) { racers.put(n, 0); say(n + " got knocked off!"); }
                else racers.merge(n, 3 + rng.nextInt(8), Integer::sum);
                if (racers.get(n) >= 100) { finish(n + " WINS!"); return; }
            }
        } else {
            if (leader.isEmpty() || rng.nextInt(3) == 0) leader = names.get(rng.nextInt(names.size()));
            if (racers.merge(leader, 10, Integer::sum) >= 100) finish(leader + " is KING!");
        }
    }

    void start(Mode m, String t, int secs) {
        mode = m; title = t; bridge = false; result = ""; leader = ""; bid = 0; racers.clear(); entered.clear(); flying.clear();
        end = System.currentTimeMillis() + secs * 1000L;
    }

    void handle(String who, String text) {
        var me = Minecraft.getInstance().player;
        if (me == null || who.equals(me.getName().getString()) || System.currentTimeMillis() >= end) return;
        String s = text.trim().toLowerCase();
        if ((mode == Mode.RACE || mode == Mode.BRIDGE || mode == Mode.LAST || mode == Mode.SWEEPER || mode == Mode.TUMBLE || mode == Mode.HILL || knockout()) && s.equals("join")) enter(who);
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

    void finish(String r) {
        result = r; mode = Mode.NONE; say(r);
        Matcher m = Pattern.compile("^(\\S+) (WINS!|is KING!)").matcher(r);
        if (m.find()) {
            winner = m.group(1);
            winnerUntil = System.currentTimeMillis() + 10_000;
            Minecraft.getInstance().keyboardHandler.setClipboard("/pay " + m.group(1) + " ");
            winnerButtons(m.group(1));
        }
    }

    static MutableComponent face(String ign) {
        return Component.object(new PlayerSprite(ResolvableProfile.createUnresolved(ign), true));
    }

    // A small full-body player drawn from their real skin, 8 wide and 16 tall
    static void body(GuiGraphicsExtractor g, String ign, int x, int y, boolean moving) {
        var skin = Minecraft.getInstance().playerSkinRenderCache()
            .getOrDefault(ResolvableProfile.createUnresolved(ign)).playerSkin().body().texturePath();
        int step = moving && System.currentTimeMillis() / 150 % 2 == 0 ? 1 : 0;
        part(g, skin, x + 2, y, 8, 8, 4, 4);                  // head
        part(g, skin, x + 2, y, 40, 8, 4, 4);                 // hat
        part(g, skin, x + 2, y + 4, 20, 20, 4, 6);            // body
        part(g, skin, x, y + 4 + step, 44, 20, 2, 6);         // right arm
        part(g, skin, x + 6, y + 5 - step, 36, 52, 2, 6);     // left arm
        part(g, skin, x + 2, y + 10 - step, 4, 20, 2, 6);     // right leg
        part(g, skin, x + 4, y + 9 + step, 20, 52, 2, 6);     // left leg
    }

    static void part(GuiGraphicsExtractor g, Identifier skin, int x, int y, int u, int v, int w, int h) {
        g.blit(RenderPipelines.GUI_TEXTURED, skin, x, y, u, v, w, h, w * 2, h * 2, 64, 64);
    }

    // Blocky warden or creeper made from squares
    static void face(GuiGraphicsExtractor g, int cx, int cy, boolean warden, long now) {
        g.fill(cx - 16, cy - 16, cx + 16, cy + 16, warden ? 0xFF10505C : 0xFF2F6B25);
        int eye = warden ? 0xFF10505C : 0xFF000000;
        g.fill(cx - 10, cy - 8, cx - 3, cy - 1, eye);
        g.fill(cx + 3, cy - 8, cx + 10, cy - 1, eye);
        g.fill(cx - 4, cy - 1, cx + 4, cy + 10, 0xFF000000);
        if (!warden) return;
        g.fill(cx - 24, cy - 24, cx - 16, cy - 8, 0xFF39D6E0); // horns
        g.fill(cx + 16, cy - 24, cx + 24, cy - 8, 0xFF39D6E0);
        int r = (int) (now % 1500 / 40); // pulsing heart
        g.fill(cx - 2 - r / 12, cy + 12, cx + 2 + r / 12, cy + 16, 0xFF39D6E0);
    }

    // Clickable chat buttons: open chat (T) and click. You still type the amount yourself.
    void winnerButtons(String ign) {
        var p = Minecraft.getInstance().player;
        if (p == null) return;
        p.sendSystemMessage(Component.literal("§d[Events] §fWinner: ").append(head(ign))
            .append(Component.literal("  §a§l[PAY]").withStyle(st -> st.withClickEvent(new ClickEvent.SuggestCommand("/pay " + ign + " "))))
            .append(Component.literal("  §b§l[ORDERS]").withStyle(st -> st.withClickEvent(new ClickEvent.RunCommand("/order " + ign)))));
    }

    void arena(GuiGraphicsExtractor g, int x, int y, long now) {
        var mc = Minecraft.getInstance();
        var names = new ArrayList<>(racers.keySet());
        int cx = x + 110, cy = y + 103;
        if (knockout()) {
            g.fill(x + 20, y + 50, x + 200, y + 160, mode == Mode.WARDEN ? 0xFF0B2A33 : mode == Mode.CREEPER ? 0xFF4C9A3B : 0xFFE8621A);
            if (mode != Mode.LAVA) // the mob in the middle
                face(g, cx, cy, mode == Mode.WARDEN, now);
            for (int i = 0; i < names.size(); i++) {
                int px = x + 30 + i % 6 * 30, py = y + (i < 6 ? 54 : i < 12 ? 138 : 118);
                if (mode == Mode.LAVA) g.fill(px - 4, py + 16, px + 12, py + 20, 0xFF777777);
                body(g, names.get(i), px, py, (now / 300 + i) % 3 == 0);
            }
            for (var f : flying.entrySet()) { // thrown out of the arena
                int t = (int) (now - f.getValue());
                if (t < 1200) body(g, f.getKey(), cx + t / 6, cy - t / 10, true);
            }
        } else if (mode == Mode.SWEEPER) {
            double bar = (now - lastStep) % 1500 / 1500.0 * Math.PI * 2;
            for (int dy = -52; dy <= 52; dy += 2) { // round platform
                int half = (int) Math.sqrt(52 * 52 - dy * dy);
                g.fill(cx - half, cy + dy, cx + half, cy + dy + 2, 0xFF5BC8F5);
            }
            for (int r = -50; r <= 50; r += 3) { // spinning bar
                int bx = cx + (int) (Math.cos(bar) * r), by = cy + (int) (Math.sin(bar) * r);
                g.fill(bx - 2, by - 2, bx + 3, by + 3, (r / 9 % 2 == 0) ? 0xFFFF4D9A : 0xFFFFE27A);
            }
            g.fill(cx - 5, cy - 5, cx + 5, cy + 5, 0xFF7A3FD0);
            for (int i = 0; i < names.size(); i++) {
                double a = i * Math.PI * 2 / names.size();
                double gap = Math.abs(Math.sin(bar - a)); // 0 when the bar is under the player
                int jump = gap < 0.5 ? (int) ((0.5 - gap) * 24) : 0;
                int px = cx + (int) (Math.cos(a) * 40) - 4, py = cy + (int) (Math.sin(a) * 40) - 4;
                g.fill(px + 1, py + 7, px + 7, py + 9, 0x80000000);
                body(g, names.get(i), px, py - 8 - jump, jump == 0);
            }
        } else {
            for (int i = 0; i < 4; i++) // the hill
                g.fill(cx - 90 + i * 22, cy + 34 - i * 18, cx + 90 - i * 22, cy + 52 - i * 18, i % 2 == 0 ? 0xFF7A3FD0 : 0xFFFF4D9A);
            int n = 0;
            for (String name : names) {
                if (name.equals(leader)) {
                    int hop = (int) (Math.abs(Math.sin(now / 200.0)) * 6);
                    g.text(mc.font, "♛", cx - 3, cy - 57 - hop, 0xFFFFE27A);
                    body(g, name, cx - 4, cy - 46 - hop, true);
                } else body(g, name, x + 8 + n++ * 13, cy + 46, true);
            }
            g.text(mc.font, leader + "  " + racers.getOrDefault(leader, 0) + "%", x + 6, y + 46, 0xFFFFFFFF);
        }
    }

    // Twitch: reads chat anonymously (no password), never sends messages there
    volatile Socket twitch;
    final Map<String, String> igns = new HashMap<>(); // Twitch user -> in-game name
    final Set<String> entered = new HashSet<>();
    static final Pattern IRC = Pattern.compile(":(\\w+)!\\S+ PRIVMSG #\\w+ :(.*)$");
    static final Pattern JOIN = Pattern.compile("(?i)^!join\\s+(\\.?\\w{3,16})\\b.*");

    void disconnect() {
        Socket old = twitch;
        twitch = null;
        if (old != null) try { old.close(); } catch (IOException ignored) {}
    }

    int connect(String channel) {
        disconnect();
        Thread t = new Thread(() -> {
            Socket mine = null;
            try {
                mine = SSLSocketFactory.getDefault().createSocket("irc.chat.twitch.tv", 6697);
                twitch = mine;
                var out = new PrintWriter(new OutputStreamWriter(mine.getOutputStream(), StandardCharsets.UTF_8), true);
                var in = new BufferedReader(new InputStreamReader(mine.getInputStream(), StandardCharsets.UTF_8));
                out.print("NICK justinfan" + (10000 + rng.nextInt(80000)) + "\r\nJOIN #" + channel.toLowerCase() + "\r\n");
                out.flush();
                Minecraft.getInstance().execute(() -> say("Connecting to Twitch chat: " + channel));
                String line;
                while ((line = in.readLine()) != null) {
                    if (line.startsWith("PING")) { out.print("PONG :tmi.twitch.tv\r\n"); out.flush(); continue; }
                    Matcher m = IRC.matcher(line);
                    if (m.find()) {
                        String user = m.group(1), text = m.group(2).trim();
                        Minecraft.getInstance().execute(() -> fromTwitch(user, text));
                    }
                }
            } catch (IOException ignored) {}
            if (mine != null && twitch != mine) return; // turned off on purpose
            Minecraft.getInstance().execute(() -> say("Twitch chat disconnected. Run /gw twitch again."));
        });
        t.setDaemon(true);
        t.start();
        return 1;
    }

    // A text line with the player's skin head in front of their name
    static MutableComponent head(String ign) {
        return Component.object(new PlayerSprite(ResolvableProfile.createUnresolved(ign), true))
            .append(Component.literal(" " + ign));
    }

    final Map<String, Long> joinedAt = new HashMap<>();

    // Entrants are spat out of a swirling black hole and then orbit it
    void blackHole(GuiGraphicsExtractor g, int x, int y, long now) {
        var mc = Minecraft.getInstance();
        int cx = x + 110, cy = y + 108;
        for (int i = 0; i < 90; i++) { // swirl arms
            double r = 62 - (i * 0.7 + now / 40.0) % 50, a = i * 2.4 + now / 600.0 + 40 / r;
            int px = cx + (int) (Math.cos(a) * r * 1.5), py = cy + (int) (Math.sin(a) * r * 0.8);
            g.fill(px, py, px + 2, py + 2, i % 3 == 0 ? 0xFFFFB347 : i % 3 == 1 ? 0xFFFF4D9A : 0xFF9B6BFF);
        }
        for (int r = 17; r >= 13; r--) disc(g, cx, cy, r, r > 14 ? 0xFF7A3FD0 : 0xFF000000);
        int i = 0, n = racers.size();
        String newest = null;
        for (String name : racers.keySet()) {
            long age = now - joinedAt.getOrDefault(name, 0L);
            double grow = Math.min(1, age / 900.0); // 0 = still inside the hole
            double a = i++ * Math.PI * 2 / n + now / 3000.0 + (1 - grow) * 8;
            int px = cx + (int) (Math.cos(a) * 82 * grow), py = cy + (int) (Math.sin(a) * 46 * grow);
            g.text(mc.font, face(name), px - 4, py - 4, 0xFFFFFFFF);
            if (n <= 6) g.text(mc.font, name, px - mc.font.width(name) / 2, py + 6, 0xFF8CFF9E);
            if (age < 2500) newest = name;
        }
        if (newest != null) {
            String msg = newest + " joined!";
            g.text(mc.font, msg, cx - mc.font.width(msg) / 2, y + 160, 0xFF8CFF9E);
        }
    }

    static void disc(GuiGraphicsExtractor g, int cx, int cy, int r, int colour) {
        for (int dy = -r; dy <= r; dy++) {
            int half = (int) Math.sqrt(r * r - dy * dy);
            g.fill(cx - half, cy + dy, cx + half, cy + dy + 1, colour);
        }
    }

    void enter(String ign) {
        if (racers.size() >= 16 || racers.putIfAbsent(ign, 0) != null) return;
        joinedAt.put(ign, System.currentTimeMillis());
        var p = Minecraft.getInstance().player;
        if (p != null) p.sendSystemMessage(Component.literal("§d[Events] §f").append(head(ign)).append(Component.literal(" §aentered!")));
    }

    void fromTwitch(String user, String text) {
        boolean open = System.currentTimeMillis() < end;
        Matcher m = JOIN.matcher(text);
        if (m.matches()) {
            igns.put(user, m.group(1));
            boolean joinGame = mode != Mode.NONE && mode != Mode.GUESS && mode != Mode.SCRAMBLE && mode != Mode.AUCTION;
            boolean answerGame = mode == Mode.GUESS || mode == Mode.SCRAMBLE;
            if ((joinGame || answerGame) && open && racers.size() < 16 && entered.add(user)) enter(m.group(1));
        } else if ((mode == Mode.GUESS || mode == Mode.SCRAMBLE) && igns.containsKey(user)) {
            handle(igns.get(user), text);
        }
    }

    void draw(GuiGraphicsExtractor g) {
        var mc = Minecraft.getInstance();
        long now = System.currentTimeMillis();
        if (now < winnerUntil) { // winner banner, top middle for 10 seconds
            int mid = g.guiWidth() / 2, top = g.guiHeight() / 5;
            int flash = java.awt.Color.HSBtoRGB((now % 1500) / 1500f, 0.7f, 1f);
            String text = "★ " + winner + " WINS! ★";
            int half = Math.max(70, mc.font.width(text) / 2 + 14);
            g.fill(mid - half - 3, top - 3, mid + half + 3, top + 49, flash);
            g.fill(mid - half, top, mid + half, top + 46, 0xF0141019);
            body(g, winner, mid - 4, top + 6, true);
            g.text(mc.font, text, mid - mc.font.width(text) / 2, top + 30, flash);
        }
        if (title.isEmpty()) return;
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

        if (mode == Mode.BRIDGE && over && now - lastStep > 900) {
            lastStep = now;
            var names = new ArrayList<>(racers.keySet());
            if (jumper >= names.size()) finish(names.isEmpty() ? "Nobody joined." : "Nobody made it!");
            else if (pos == safeLeft.length) finish(names.get(jumper) + " WINS!");
            else if (pos < shown || rng.nextBoolean()) { pos++; shown = Math.max(shown, pos); }
            else { shown = pos + 1; say(names.get(jumper) + " fell!"); jumper++; pos = 0; }
        }

        if (mode == Mode.LAST && over && now - lastStep > 1500) {
            lastStep = now;
            var names = new ArrayList<>(racers.keySet());
            if (names.isEmpty()) finish("Nobody joined.");
            else if (names.size() == 1) finish(names.get(0) + " WINS!");
            else {
                String out = names.get(rng.nextInt(names.size()));
                racers.remove(out);
                say(out + " is out!");
            }
        }

        boolean luck = knockout() || mode == Mode.SWEEPER || mode == Mode.TUMBLE || mode == Mode.HILL;
        if (luck && over && now - lastStep > (mode == Mode.SWEEPER || knockout() ? 1500 : mode == Mode.TUMBLE ? 350 : 700)) {
            lastStep = now;
            round();
        }

        int w = 220, x = g.guiWidth() - w - 8, y = 34, h = bridge ? 100 : 46 + racers.size() * 12;
        boolean listing = mode != Mode.NONE && mode != Mode.AUCTION
            && (!over || mode == Mode.GUESS || mode == Mode.SCRAMBLE);
        if (listing) h = 174;
        boolean scene = !listing && (mode == Mode.SWEEPER || mode == Mode.HILL || knockout());
        if (scene) h = 170;
        int gap = racers.isEmpty() ? 18 : Math.min(18, 180 / racers.size()); // squeeze big lobbies
        if (!listing && !scene && !bridge) h = 52 + racers.size() * gap;
        int glow = java.awt.Color.HSBtoRGB((now % 4000) / 4000f, 0.6f, 1f);
        g.fill(x - 2, y - 2, x + w + 2, y + h + 2, glow);
        g.fill(x, y, x + w, y + h, 0xF0141019);
        g.text(mc.font, mc.font.plainSubstrByWidth(title, w - 12), x + 6, y + 6, 0xFFFF8AD8);
        String line = !result.isEmpty() ? result
            : mode == Mode.AUCTION ? (leader.isEmpty() ? "Start: " + fmt(startBid) : leader + "  " + fmt(bid))
            : mode == Mode.RACE ? (over ? "GO!" : "Type 'join'  (" + racers.size() + "/16)")
            : mode == Mode.BRIDGE ? (!over ? "Type 'join'  (" + racers.size() + "/16)"
                : jumper < racers.size() ? "Jumping: " + new ArrayList<>(racers.keySet()).get(jumper) : "...")
            : mode == Mode.LAST ? (over ? racers.size() + " left" : "Type 'join'  (" + racers.size() + "/16)")
            : mode == Mode.SWEEPER || mode == Mode.TUMBLE || mode == Mode.HILL
                ? (!over ? "Type 'join'  (" + racers.size() + "/16)"
                : mode == Mode.HILL ? "On the hill: " + leader : mode == Mode.TUMBLE ? "RUN!" : "Jump! " + racers.size() + " left")
            : knockout() ? (over ? racers.size() + " left" : "Type 'join'  (" + racers.size() + "/16)")
            : "Answer in chat!";
        g.text(mc.font, line, x + 6, y + 20, 0xFFFFE27A);
        if (mode != Mode.NONE) g.text(mc.font, Math.max(0, (end - now + 999) / 1000) + "s", x + 6, y + 33, 0xFFFFFFFF);
        if (listing) { blackHole(g, x, y, now); return; }
        if (scene) { arena(g, x, y, now); return; }
        if (bridge) {
            for (int i = 0; i < safeLeft.length; i++) for (int side = 0; side < 2; side++) {
                int px = x + 30 + i * 32, py = y + 52 + side * 22;
                boolean safe = safeLeft[i] == (side == 0);
                g.fill(px, py, px + 26, py + 16, i >= shown ? 0xFF7FD8FF : safe ? 0xFF4CE06A : 0xFF5A2A33);
                if (i == pos - 1 && safe && mode == Mode.BRIDGE && jumper < racers.size()) body(g, new ArrayList<>(racers.keySet()).get(Math.min(jumper, racers.size() - 1)), px + 9, py - 2, true);
            }
            g.fill(x + 8, y + 52, x + 24, y + 90, 0xFFFFE27A);
            g.fill(x + 192, y + 52, x + 212, y + 90, 0xFF4CE06A);
            return;
        }
        int row = y + 50;
        for (var e : racers.entrySet()) {
            g.text(mc.font, mc.font.plainSubstrByWidth(e.getKey(), 70), x + 6, row, 0xFFFFFFFF);
            int px = x + 80 + Math.min(100, e.getValue()) * 125 / 100;
            g.fill(x + 80, row + 3, px, row + 5, glow);
            int hop = mode != Mode.NONE && (now / 150 + row / gap) % 2 == 0 ? 2 : 0;
            body(g, e.getKey(), px, row - 4 - hop, mode != Mode.NONE);
            if (mode == Mode.TUMBLE) { // swinging hammers
                int hx = x + 140 + (int) (Math.sin(now / 250.0 + row) * 40);
                g.fill(hx, row, hx + 3, row + 8, 0xFFFF4D9A);
            }
            row += gap;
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
