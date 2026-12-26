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
import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.SSLSocketFactory;
import java.util.regex.*;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.*;

public class Events implements ClientModInitializer {
    enum Mode { NONE, RACE, GUESS, SCRAMBLE, AUCTION, BRIDGE, LAST, SWEEPER, TUMBLE, HILL }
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

    class Menu extends Screen {
        Menu() { super(Component.literal("Donut Events")); }

        @Override
        public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
            var font = Minecraft.getInstance().font;
            int x = width / 2 - 166, y = height / 2 - 124;
            int glow = java.awt.Color.HSBtoRGB((System.currentTimeMillis() % 4000) / 4000f, 0.6f, 1f);
            g.fill(x - 2, y - 2, x + 334, y + 236, glow);
            g.fill(x, y, x + 332, y + 234, 0xF0141019);
            g.fill(x, y, x + 332, y + 26, 0xFF3A1F4D);
            String head = "★ DONUT EVENTS ★";
            g.text(font, head, width / 2 - font.width(head) / 2, y + 9, glow);
            var names = new ArrayList<>(racers.keySet());
            String list = names.isEmpty() ? "No entries yet" : "Entered (" + names.size() + "): " + String.join(", ", names);
            g.text(font, font.plainSubstrByWidth(list, 316), x + 8, y + 220, 0xFF8CFF9E);
            super.extractRenderState(g, mouseX, mouseY, delta); // buttons on top
        }

        @Override
        protected void init() {
            String[][] buttons = {{"Sweeper", "gw sweeper"}, {"Tumble Run", "gw tumble"}, {"King of the Hill", "gw hill"},
                {"Glass Bridge", "gw bridge"}, {"Last Donut Standing", "gw last"},
                {"Quick Maths", "gw math"}, {"Type Race", "gw type"}, {"Trivia", "gw trivia"}, {"Donut Race", "gw race 30"}, {"Guess 1-100", "gw guess"},
                {"Unscramble", "gw scramble"}, {"Auction item (10k)", "auc 120 10k 1k"}, {"Stop", "gw stop"}};
            int i = 0;
            for (String[] b : buttons) {
                addRenderableWidget(Button.builder(Component.literal((b[1].equals("gw stop") ? "§c" : b[1].startsWith("auc") ? "§6" : "§d") + "◆ §f" + b[0]), pressed -> {
                    onClose();
                    Minecraft.getInstance().getConnection().sendCommand(b[1]);
                }).bounds(width / 2 - 154 + i % 2 * 158, height / 2 - 90 + i / 2 * 24, 150, 20).build());
                i++;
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
                .then(literal("bridge").executes(c -> {
                    start(Mode.BRIDGE, "GLASS BRIDGE", 60);
                    bridge = true; jumper = 0; pos = 0; shown = 0;
                    for (int i = 0; i < safeLeft.length; i++) safeLeft[i] = rng.nextBoolean();
                    return copy("Free giveaway Glass Bridge! Type 'join' in chat to enter.");
                }))
                .then(literal("twitch")
                    .then(literal("off").executes(c -> { disconnect(); return say("Twitch chat off."); }))
                    .then(argument("channel", StringArgumentType.word()).executes(c -> connect(StringArgumentType.getString(c, "channel")))))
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

    // One round of the luck games, run after joining closes
    void round() {
        var names = new ArrayList<>(racers.keySet());
        if (names.isEmpty()) finish("Nobody joined.");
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
        mode = m; title = t; bridge = false; result = ""; leader = ""; bid = 0; racers.clear(); entered.clear();
        end = System.currentTimeMillis() + secs * 1000L;
    }

    void handle(String who, String text) {
        var me = Minecraft.getInstance().player;
        if (me == null || who.equals(me.getName().getString()) || System.currentTimeMillis() >= end) return;
        String s = text.trim().toLowerCase();
        if ((mode == Mode.RACE || mode == Mode.BRIDGE || mode == Mode.LAST || mode == Mode.SWEEPER || mode == Mode.TUMBLE || mode == Mode.HILL) && s.equals("join")) enter(who);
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
            Minecraft.getInstance().keyboardHandler.setClipboard("/pay " + m.group(1) + " ");
            say("Winner: " + m.group(1) + ". /pay command copied, paste it and add the amount.");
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

    void enter(String ign) {
        if (racers.size() < 16 && racers.putIfAbsent(ign, 0) == null) say("§a✔ " + ign + " entered!");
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

        boolean luck = mode == Mode.SWEEPER || mode == Mode.TUMBLE || mode == Mode.HILL;
        if (luck && over && now - lastStep > (mode == Mode.SWEEPER ? 1500 : mode == Mode.TUMBLE ? 350 : 700)) {
            lastStep = now;
            round();
        }

        int w = 220, x = g.guiWidth() - w - 8, y = 34, h = bridge ? 100 : 46 + racers.size() * 12;
        boolean listing = mode != Mode.NONE && mode != Mode.AUCTION
            && (!over || mode == Mode.GUESS || mode == Mode.SCRAMBLE);
        if (listing) h = 46 + (racers.size() + 1) / 2 * 12;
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
            : "Answer in chat!";
        g.text(mc.font, line, x + 6, y + 20, 0xFFFFE27A);
        if (mode != Mode.NONE) g.text(mc.font, Math.max(0, (end - now + 999) / 1000) + "s", x + 6, y + 33, 0xFFFFFFFF);
        if (listing) {
            int n = 0;
            for (String name : racers.keySet()) {
                g.text(mc.font, mc.font.plainSubstrByWidth("✔ " + name, 104), x + 6 + n % 2 * 108, y + 46 + n / 2 * 12, 0xFF8CFF9E);
                n++;
            }
            return;
        }
        if (bridge) {
            for (int i = 0; i < safeLeft.length; i++) for (int side = 0; side < 2; side++) {
                int px = x + 30 + i * 32, py = y + 52 + side * 22;
                boolean safe = safeLeft[i] == (side == 0);
                g.fill(px, py, px + 26, py + 16, i >= shown ? 0xFF7FD8FF : safe ? 0xFF4CE06A : 0xFF5A2A33);
                if (i == pos - 1 && safe && mode == Mode.BRIDGE) g.fill(px + 9, py + 4, px + 17, py + 12, 0xFFF2A65A);
            }
            g.fill(x + 8, y + 52, x + 24, y + 90, 0xFFFFE27A);
            g.fill(x + 192, y + 52, x + 212, y + 90, 0xFF4CE06A);
            return;
        }
        int row = y + 46;
        for (var e : racers.entrySet()) {
            g.text(mc.font, mc.font.plainSubstrByWidth(e.getKey(), 70), x + 6, row, 0xFFFFFFFF);
            int px = x + 80 + Math.min(100, e.getValue()) * 125 / 100;
            g.fill(x + 80, row + 3, px, row + 5, glow);
            g.fill(px, row, px + 8, row + 8, 0xFFF2A65A);
            g.fill(px + 3, row + 3, px + 5, row + 5, 0xFF141019);
            row += 12;
        }
        if (mode == Mode.SWEEPER && over && !racers.isEmpty()) {
            int sx = x + 80 + (int) (now % 1500 * 130 / 1500);
            g.fill(sx, y + 45, sx + 3, row, 0xFFFF4D4D);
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
