package dn;

import com.mojang.brigadier.arguments.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import com.mojang.authlib.GameProfile;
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
    enum Mode { NONE, RACE, GUESS, SCRAMBLE, AUCTION, BRIDGE, LAST, SWEEPER, TUMBLE, HILL, WARDEN, CREEPER, LAVA, BUMPER, TNT, ANVIL, SPLEEF, ELYTRA, METEOR, ICE, BOAT, PIG, CHESS }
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
        {"Elytra Race", "gw elytra", "Race", "Fly to the finish"},
        {"Chess", "gw chess", "Brain", "Two players, type moves"},
        {"Meteor Shower", "gw meteor", "Elim", "Dodge the falling rocks"}, {"Ice Break", "gw ice", "Elim", "The ice cracks"},
        {"Boat Race", "gw boat", "Race", "Paddle to the line"}, {"Pig Race", "gw pig", "Race", "Ride your pig home"},
        {"TNT Tag", "gw tnt", "Elim", "Don't hold the TNT"}, {"Anvil Drop", "gw anvil", "Elim", "Watch your head"},
        {"Spleef", "gw spleef", "Elim", "The floor gets dug out"},
        {"Bumper Cars", "gw bumper", "Elim", "Get bumped off and out"},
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
            int x = width / 2 - 190, y = height / 2 - 132;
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
            addRenderableWidget(Button.builder(Component.literal("Theme: " + THEMES[theme]), b -> {
                theme = (theme + 1) % 4;
                saveLook();
                rebuildWidgets();
            }).bounds(x, y + 246, 92, 18).build());
            addRenderableWidget(Button.builder(Component.literal("Colour: " + ACCENTS[colour]), b -> {
                colour = (colour + 1) % 8;
                saveLook();
                rebuildWidgets();
            }).bounds(x + 96, y + 246, 92, 18).build());
            addRenderableWidget(Button.builder(Component.literal("Card: " + SPOTS[cardSpot]), b -> {
                cardSpot = (cardSpot + 1) % 3;
                saveLook();
                rebuildWidgets();
            }).bounds(x + 192, y + 246, 92, 18).build());
            addRenderableWidget(Button.builder(Component.literal("Check /bal"), b -> {
                onClose();
                balWait = System.currentTimeMillis() + 5000;
                Minecraft.getInstance().getConnection().sendCommand("bal");
            }).bounds(x + 288, y + 246, 92, 18).build());
            int i = 0;
            for (String[] game : GAMES) {
                if (!tab.equals("All") && !tab.equals(game[2])) continue;
                String colour = game[2].equals("Elim") ? "§c" : game[2].equals("Race") ? "§a" : game[2].equals("Brain") ? "§b" : "§6";
                Button button = addRenderableWidget(Button.builder(Component.literal(colour + "◆ §f" + game[0]), b -> {
                    if (game[2].equals("Other")) {
                        onClose();
                        Minecraft.getInstance().getConnection().sendCommand(game[1]);
                    } else Minecraft.getInstance().gui.setScreen(new Setup(game));
                }).bounds(x + 8 + i % 2 * 104, y + 56 + i / 2 * 14, 100, 13).build());
                shown.put(button, game);
                i++;
            }
        }

        @Override
        public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
            var mc = Minecraft.getInstance();
            int x = width / 2 - 190, y = height / 2 - 132;
            long now = System.currentTimeMillis();
            int glow = java.awt.Color.HSBtoRGB((now % 4000) / 4000f, 0.6f, 1f);
            g.fill(x - 3, y - 3, x + 383, y, edge());
            g.fill(x - 3, y + 240, x + 383, y + 243, edge());
            g.fill(x - 3, y, x, y + 240, edge());
            g.fill(x + 380, y, x + 383, y + 240, edge());
            g.fill(x, y, x + 380, y + 240, inside());
            g.fill(x, y, x + 380, y + 24, COLOURS[theme][2] & 0x00FFFFFF | 0x60000000);
            for (int bx = 0; bx < 380; bx += 16) // stone brick trim
                block(g, "deepslate_bricks", x + bx, y + 232, Math.min(16, 380 - bx), 8, 0, 8, -1);
            for (int i = 0; i < 40; i++) { // drifting sparkles
                int px = x + 6 + i * 89 % 368, py = y + 228 - (int) ((now / 40 + i * 47) % 200);
                g.text(mc.font, DECOR[theme], px, py, 0x50FFFFFF);
            }
            int shine = (int) (now / 6 % 500) - 60; // light sweeping across the title
            if (shine > 0 && shine < 350) g.fill(x + shine, y, x + shine + 30, y + 24, 0x30FFFFFF);
            g.pose().pushMatrix();
            g.pose().translate((float) (width / 2), (float) (y - 14));
            float beat = 1.7f + 0.08f * (float) Math.sin(now / 250.0);
            g.pose().scale(beat, beat);
            g.text(mc.font, "★ DONUT EVENTS ★", -mc.font.width("★ DONUT EVENTS ★") / 2, -4, glow);
            g.pose().popMatrix();
            int rim = java.awt.Color.HSBtoRGB((now % 2000) / 2000f, 0.5f, 1f);
            g.fill(x + 216, y + 54, x + 376, y + 230, rim);
            g.fill(x + 218, y + 56, x + 374, y + 228, 0xFF140F1F);
            for (var b : shown.keySet()) // glow behind the hovered game
                if (b.isHovered()) g.fill(b.getX() - 3, b.getY() - 3, b.getX() + b.getWidth() + 3, b.getY() + b.getHeight() + 3, glow);
            super.extractRenderState(g, mouseX, mouseY, delta);
            String[] game = null;
            for (var e : shown.entrySet()) if (e.getKey().isHovered()) game = e.getValue();
            if (game == null) { g.text(mc.font, "Hover a game to watch it", x + 232, y + 138, 0xFFCFC3E8); return; }
            g.text(mc.font, DECOR[theme] + " " + game[0], x + 224, y + 62, 0xFFFF8AD8);
            String cmd = game[1].split(" ")[1];
            if (!game[2].equals("Other")) showcase(g, cmd, x + 220, y + 80, now);
            else preview(g, game, x + 236, y + 78, now);
            g.text(mc.font, mc.font.plainSubstrByWidth(game[3], 150), x + 224, y + 214, 0xFFFFE27A);
        }

        // Small scene with real Minecraft models, 152 x 130
        void showcase(GuiGraphicsExtractor g, String cmd, int x, int y, long now) {
            var mc = Minecraft.getInstance();
            String me = mc.player.getName().getString();
            int cx = x + 76, ground = y + 104, t = (int) (now % 2000);
            g.fill(x, y, x + 152, y + 130, inside());
            for (int dy = -18; dy <= 18; dy += 2) { // round platform
                int half = (int) (70 * Math.sqrt(1 - dy * dy / 361.0));
                int colour = cmd.equals("lava") ? 0xFFE8621A : cmd.equals("ice") ? 0xFFA9DCFF : cmd.equals("warden") ? 0xFF0F3E49
                    : dy / 6 % 2 == 0 ? 0xFFE8F0FF : 0xFF8FA8E8;
                g.fill(cx - half, ground + dy, cx + half, ground + dy + 2, colour);
            }
            String[] bots = {me, "Steve", "Alex"};
            boolean racer = cmd.equals("race") || cmd.equals("tumble") || cmd.equals("boat") || cmd.equals("pig") || cmd.equals("elytra");
            for (int i = 0; i < 3; i++) {
                int px = cx - 40 + i * 40, py = ground + (i == 1 ? -6 : 6);
                if (racer) px = x + 16 + (t / 16 + i * 37) % 120;
                if (cmd.equals("elytra")) py -= 40 + (int) (8 * Math.sin(now / 250.0 + i));
                if (cmd.equals("sweeper") && Math.abs(px - (x + t * 152 / 2000)) < 16) py -= 14;
                if (cmd.equals("pig")) { model(g, "pig", px, py, 16, x + 152, py - 10); py -= 12; }
                if ((cmd.equals("warden") || cmd.equals("creeper")) && i == 1) continue; // the mob stands here
                if (!actor(g, bots[i], px, py, 18, racer ? x + 152 : cx, py - 40, cmd.equals("elytra")))
                    body(g, bots[i], px - 4, py - 16, true);
                if (cmd.equals("boat")) g.fill(px - 14, py - 8, px + 14, py, 0xFF8A5A2B);
            }
            if (cmd.equals("warden")) {
                model(g, "warden", cx, ground + 4, 24, cx - 40 + t / 25, ground - 30);
                if (t > 1200) for (int k = 1; k < 6; k++) g.fill(cx - k * 9, ground - 42 + k * 5, cx - k * 9 + 6, ground - 36 + k * 5, 0xFF39E6F0);
            } else if (cmd.equals("creeper")) {
                model(g, "creeper", cx + 30 - t * 60 / 2000, ground + 6, 24, x, ground - 20);
                if (t > 1700) g.fill(cx - 46, ground - 30, cx - 22, ground - 6, 0xC0FFD060);
            } else if (cmd.equals("sweeper")) g.fill(x + t * 152 / 2000, ground - 8, x + t * 152 / 2000 + 6, ground + 8, 0xFFFF4D9A);
            else if (cmd.equals("tnt")) block(g, "tnt_side", cx - 7, ground - 62, 14, 14, 0, 16, -1);
            else if (cmd.equals("anvil")) block(g, "anvil", cx - 9, y + t / 40, 18, 12, 0, 16, -1);
            else if (cmd.equals("meteor")) block(g, "magma", cx - 8, y + t / 40, 16, 16, 0, 16, -1);
            else if (cmd.equals("hill")) g.text(mc.font, "♛", cx - 3, ground - 60, 0xFFFFE27A);
            else if (cmd.equals("bridge")) for (int i = 0; i < 5; i++) g.fill(x + 8 + i * 28, ground + 8, x + 30 + i * 28, ground + 18, 0xFF7FD8FF);
            else if (!racer) {
                String big = cmd.equals("math") ? "17 x 4 = ?" : cmd.equals("type") ? "qzkvbnm" : cmd.equals("guess") ? "1 - 100"
                    : cmd.equals("scramble") ? "MONDIAD" : cmd.equals("trivia") ? "? ? ?" : cmd.equals("chess") ? "♔ vs ♚" : "";
                g.text(mc.font, big, cx - mc.font.width(big) / 2, y + 20, 0xFFFFE27A);
            }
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
            } else if (cmd.equals("bumper")) {
                int px = x + 20 + Math.abs(t - 1000) / 14;
                body(g, me, px - 4, cy - 15, false);
                car(g, px, cy, 0);
                car(g, x + 100 - Math.abs(t - 1000) / 28, cy, 4);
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
        try {
            String look = java.nio.file.Files.readString(themeFile());
            theme = Math.floorMod(look.charAt(0) - '0', 4);
            cardSpot = Math.floorMod(look.charAt(1) - '0', 3);
            colour = Math.floorMod(look.charAt(2) - '0', 8);
        } catch (IOException | IndexOutOfBoundsException ignored) {}
        try { menuKey = Integer.parseInt(java.nio.file.Files.readString(keyFile()).trim()); }
        catch (IOException | NumberFormatException ignored) {} // first run: keep M
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            for (LivingEntity mob : mobs.values()) {
                mob.tickCount++;
                mob.walkAnimation.update(0.8F, 0.4F, 1.0F);
            }
            boolean down = InputConstants.isKeyDown(client.getWindow(), menuKey);
            if (down && !keyWasDown && client.player != null && client.gui.screen() == null) openMenu = true;
            keyWasDown = down;
            if (openMenu) { openMenu = false; client.gui.setScreen(new Menu()); }
        });
        ClientReceiveMessageEvents.CHAT.register((msg, signed, sender, params, time) -> {
            if (sender != null) handle(sender.name(), signed != null ? signed.signedContent() : msg.getString());
        });
        ClientReceiveMessageEvents.GAME.register((msg, overlay) -> {
            readBalance(msg.getString());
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
                .then(literal("elytra").executes(c -> party(Mode.ELYTRA, "ELYTRA RACE")))
                .then(literal("lowlag").executes(c -> {
                    modelLimit = modelLimit == 0 ? 8 : 0;
                    return say(modelLimit == 0 ? "Low lag on: flat characters." : "Low lag off: 3D players.");
                }))
                .then(literal("chess").executes(c -> {
                    start(Mode.CHESS, "CHESS", 120);
                    String[] rows = {"rnbqkbnr", "pppppppp", "        ", "        ", "        ", "        ", "PPPPPPPP", "RNBQKBNR"};
                    for (int r = 0; r < 8; r++) board[r] = rows[r].toCharArray();
                    whiteTurn = true; lastMove = "";
                    return copy("Free giveaway chess! First two to type 'join' play. Move like e2e4.");
                }))
                .then(literal("meteor").executes(c -> party(Mode.METEOR, "METEOR SHOWER")))
                .then(literal("ice").executes(c -> party(Mode.ICE, "ICE BREAK")))
                .then(literal("boat").executes(c -> party(Mode.BOAT, "BOAT RACE")))
                .then(literal("pig").executes(c -> party(Mode.PIG, "PIG RACE")))
                .then(literal("tnt").executes(c -> party(Mode.TNT, "TNT TAG")))
                .then(literal("anvil").executes(c -> party(Mode.ANVIL, "ANVIL DROP")))
                .then(literal("spleef").executes(c -> party(Mode.SPLEEF, "SPLEEF")))
                .then(literal("bumper").executes(c -> party(Mode.BUMPER, "BUMPER CARS")))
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

    boolean knockout() { return mode == Mode.WARDEN || mode == Mode.CREEPER || mode == Mode.LAVA || mode == Mode.BUMPER
        || mode == Mode.TNT || mode == Mode.ANVIL || mode == Mode.SPLEEF || mode == Mode.METEOR || mode == Mode.ICE; }
    boolean racing() { return mode == Mode.RACE || mode == Mode.TUMBLE || mode == Mode.ELYTRA || mode == Mode.BOAT || mode == Mode.PIG; }
    // theme: border, inside, sky top, sky bottom, floor light, floor dark
    static final String[] THEMES = {"Royal", "Summer", "Christmas", "Easter"};
    static final String[] DECOR = {"★", "☀", "❄", "✿"};
    static final int[][] COLOURS = {
        {0xFF9B4DFF, 0xF0142A6B, 0xFF0B1240, 0xFF3A1C78, 0xFFDCE6FF, 0xFF7C8FE0},
        {0xFFFFB02E, 0xF00F6E8C, 0xFF38BDF8, 0xFFFFD98A, 0xFFFFF0C2, 0xFFF2C46D},
        {0xFFE8394A, 0xF0123D2A, 0xFF07152E, 0xFF23486B, 0xFFFFFFFF, 0xFFB7D7EE},
        {0xFFFF9ECF, 0xF03F6B4A, 0xFFA8D8FF, 0xFFFFD6EC, 0xFFC9F29B, 0xFF8FD16A}};
    // Real block textures for each theme: light tile, dark tile
    static final String[][] BLOCKS = {{"light_blue_concrete", "blue_concrete"}, {"sand", "cut_sandstone"},
        {"snow", "packed_ice"}, {"pink_wool", "moss_block"}};

    // Draws part of a vanilla block texture (v is the row to start at), tinted
    static void block(GuiGraphicsExtractor g, String name, int x, int y, int w, int h, int v, int rows, int tint) {
        g.blit(RenderPipelines.GUI_TEXTURED, Identifier.withDefaultNamespace("textures/block/" + name + ".png"),
            x, y, 0, v, w, h, 16, rows, 16, 16, tint);
    }

    static final String[] SPOTS = {"Right", "Left", "Top"};
    int theme, cardSpot;
    String prize = "";
    long began;
    int colour = 2; // Blue
    static final String[] ACCENTS = {"Theme", "Purple", "Blue", "Red", "Green", "Orange", "Pink", "Cyan"};
    static final int[] ACCENT = {0, 0xFFA855F7, 0xFF3B82F6, 0xFFEF4444, 0xFF22C55E, 0xFFF97316, 0xFFEC4899, 0xFF06B6D4};
    int edge() { return colour == 0 ? COLOURS[theme][0] : ACCENT[colour]; }
    int inside() { return (colour == 0 ? COLOURS[theme][1] : shade(ACCENT[colour], 0.5)) & 0x00FFFFFF | 0x50000000; }
    long startBal = -1, nowBal = -1, balWait;
    static final Pattern BALANCE = Pattern.compile("(?i)(?:balance|you have)\\D{0,12}?([\\d,]+(?:\\.\\d+)?)\\s?([kmb]?)\\b");

    static java.nio.file.Path themeFile() { return FabricLoader.getInstance().getConfigDir().resolve("donutevents.theme"); }
    void saveLook() {
        try { java.nio.file.Files.writeString(themeFile(), theme + "" + cardSpot + colour); } catch (IOException ignored) {}
    }

    void readBalance(String text) {
        Matcher m = BALANCE.matcher(text);
        if (System.currentTimeMillis() > balWait || !m.find()) return;
        long v = money(m.group(1).replace(",", "") + m.group(2));
        if (v < 0) return;
        if (startBal < 0) startBal = v;
        nowBal = v;
        balWait = 0;
    }

    // Giveaway box with a timer bar, and name pills stacked underneath
    void card(GuiGraphicsExtractor g, long now) {
        var mc = Minecraft.getInstance();
        var f = mc.font;
        int w = 156, x = cardSpot == 1 ? 6 : cardSpot == 2 ? g.guiWidth() / 2 - w / 2 : g.guiWidth() - w - 6;
        int y = cardSpot == 2 ? 20 : 34, c = edge();
        g.fill(x, y - 2, x + w, y, c);
        g.fill(x, y + 80, x + w, y + 82, c);
        g.fill(x - 2, y, x, y + 80, c);
        g.fill(x + w, y, x + w + 2, y + 80, c);
        g.fillGradient(x, y, x + w, y + 80, shade(c, 0.6) & 0x70FFFFFF, shade(c, 0.22) & 0x70FFFFFF);
        String head = (prize.isEmpty() ? "FREE" : prize.toUpperCase()) + " GIVEAWAY";
        g.text(f, "§l" + head, x + w / 2 - f.width("§l" + head) / 2, y + 5, 0xFFFFD23F);
        long left = Math.max(0, end - now), secs = (left + 999) / 1000;
        g.text(f, "● ENTRIES OPEN", x + 6, y + 19, 0xFFFFFFFF);
        String time = secs / 60 + ":" + (secs % 60 < 10 ? "0" : "") + secs % 60;
        g.text(f, "§l" + time, x + w - 6 - f.width("§l" + time), y + 19, 0xFFFFFFFF);
        int bar = (int) ((w - 12) * Math.min(1, left / (double) Math.max(1, end - began)));
        g.fill(x + 6, y + 30, x + w - 6, y + 36, 0x80000000);
        g.fill(x + 6, y + 30, x + 6 + bar, y + 36, 0xFF39E66A);
        g.fill(x + 6, y + 30, x + 6 + bar, y + 32, 0x60FFFFFF);
        g.fill(x + 6, y + 41, x + w - 6, y + 57, 0x90000000);
        String how = "Type !join (ign)";
        g.text(f, how, x + w / 2 - f.width(how) / 2, y + 45, 0xFFFFFFFF);
        g.text(f, f.plainSubstrByWidth(title, 86), x + 6, y + 65, 0xFFD8CCF0);
        String count = "§l" + racers.size() + "§r joined";
        g.text(f, count, x + w - 6 - f.width(count), y + 65, 0xFF8CFF9E);
        var names = new ArrayList<>(racers.keySet());
        for (int i = 0; i < Math.min(4, names.size()); i++) { // newest first, sliding in
            int n = names.size() - 1 - i, py = y + 86 + i * 17;
            long age = now - joinedAt.getOrDefault(names.get(n), 0L);
            int px = x + 6 + (int) Math.max(0, 40 - age / 6);
            int pill = shade(ACCENT[1 + n % 7], 0.85);
            g.fill(px + 1, py, px + w - 13, py + 14, pill);
            g.fill(px, py + 1, px + w - 12, py + 13, pill);
            g.text(f, head(names.get(n)), px + 5, py + 3, 0xFFFFFFFF);
            String num = "#" + (n + 1);
            g.text(f, num, px + w - 17 - f.width(num), py + 3, 0xFFFFFFFF);
        }
    }

    class Setup extends Screen {
        final String[] game;
        EditBox secs, reward;
        Setup(String[] game) { super(Component.literal(game[0])); this.game = game; }

        @Override
        protected void init() {
            int x = width / 2 - 100, y = height / 2 - 50;
            secs = addRenderableWidget(new EditBox(Minecraft.getInstance().font, x, y, 200, 18, Component.literal("seconds")));
            secs.setValue("60");
            reward = addRenderableWidget(new EditBox(Minecraft.getInstance().font, x, y + 36, 200, 18, Component.literal("prize")));
            reward.setValue(prize);
            addRenderableWidget(Button.builder(Component.literal("§a§lSTART"), b -> {
                int time;
                try { time = Math.max(10, Math.min(600, Integer.parseInt(secs.getValue().trim()))); }
                catch (NumberFormatException e) { time = 60; }
                prize = reward.getValue().trim();
                onClose();
                Minecraft.getInstance().getConnection().sendCommand(game[1]);
                end = System.currentTimeMillis() + time * 1000L;
            }).bounds(x, y + 64, 200, 20).build());
        }

        @Override
        public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
            var font = Minecraft.getInstance().font;
            int x = width / 2 - 112, y = height / 2 - 84;
            g.fill(x - 2, y - 2, x + 226, y + 126, edge());
            g.fill(x, y, x + 224, y + 124, inside());
            g.text(font, DECOR[theme] + " " + game[0], x + 12, y + 6, 0xFFFFFFFF);
            g.text(font, "Time (seconds)", x + 12, y + 22, 0xFFFFE27A);
            g.text(font, "Prize (e.g. 5m or Elytra)", x + 12, y + 58, 0xFFFFE27A);
            super.extractRenderState(g, mouseX, mouseY, delta);
        }
    }

    String target = ""; // who gets hit next
    final Map<String, Long> flying = new HashMap<>(); // knocked out name -> when

    // One round of the luck games, run after joining closes
    void round() {
        var names = new ArrayList<>(racers.keySet());
        if (names.isEmpty()) finish("Nobody joined.");
        else if (knockout()) {
            if (names.size() == 1) { finish(names.get(0) + " WINS!"); return; }
            for (int k = Math.max(1, names.size() / 10); k > 0 && names.size() > 1; k--) {
            String out = names.contains(target) ? target : names.get(rng.nextInt(names.size()));
            racers.remove(out);
            names.remove(out);
            target = names.get(rng.nextInt(names.size()));
            flying.put(out, System.currentTimeMillis());
            feed.add(out + " was knocked out");
            say(out + (mode == Mode.TNT ? " went boom!" : mode == Mode.ANVIL ? " got squashed!"
                : mode == Mode.METEOR ? " got hit by a meteor!" : mode == Mode.ICE ? " fell through the ice!"
                : mode == Mode.SPLEEF ? " fell through the floor!" : mode == Mode.BUMPER ? " got bumped off!" : mode == Mode.WARDEN ? " was too loud and got sonic boomed!"
                : mode == Mode.CREEPER ? " got blown up!" : " fell in the lava!"));
            }
        }
        else if (mode == Mode.SWEEPER) {
            if (names.size() == 1) { finish(names.get(0) + " WINS!"); return; }
            var hit = new ArrayList<String>();
            for (String n : names) if (rng.nextInt(4) == 0) hit.add(n);
            if (hit.size() == names.size()) return; // everyone jumped late: replay the sweep
            for (String n : hit) { racers.remove(n); feed.add(n + " got swept"); say(n + " got swept!"); }
        } else if (racing()) {
            for (String n : names) {
                if (mode == Mode.TUMBLE && racers.get(n) > 0 && rng.nextInt(20) == 0) { racers.put(n, 0); say(n + " got knocked off!"); }
                else racers.merge(n, 3 + rng.nextInt(8), Integer::sum);
                if (racers.get(n) >= 100) { finish(n + " WINS!"); return; }
            }
        } else {
            if (leader.isEmpty() || rng.nextInt(3) == 0) leader = names.get(rng.nextInt(names.size()));
            if (racers.merge(leader, 10, Integer::sum) >= 100) finish(leader + " is KING!");
        }
    }

    void start(Mode m, String t, int secs) {
        mode = m; title = t; began = System.currentTimeMillis(); bridge = false; result = ""; leader = ""; bid = 0; racers.clear(); entered.clear(); flying.clear(); feed.clear(); target = "";
        end = System.currentTimeMillis() + secs * 1000L;
    }

    void handle(String who, String text) {
        var me = Minecraft.getInstance().player;
        if (me == null || who.equals(me.getName().getString()) || System.currentTimeMillis() >= end) return;
        String s = text.trim().toLowerCase();
        if ((mode == Mode.RACE || mode == Mode.BRIDGE || mode == Mode.LAST || mode == Mode.SWEEPER || mode == Mode.TUMBLE || mode == Mode.HILL || mode == Mode.ELYTRA || mode == Mode.BOAT || mode == Mode.PIG || mode == Mode.CHESS || knockout()) && s.equals("join")) enter(who);
        if (mode == Mode.CHESS) move(who, s);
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
        for (int k = 2; k >= 0; k--) { // shaded side faces, stepped back to look solid
            side(g, skin, x + 6 + k, y - k - 1, 16 + k * 2, 8, 4);
            side(g, skin, x + 6 + k, y + 3 - k, 28 + k, 20, 6);
            side(g, skin, x + 4 + k, y + 9 - k, 8 + k, 20, 6);
        }
        part(g, skin, x + 2, y, 8, 8, 4, 4);                  // head
        part(g, skin, x + 2, y, 40, 8, 4, 4);                 // hat
        part(g, skin, x + 2, y + 4, 20, 20, 4, 6);            // body
        part(g, skin, x, y + 4 + step, 44, 20, 2, 6);         // right arm
        part(g, skin, x + 6, y + 5 - step, 36, 52, 2, 6);     // left arm
        part(g, skin, x + 2, y + 10 - step, 4, 20, 2, 6);     // right leg
        part(g, skin, x + 4, y + 9 + step, 20, 52, 2, 6);     // left leg
    }

    // The same skin seen from behind, like players facing the front of a room
    static void backBody(GuiGraphicsExtractor g, String ign, int x, int y) {
        var skin = Minecraft.getInstance().playerSkinRenderCache()
            .getOrDefault(ResolvableProfile.createUnresolved(ign)).playerSkin().body().texturePath();
        part(g, skin, x + 2, y, 24, 8, 4, 4);
        part(g, skin, x + 2, y, 56, 8, 4, 4);
        part(g, skin, x + 2, y + 4, 32, 20, 4, 6);
        part(g, skin, x, y + 4, 52, 20, 2, 6);
        part(g, skin, x + 6, y + 4, 44, 52, 2, 6);
        part(g, skin, x + 2, y + 10, 12, 20, 2, 6);
        part(g, skin, x + 4, y + 10, 28, 52, 2, 6);
    }

    static void side(GuiGraphicsExtractor g, Identifier skin, int x, int y, int u, int v, int h) {
        g.blit(RenderPipelines.GUI_TEXTURED, skin, x, y, u, v, 1, h, 1, h * 2, 64, 64, 0xFF808080);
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

    final List<String> feed = new ArrayList<>();

    // 3D-style arena: a disc of radius 1 seen by a tilted camera
    double camK, camS, camH;
    int camX;

    int sx(double x, double z) { return camX + (int) (x * camS / (2.2 - z)); }
    int sy(double z) { return (int) (camH + camK / (2.2 - z)); }

    static int shade(int c, double f) {
        int r = (int) Math.min(255, (c >> 16 & 255) * f), gr = (int) Math.min(255, (c >> 8 & 255) * f), b = (int) Math.min(255, (c & 255) * f);
        return 0xFF000000 | r << 16 | gr << 8 | b;
    }

    void stage(GuiGraphicsExtractor g, long now) {
        var mc = Minecraft.getInstance();
        int w = g.guiWidth(), h = g.guiHeight();
        camX = w / 2; camK = 1.075 * h; camH = 0.32 * h - camK / 3.2; camS = 2.2 * 0.46 * w;
        hall(g, now);
        double tile = 0.125;
        for (int y = sy(-1); y < sy(1); y += 2) {
            double z = 2.2 - camK / (y + 1 - camH), half = Math.sqrt(Math.max(0, 1 - z * z));
            g.fill(sx(-half, z), y + 12, sx(half, z), y + 14, 0xFF2A1840); // platform thickness
            for (int ix = (int) Math.floor(-half / tile); ix * tile < half; ix++) {
                int dark = ix + (int) Math.floor(z / tile) & 1;
                String tex = mode == Mode.ICE ? (dark == 0 ? "ice" : "packed_ice") : mode == Mode.LAVA ? (dark == 0 ? "netherrack" : "blackstone")
                    : mode == Mode.WARDEN ? (dark == 0 ? "deepslate_tiles" : "deepslate") : BLOCKS[theme][dark];
                int left = sx(Math.max(-half, ix * tile), z), right = sx(Math.min(half, (ix + 1) * tile), z);
                double mid = (ix + 0.5) * tile;
                double light = 0.55 + 0.25 * (z + 1) + 0.25 * Math.max(0, 1 - 2 * (mid * mid + z * z)); // spotlight
                int v = (int) Math.floorMod((long) Math.floor(z / tile * 16), 16L);
                g.fill(left, y, right, y + 2, shade(mode == Mode.LAVA ? (dark == 0 ? 0xFFE8621A : 0xFF5A1E10) : COLOURS[theme][4 + dark], Math.min(1, light)));
            }
        }
        for (int i = -1; i <= 1; i += 2) { // sweeping light beams
            int top = camX + i * w / 3;
            double aim = Math.sin(now / 900.0 + i) * 0.5;
            for (int k = 0; k < sy(0); k += 3) {
                int px = top + (sx(aim, 0) - top) * k / Math.max(1, sy(0)), half = 2 + k / 9;
                g.fill(px - half, k, px + half, k + 3, 0x14FFFFFF);
            }
        }
        for (int i = 0; i < 220; i++) { // rainbow rim
            double a = i * Math.PI / 110, z = Math.sin(a);
            int px = sx(Math.cos(a), z), py = sy(z), t = z > 0 ? 3 : 2;
            g.fill(px - t, py - t, px + t, py + t, java.awt.Color.HSBtoRGB(i / 220f + (now % 3000) / 3000f, 0.7f, 1f));
        }
        double bar = (now - lastStep) % 1500 / 1500.0 * Math.PI * 2;
        if (mode == Mode.SWEEPER)
            for (double r = -0.92; r <= 0.92; r += 0.015) {
                double z = Math.sin(bar) * r;
                int px = sx(Math.cos(bar) * r, z), py = sy(z), t = (int) (7 / (2.2 - z)) + 1;
                g.fill(px - t, py - 3 * t, px + t, py - t, 0xFFFF4D9A);
                g.fill(px - t, py - 3 * t, px + t, py - 2 * t, 0xFFFFA8D0);
            }
        var names = new ArrayList<>(racers.keySet());
        List<double[]> spots = new ArrayList<>(); // x, z, jump, player number
        for (int i = 0; i < names.size(); i++) {
            double a = i * Math.PI * 2 / names.size() + 0.4, spread = 0.65;
            if (mode == Mode.BUMPER) {
                a += now / 1400.0 * (i % 2 == 0 ? 1 : -1);
                spread = 0.5 + 0.3 * Math.sin(now / 500.0 + i * 2);
            }
            if (names.size() > 16) { // fill the whole floor
                a = i * 2.39996 + (mode == Mode.BUMPER ? now / 3000.0 : 0);
                spread = 0.9 * Math.sqrt((i + 0.5) / names.size());
            }
            double jump = mode == Mode.SWEEPER && Math.abs(Math.sin(bar - a)) < 0.4 ? 12 : 0;
            spots.add(new double[] {Math.cos(a) * spread, Math.sin(a) * spread, jump, i});
        }
        spots.sort(Comparator.comparingDouble(v -> v[1])); // far ones first
        for (double[] v : spots) {
            int n = (int) v[3], jump = (int) v[2], px = sx(v[0], v[1]), py = sy(v[1]);
            float size = (float) (camK / (2.2 - v[1]) * 0.0128 * Math.max(0.45, Math.min(1, Math.sqrt(16.0 / names.size()))));
            g.pose().pushMatrix();
            g.pose().translate((float) px, (float) py);
            g.pose().scale(size, size);
            g.fill(-12, -1, 12, 4, 0x60000000);
            if (mode == Mode.BUMPER) car(g, 0, 0, n);
            boolean real = !previewing && level() && racers.size() <= modelLimit;
            if (!real) body(g, names.get(n), -4, -19 - jump, true);
            if (mode == Mode.BUMPER) carFront(g, n);
            if (names.get(n).equals(target)) {
                int fall = (int) ((now - lastStep) % 1500);
                if (mode == Mode.TNT) { // held overhead, flashing
                    block(g, "tnt_side", -7, -34, 14, 14, 0, 16, now / 150 % 2 == 0 ? 0xFFFFFFFF : 0xFFFFB0B0);
                } else if (mode == Mode.ANVIL) {
                    int ay = -80 + fall / 25;
                    block(g, "anvil", -9, ay, 18, 5, 0, 5, -1);
                    block(g, "anvil", -4, ay + 5, 8, 4, 5, 5, -1);
                    block(g, "anvil", -7, ay + 9, 14, 4, 11, 5, -1);
                } else if (mode == Mode.METEOR) {
                    int my = -90 + fall / 22;
                    block(g, "magma", -7, my, 14, 14, 0, 16, -1);
                    g.fill(-3, my - 14, 3, my, 0x80FF9A1F);
                } else if (mode == Mode.SPLEEF || mode == Mode.ICE) { // cracking floor
                    int crack = 3 + fall / 150;
                    g.fill(-crack, 0, crack, 4, 0xFF140A20);
                }
            }
            g.pose().popMatrix();
            if (names.size() > 20) continue; // too crowded for name tags
            if (real) actor(g, names.get(n), px, py - (int) (jump * size), (int) (9 * size), camX, py - 40, false);
            String name = names.get(n);
            int ty = py - (int) ((21 + jump) * size) - 11, half = mc.font.width(name) / 2;
            g.fill(px - half - 3, ty - 2, px + half + 3, ty + 10, 0x90000000);
            g.text(mc.font, name, px - half, ty, 0xFFFFFFFF);
        }
        if (mode == Mode.WARDEN || mode == Mode.CREEPER) {
            int tx = camX + 60, ty = sy(0.4);
            for (double[] v : spots)
                if (names.get((int) v[3]).equals(target)) { tx = sx(v[0], v[1]); ty = sy(v[1]); }
            hunter(g, now, tx, ty);
        }
        for (var fly : flying.entrySet()) { // tumbling off the edge
            int t = (int) (now - fly.getValue());
            if (t >= 1200) continue;
            int fx = camX + w / 4 + t / 6, fy = sy(0) + t * t / 8000 - t / 8;
            if (!actor(g, fly.getKey(), fx, fy, h / 14, camX, 0, false)) body(g, fly.getKey(), fx, fy, true);
        }
        g.text(mc.font, "STILL IN: " + names.size(), w - 90, 12, 0xFF8CFF9E);
        for (int i = 0; i < Math.min(8, names.size()); i++) g.text(mc.font, head(names.get(i)), w - 90, 24 + i * 11, 0xFFFFFFFF);
        for (int i = Math.max(0, feed.size() - 4), row = 0; i < feed.size(); i++, row++)
            g.text(mc.font, feed.get(i), 8, h - 90 + row * 11, 0xFFFF9A9A);
    }

    static void bigText(GuiGraphicsExtractor g, String text, int cx, int y, float size, int colour) {
        var f = Minecraft.getInstance().font;
        g.pose().pushMatrix();
        g.pose().translate((float) cx, (float) y);
        g.pose().scale(size, size);
        g.text(f, text, -f.width(text) / 2, 0, colour);
        g.pose().popMatrix();
    }

    // First-person view down a grand hall
    void hall(GuiGraphicsExtractor g, long now) {
        int cx = g.guiWidth() / 2, h = g.guiHeight();
        g.fill(0, 0, g.guiWidth(), h, inside() & 0x00FFFFFF | 0x20000000);
        bigText(g, title, cx, 24, 2.2f, 0xFFFFE23D);
        long left = (end - now + 999) / 1000;
        if (left > 0) bigText(g, String.valueOf(left), cx, 48, 3f, 0xFFFFFFFF);
    }

    // Entrants standing in rows either side of the carpet, nearest drawn last
    void crowd(GuiGraphicsExtractor g, long now) {
        var mc = Minecraft.getInstance();
        int w = g.guiWidth(), h = g.guiHeight(), i = 0;
        var names = new ArrayList<>(racers.keySet());
        int count = Math.min(100, names.size()), perRow = count > 40 ? 14 : 8;
        for (int n = count - 1; n >= 0; n--) { // rows go from far to near
            int row = n / perRow, col = n % perRow;
            double near = Math.max(0.05, 1 - row / (count > 40 ? 8.0 : 5.0)); // row 0 is closest to the camera
            float size = (float) (h / 270.0 * (0.9 + 2.4 * near * near));
            int side = col % 2 == 0 ? -1 : 1;
            int px = w / 2 + side * (int) ((14 + col / 2 * (count > 40 ? 13 : 17)) * size), py = (int) (h * 0.6 + h * 0.34 * near * near);
            g.pose().pushMatrix();
            g.pose().translate((float) px, (float) py);
            g.pose().scale(size, size);
            g.fill(-7, -1, 7, 2, 0x70000000);
            boolean real = !previewing && level() && racers.size() <= modelLimit;
            if (!real) backBody(g, names.get(n), -4, -16 - (int) ((now / 400 + n) % 2));
            g.pose().popMatrix();
            if (real) actor(g, names.get(n), px, py, (int) (9 * size), w / 2, h / 3, false);
            if (count <= 24) {
                int ty = py - (int) (17 * size) - 10, half = mc.font.width(names.get(n)) / 2;
                g.fill(px - half - 2, ty - 1, px + half + 2, ty + 9, 0x80000000);
                g.text(mc.font, names.get(n), px - half, ty, 0xFFFFFFFF);
            }
        }
    }

    // Race track running away from the camera
    void track(GuiGraphicsExtractor g, long now) {
        var mc = Minecraft.getInstance();
        int w = g.guiWidth(), h = g.guiHeight(), cx = w / 2, far = (int) (h * 0.34), near = h - 8;
        g.fillGradient(0, 0, w, far, 0xFF4FA8FF, 0xFFCDEBFF);
        boolean water = mode == Mode.BOAT;
        for (int y = far; y < h; y += 2) {
            double t = (y - far) / (double) (near - far), half = w * (0.12 + 0.36 * t);
            boolean stripe = ((int) (600 / (y - far + 14) + now / 150) & 1) == 0;
            g.fill(0, y, w, y + 2, stripe ? 0xFF4C9A3B : 0xFF458C35);
            g.fill(cx - (int) half, y, cx + (int) half, y + 2, water ? (stripe ? 0xFF2F7DE1 : 0xFF2A6FCC) : (stripe ? 0xFFB5793F : 0xFFA56C36));
            for (int k = -1; k <= 1; k += 2) g.fill(cx + k * (int) half - 2, y, cx + k * (int) half + 2, y + 2, stripe ? 0xFFFFFFFF : 0xFFE8394A);
        }
        for (int i = 0; i < 14; i++) g.fill(cx - w * 7 / 56 + i * w / 56, far + 6, cx - w * 6 / 56 + i * w / 56, far + 12, i % 2 == 0 ? 0xFF000000 : 0xFFFFFFFF);
        var list = new ArrayList<>(racers.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(10).toList());
        var lanes = new ArrayList<>(racers.keySet()).stream().filter(n -> list.stream().anyMatch(e -> e.getKey().equals(n))).toList();
        for (var e : list) { // leader first, so nearer players are drawn on top
            double p = Math.min(100, e.getValue()) / 100.0, t = 0.95 - 0.85 * p;
            int lane = lanes.indexOf(e.getKey());
            int py = far + (int) (t * (near - far)), px = cx + (int) ((lane - (lanes.size() - 1) / 2.0) * w * (0.12 + 0.36 * t) * 1.8 / Math.max(1, lanes.size()));
            float size = (float) (h / 270.0 * (0.8 + 2.0 * t));
            int bob = (int) ((now / 120 + lane) % 2);
            g.pose().pushMatrix();
            g.pose().translate((float) px, (float) py);
            g.pose().scale(size, size);
            g.fill(-9, -2, 9, 2, 0x60000000);
            if (mode == Mode.ELYTRA && previewing) for (int k = 0; k < 8; k++) g.fill(-5 - k, -20 + k, 5 + k, -19 + k, 0xFFB0A8D8);
            boolean real = !previewing && level() && racers.size() <= modelLimit;
            if (!real) backBody(g, e.getKey(), -4, (mode == Mode.ELYTRA ? -22 : water ? -16 : -18) - bob);
            if (water) { g.fill(-10, -5, 10, 0, 0xFF8A5A2B); g.fill(-10, -5, 10, -4, 0xFFB98145); }
            if (mode == Mode.PIG && previewing) g.fill(-8, -8, 8, -1, 0xFFF0A0A8);
            g.pose().popMatrix();
            if (mode == Mode.PIG) model(g, "pig", px, py, (int) (9 * size), px, far);
            if (real) {
                boolean air = mode == Mode.ELYTRA;
                int up = air ? (int) ((24 + 6 * Math.sin(now / 300.0 + lane * 1.7)) * size) : mode == Mode.PIG ? (int) (7 * size) : 0;
                actor(g, e.getKey(), px, py - up, (int) (9 * size), cx, far, air);
            }
            String name = e.getKey();
            g.text(mc.font, name, px - mc.font.width(name) / 2, py - (int) (22 * size) - 10, 0xFFFFFFFF);
        }
        bigText(g, title, cx, far / 3, 2f, 0xFFFFE23D);
    }

    // Client-only mobs, never added to the world: used to draw real 3D models
    final Map<String, LivingEntity> mobs = new HashMap<>();
    boolean previewing;

    boolean model(GuiGraphicsExtractor g, String type, int px, int py, int size, int lookX, int lookY) {
        var level = Minecraft.getInstance().level;
        if (previewing || level == null) return false; // models can't be shrunk into the preview
        LivingEntity mob = mobs.get(type);
        if (mob == null || mob.level() != level) {
            mob = (LivingEntity) BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.withDefaultNamespace(type))
                .create(level, EntitySpawnReason.LOAD);
            if (mob == null) return false;
            mobs.put(type, mob);
        }
        int mid = py - (int) (mob.getBbHeight() * size / 2), half = (int) (mob.getBbHeight() * size / 2) + 16;
        InventoryScreen.extractEntityInInventoryFollowsMouse(g, px - half, mid - half, px + half, mid + half,
            size, 0.0625F, lookX, lookY, mob);
        return true;
    }

    // Warden aims a sonic beam, or the creeper runs at the next victim and explodes
    void hunter(GuiGraphicsExtractor g, long now, int tx, int ty) {
        int t = (int) ((now - lastStep) % 1500), h = g.guiHeight(), size = h / 12;
        int homeX = camX, homeY = sy(0) + 8;
        if (mode == Mode.WARDEN) {
            if (!model(g, "warden", homeX, homeY, size, tx, ty - 30)) face(g, homeX, homeY - 30, true, now);
            if (t > 1000) // sonic boom rings
                for (int k = 1; k <= 8; k++) {
                    double f = Math.min(1, (t - 1000) / 350.0) * k / 8;
                    int rx = homeX + (int) ((tx - homeX) * f), ry = homeY - 40 + (int) ((ty - 14 - homeY + 40) * f), r = 3 + k;
                    g.fill(rx - r, ry - r, rx + r, ry - r + 2, 0xFF39E6F0);
                    g.fill(rx - r, ry + r - 2, rx + r, ry + r, 0xFF39E6F0);
                    g.fill(rx - r, ry - r, rx - r + 2, ry + r, 0xFF1AA7B8);
                    g.fill(rx + r - 2, ry - r, rx + r, ry + r, 0xFF1AA7B8);
                }
        } else {
            double f = Math.min(1, t / 1200.0);
            int px = homeX + (int) ((tx - 18 - homeX) * f), py = homeY + (int) ((ty - homeY) * f);
            if (!model(g, "creeper", px, py, size, tx, ty - 14)) face(g, px, py - 24, false, now);
            if (t > 1200) // about to blow
                for (int k = 0; k < 24; k++) {
                    double a = k * 0.26, d = (t - 1200) / 6.0 * (0.5 + k % 3 * 0.3);
                    int ex = tx - 8 + (int) (Math.cos(a) * d), ey = ty - 12 + (int) (Math.sin(a) * d);
                    g.fill(ex - 3, ey - 3, ex + 3, ey + 3, k % 2 == 0 ? 0xFFFFB02E : 0xFFFFFFFF);
                }
        }
    }

    // Loot chest that swings open for the winner
    static void chest(GuiGraphicsExtractor g, int cx, int y, long since) {
        int lift = (int) Math.max(0, Math.min(14, (since - 700) / 50));
        if (lift > 4)
            for (int k = -4; k <= 4; k++) g.fill(cx + k * 6 - 1, y - lift - 14 + Math.abs(k) * 2, cx + k * 6 + 1, y + 2, 0x60FFE27A);
        for (int x = -24; x < 24; x += 16) {
            block(g, "oak_planks", cx + x, y, 16, 20, 0, 16, 0xFFC08040);
            block(g, "oak_planks", cx + x, y - 10 - lift, 16, 9, 0, 9, 0xFFD89850);
        }
        if (lift > 4) g.fill(cx - 22, y - 3, cx + 22, y + 3, 0xFFFFD23F);
        g.fill(cx - 25, y - 1, cx + 25, y + 1, 0xFF3A2410);
        g.fill(cx - 3, y - 3, cx + 3, y + 7, 0xFFC8C8C8);
    }

    // A client-only player that wears the skin of the given name
    static class Actor extends RemotePlayer {
        final String ign;
        boolean gliding;
        Actor(ClientLevel level, String ign) {
            super(level, new GameProfile(UUID.nameUUIDFromBytes(ign.getBytes(StandardCharsets.UTF_8)), ign));
            this.ign = ign;
        }
        @Override
        public PlayerSkin getSkin() {
            return Minecraft.getInstance().playerSkinRenderCache()
                .getOrDefault(ResolvableProfile.createUnresolved(ign)).playerSkin();
        }
        @Override
        public boolean isFallFlying() { return gliding; }
        @Override
        public int getFallFlyingTicks() { return gliding ? 20 : 0; }
    }

    int modelLimit = 8; // /gw lowlag sets this to 0
    final Map<String, Actor> actors = new HashMap<>();

    // Draws a real 3D player with feet at (px, py). False means use the flat drawing instead
    boolean actor(GuiGraphicsExtractor g, String ign, int px, int py, int size, int lookX, int lookY, boolean gliding) {
        var level = Minecraft.getInstance().level;
        if (previewing || level == null || racers.size() > modelLimit) return false;
        Actor a = actors.get(ign);
        if (a == null || a.level() != level) {
            a = new Actor(level, ign);
            actors.put(ign, a);
        }
        a.gliding = gliding;
        a.setPose(gliding ? Pose.FALL_FLYING : Pose.STANDING);
        a.setItemSlot(EquipmentSlot.CHEST, gliding ? new ItemStack(Items.ELYTRA) : ItemStack.EMPTY);
        int mid = py - size, half = size * 2 + 8;
        InventoryScreen.extractEntityInInventoryFollowsMouse(g, px - half, mid - half, px + half, mid + half,
            size, 0.0625F, lookX, lookY, a);
        return true;
    }

    static boolean level() { return Minecraft.getInstance().level != null; }

    static final int[] CARS = {0xFFE8394A, 0xFFFF9A1F, 0xFF9B4DFF, 0xFF2FBF71, 0xFF2F8CFF, 0xFFFFD23F};

    // Back of a bumper car: seat and top deck (the driver is drawn after this)
    static void car(GuiGraphicsExtractor g, int px, int py, int i) {
        int c = CARS[i % 6];
        g.fill(px - 7, py - 15, px + 7, py - 10, shade(c, 0.65));
        for (int k = 0; k < 6; k++) g.fill(px - 8 - k / 2, py - 10 + k, px + 8 + k / 2, py - 9 + k, shade(c, 1.2));
    }

    static void carFront(GuiGraphicsExtractor g, int i) {
        int c = CARS[i % 6];
        g.fill(-11, -4, 11, 1, c);
        g.fill(-9, -3, 9, -2, 0x90FFFFFF);
        g.fill(-12, 1, 12, 3, 0xFF222222);
        g.fill(-9, -2, -6, 0, 0xFFFFF6B0);
        g.fill(6, -2, 9, 0, 0xFFFFF6B0);
    }

    // Clickable chat buttons: open chat (T) and click. You still type the amount yourself.
    void winnerButtons(String ign) {
        var p = Minecraft.getInstance().player;
        if (p == null) return;
        p.sendSystemMessage(Component.literal("§d[Events] §fWinner: ").append(head(ign))
            .append(Component.literal("  §a§l[PAY]").withStyle(st -> st.withClickEvent(new ClickEvent.SuggestCommand("/pay " + ign + " " + (money(prize) > 0 ? prize : "")))))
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
                } else if (n < 15) body(g, name, x + 8 + n++ * 13, cy + 46, true);
            }
            g.text(mc.font, leader + "  " + racers.getOrDefault(leader, 0) + "%", x + 6, y + 46, 0xFFFFFFFF);
        }
    }

    // Twitch: reads chat anonymously (no password), never sends messages there
    volatile Socket twitch;
    final Map<String, String> igns = new HashMap<>(); // Twitch user -> in-game name
    final Set<String> entered = new HashSet<>();
    static final Pattern IRC = Pattern.compile(":(\\w+)!\\S+ PRIVMSG #\\w+ :(.*)$");
    static final Pattern JOIN = Pattern.compile("(?i)^!(?:join|giveaway)\\s+(\\.?\\w{3,16})\\b.*");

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

    static void disc(GuiGraphicsExtractor g, int cx, int cy, int r, int colour) {
        for (int dy = -r; dy <= r; dy++) {
            int half = (int) Math.sqrt(r * r - dy * dy);
            g.fill(cx - half, cy + dy, cx + half, cy + dy + 1, colour);
        }
    }

    final char[][] board = new char[8][8]; // capitals are white
    boolean whiteTurn;
    String lastMove = "";

    // Normal piece moves; take the king to win (no castling or en passant)
    void move(String who, String text) {
        var names = new ArrayList<>(racers.keySet());
        Matcher m = Pattern.compile("^([a-h])([1-8])\\s?([a-h])([1-8])$").matcher(text);
        if (names.size() < 2 || !who.equals(names.get(whiteTurn ? 0 : 1)) || !m.find()) return;
        int c = m.group(1).charAt(0) - 'a', r = '8' - m.group(2).charAt(0);
        int tc = m.group(3).charAt(0) - 'a', tr = '8' - m.group(4).charAt(0);
        char piece = board[r][c], taken = board[tr][tc];
        if (piece == ' ' || Character.isUpperCase(piece) != whiteTurn) return;
        if (taken != ' ' && Character.isUpperCase(taken) == whiteTurn) return;
        if (!legal(Character.toLowerCase(piece), r, c, tr, tc)) return;
        board[tr][tc] = piece;
        board[r][c] = ' ';
        if (piece == 'P' && tr == 0) board[tr][tc] = 'Q';
        if (piece == 'p' && tr == 7) board[tr][tc] = 'q';
        lastMove = who + ": " + m.group(1) + m.group(2) + " to " + m.group(3) + m.group(4);
        whiteTurn = !whiteTurn;
        if (Character.toLowerCase(taken) == 'k') finish(who + " WINS!");
    }

    boolean legal(char type, int r, int c, int tr, int tc) {
        int dr = tr - r, dc = tc - c, ar = Math.abs(dr), ac = Math.abs(dc);
        if (ar + ac == 0) return false;
        if (type == 'n') return ar * ac == 2;
        if (type == 'k') return ar <= 1 && ac <= 1;
        if (type == 'p') {
            int forward = whiteTurn ? -1 : 1, home = whiteTurn ? 6 : 1;
            if (ac == 1) return dr == forward && board[tr][tc] != ' ';
            if (ac != 0 || board[tr][tc] != ' ') return false;
            return dr == forward || r == home && dr == 2 * forward && board[r + forward][c] == ' ';
        }
        boolean straight = dr == 0 || dc == 0, diagonal = ar == ac;
        if (type == 'r' && !straight || type == 'b' && !diagonal || type == 'q' && !straight && !diagonal) return false;
        for (int k = 1; k < Math.max(ar, ac); k++) // nothing may be in the way
            if (board[r + k * Integer.signum(dr)][c + k * Integer.signum(dc)] != ' ') return false;
        return true;
    }

    void chess(GuiGraphicsExtractor g, long now) {
        var mc = Minecraft.getInstance();
        var names = new ArrayList<>(racers.keySet());
        int size = Math.max(14, g.guiHeight() / 12), x = g.guiWidth() / 2 - size * 4, y = g.guiHeight() / 2 - size * 4;
        g.fill(x - 4, y - 4, x + size * 8 + 4, y + size * 8 + 4, edge());
        for (int r = 0; r < 8; r++) for (int c = 0; c < 8; c++) {
            int px = x + c * size, py = y + r * size;
            g.fill(px, py, px + size, py + size, (r + c) % 2 == 0 ? 0xE0EEEED2 : 0xE0769656);
            int i = "kqrbnp".indexOf(Character.toLowerCase(board[r][c]));
            if (i >= 0) bigText(g, "♚♛♜♝♞♟".substring(i, i + 1), px + size / 2, py + 2, (size - 3) / 9f,
                Character.isUpperCase(board[r][c]) ? 0xFFFFFFFF : 0xFF101010);
        }
        for (int i = 0; i < 8; i++) {
            g.text(mc.font, String.valueOf((char) ('a' + i)), x + i * size + size / 2 - 2, y + size * 8 + 6, 0xFFFFFFFF);
            g.text(mc.font, String.valueOf(8 - i), x - 12, y + i * size + size / 2 - 4, 0xFFFFFFFF);
        }
        for (int i = 0; i < 2; i++) { // white at the bottom, black at the top
            String label = (i == (whiteTurn ? 0 : 1) ? "§e▶ " : "") + (i == 0 ? "White: " : "Black: ") + names.get(i);
            g.text(mc.font, label, x, i == 0 ? y + size * 8 + 18 : y - 16, 0xFFFFFFFF);
        }
        g.text(mc.font, lastMove, x + size * 8 + 10, y + 4, 0xFFFFE27A);
    }

    // When the clock runs out, the most pieces' worth wins
    void endChess() {
        var names = new ArrayList<>(racers.keySet());
        if (names.size() < 2) { finish("Not enough players."); return; }
        int score = 0;
        for (char[] row : board) for (char p : row) {
            int i = "pnbrq".indexOf(Character.toLowerCase(p));
            if (i >= 0) score += (Character.isUpperCase(p) ? 1 : -1) * new int[] {1, 3, 3, 5, 9}[i];
        }
        finish(score == 0 ? "Draw!" : names.get(score > 0 ? 0 : 1) + " WINS!");
    }

    void enter(String ign) {
        if (mode == Mode.CHESS && racers.size() >= 2) return;
        if (racers.size() >= 100 || racers.putIfAbsent(ign, 0) != null) return;
        joinedAt.put(ign, System.currentTimeMillis());
        if (mode == Mode.CHESS && racers.size() == 2) end = System.currentTimeMillis() + 600_000;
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
            if ((joinGame || answerGame) && open && racers.size() < 100 && entered.add(user)) enter(m.group(1));
        } else if ((mode == Mode.GUESS || mode == Mode.SCRAMBLE || mode == Mode.CHESS) && igns.containsKey(user)) {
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
            g.fill(mid - half - 3, top - 3, mid + half + 3, top + 61, edge());
            g.fill(mid - half, top, mid + half, top + 58, inside());
            String won = prize.isEmpty() ? DECOR[theme] : DECOR[theme] + " " + prize + " " + DECOR[theme];
            g.text(mc.font, won, mid - mc.font.width(won) / 2, top + 44, 0xFFFFD23F);
            chest(g, mid, top + 92, now - (winnerUntil - 10_000));
            if (!actor(g, winner, mid, top + 30, 11, mid, top, false)) body(g, winner, mid - 4, top + 6, true);
            g.text(mc.font, text, mid - mc.font.width(text) / 2, top + 30, flash);
        }
        if (nowBal >= 0) {
            long diff = nowBal - startBal;
            String bal = "Balance " + fmt(nowBal) + "  " + (diff < 0 ? "§cLost " + fmt(-diff) : "§aGained " + fmt(diff));
            int bw = mc.font.width(bal) / 2 + 6, mid = g.guiWidth() / 2;
            g.fill(mid - bw - 1, 1, mid + bw + 1, 15, edge());
            g.fill(mid - bw, 2, mid + bw, 14, inside());
            g.text(mc.font, bal, mid - bw + 6, 4, 0xFFFFFFFF);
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
                feed.add(out + " is out");
                say(out + " is out!");
            }
        }

        boolean luck = mode == Mode.ELYTRA || mode == Mode.BOAT || mode == Mode.PIG || knockout() || mode == Mode.SWEEPER || mode == Mode.TUMBLE || mode == Mode.HILL;
        if (luck && over && now - lastStep > (mode == Mode.SWEEPER || knockout() ? 1500 : racing() && mode != Mode.RACE ? 350 : 700)) {
            lastStep = now;
            round();
        }

        if (over && (knockout() || mode == Mode.SWEEPER || mode == Mode.LAST)) { stage(g, now); return; }

        if (mode == Mode.CHESS) {
            if (over) { endChess(); return; }
            if (racers.size() >= 2) { chess(g, now); return; }
        }

        if (mode != Mode.NONE && mode != Mode.AUCTION && !over && mode != Mode.GUESS && mode != Mode.SCRAMBLE) { card(g, now); return; }

        if (over && racing()) { track(g, now); return; }
        boolean inHall = mode != Mode.NONE && mode != Mode.AUCTION && (over || mode == Mode.GUESS || mode == Mode.SCRAMBLE);
        if (inHall) { hall(g, now); crowd(g, now); }

        int w = 220, x = g.guiWidth() - w - 8, y = inHall ? 8 : 34, h = bridge ? 100 : 46 + racers.size() * 12;
        boolean listing = mode != Mode.NONE && mode != Mode.AUCTION
            && (!over || mode == Mode.GUESS || mode == Mode.SCRAMBLE);
        
        boolean scene = !listing && (mode == Mode.SWEEPER || mode == Mode.HILL || knockout());
        if (scene) h = 170;
        int gap = racers.isEmpty() ? 18 : Math.min(18, 180 / Math.min(10, racers.size())); // squeeze big lobbies
        if (!listing && !scene && !bridge) h = 52 + Math.min(10, racers.size()) * gap;
        int glow = java.awt.Color.HSBtoRGB((now % 4000) / 4000f, 0.6f, 1f);
        g.fill(x - 2, y - 2, x + w + 2, y, edge());
        g.fill(x - 2, y + h, x + w + 2, y + h + 2, edge());
        g.fill(x - 2, y, x, y + h, edge());
        g.fill(x + w, y, x + w + 2, y + h, edge());
        g.fill(x, y, x + w, y + h, inside());
        g.text(mc.font, mc.font.plainSubstrByWidth(title, w - 12), x + 6, y + 6, 0xFFFF8AD8);
        String line = !result.isEmpty() ? result
            : mode == Mode.AUCTION ? (leader.isEmpty() ? "Start: " + fmt(startBid) : leader + "  " + fmt(bid))
            : mode == Mode.RACE ? (over ? "GO!" : "Type 'join'  (" + racers.size() + "/100)")
            : mode == Mode.BRIDGE ? (!over ? "Type 'join'  (" + racers.size() + "/100)"
                : jumper < racers.size() ? "Jumping: " + new ArrayList<>(racers.keySet()).get(jumper) : "...")
            : mode == Mode.LAST ? (over ? racers.size() + " left" : "Type 'join'  (" + racers.size() + "/100)")
            : mode == Mode.SWEEPER || mode == Mode.TUMBLE || mode == Mode.HILL
                ? (!over ? "Type 'join'  (" + racers.size() + "/100)"
                : mode == Mode.HILL ? "On the hill: " + leader : mode == Mode.TUMBLE ? "RUN!" : "Jump! " + racers.size() + " left")
            : knockout() ? (over ? racers.size() + " left" : "Type 'join'  (" + racers.size() + "/100)")
            : "Answer in chat!";
        g.text(mc.font, line, x + 6, y + 20, 0xFFFFE27A);
        if (mode != Mode.NONE) g.text(mc.font, Math.max(0, (end - now + 999) / 1000) + "s", x + 6, y + 33, 0xFFFFFFFF);
        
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
        for (var e : racers.entrySet().stream().sorted((p, q) -> q.getValue() - p.getValue()).limit(10).toList()) {
            g.text(mc.font, mc.font.plainSubstrByWidth(e.getKey(), 70), x + 6, row, 0xFFFFFFFF);
            int px = x + 80 + Math.min(100, e.getValue()) * 125 / 100;
            g.fill(x + 80, row + 3, px, row + 5, glow);
            int hop = mode != Mode.NONE && (now / 150 + row / gap) % 2 == 0 ? 2 : 0;
            if (mode == Mode.ELYTRA) // wings
                for (int k = 0; k < 6; k++) g.fill(px - 2 - k, row + k - hop, px + 2, row + k + 1 - hop, 0xFFB0A8D8);
            body(g, e.getKey(), px, row - 4 - hop, mode != Mode.NONE);
            if (mode == Mode.TUMBLE) { // swinging hammers
                int hx = x + 140 + (int) (Math.sin(now / 250.0 + row) * 40);
                g.fill(hx, row, hx + 3, row + 8, 0xFFFF4D9A);
            }
            row += gap;
        }
    }

    static long money(String s) {
        Matcher m = Pattern.compile("^(\\d{1,12}(?:\\.\\d{1,3})?)([kmb]?)$").matcher(s.trim().toLowerCase());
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
    int copy(String text) {
        String s = prize.isEmpty() ? text : text + " Prize: " + prize;
        Minecraft.getInstance().keyboardHandler.setClipboard(s);
        return say("Announcement copied. Paste it in chat.");
    }
}
