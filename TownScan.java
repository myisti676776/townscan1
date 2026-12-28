import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class TownScan implements ClientModInitializer {
    private static final Pattern TOWN = Pattern.compile("^\\s*(.+?) - \\((\\d+)\\)");
    private static final Pattern PAGE = Pattern.compile("Page (\\d+) of (\\d+)");
    private static final Pattern PERM = Pattern.compile(
            "Perm: Build=(\\S{4}) Destroy=(\\S{4}) Switch=(\\S{4}) ItemUse=(\\S{4})");
    private static final int DELAY = 40;    // ticks between commands (2 seconds)
    private static final int TIMEOUT = 200; // give up on a reply after 10 seconds

    private final ArrayDeque<String> towns = new ArrayDeque<>();
    private final Path file = FabricLoader.getInstance().getGameDir().resolve("townscan.txt");
    private boolean running;
    private String waitingTown;
    private boolean waitingPage;
    private int page, lastPage, ticks, checked, flagged, skipped;

    @Override
    public void onInitializeClient() {
        ClientSendMessageEvents.ALLOW_COMMAND.register(command -> {
            String[] args = command.trim().split(" ");
            if (!args[0].equals("townscan")) return true;
            if (args.length > 1 && args[1].equals("stop")) {
                running = false;
                say("Stopped on page " + page + ". Resume with /townscan " + Math.max(page, 1));
            } else {
                start(args.length > 1 ? args[1] : "1");
            }
            return false; // never sent to the server
        });

        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!running || overlay) return;
            for (String line : message.getString().replaceAll("§.", "").split("\n")) read(line);
        });

        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void start(String from) {
        try {
            page = Math.max(Integer.parseInt(from), 1) - 1;
        } catch (NumberFormatException e) {
            say("Use: /townscan, /townscan <page> or /townscan stop");
            return;
        }
        towns.clear();
        waitingTown = null;
        waitingPage = false;
        lastPage = Integer.MAX_VALUE;
        ticks = checked = flagged = skipped = 0;
        running = true;
        say("Scanning. Results are saved to townscan.txt");
    }

    private void read(String line) {
        Matcher m;
        if (waitingPage) {
            if ((m = PAGE.matcher(line)).find()) {
                page = Integer.parseInt(m.group(1));
                lastPage = Integer.parseInt(m.group(2));
                waitingPage = false;
                ticks = 0;
            } else if ((m = TOWN.matcher(line)).find()) {
                towns.add(m.group(1).trim().replace(' ', '_'));
            }
        } else if (waitingTown != null && (m = PERM.matcher(line)).find()) {
            checked++;
            String all = m.group(1) + m.group(2) + m.group(3) + m.group(4);
            if (!all.equals("----------------")) {
                flagged++;
                String result = waitingTown + "  build=" + m.group(1) + " destroy=" + m.group(2)
                        + " switch=" + m.group(3) + " itemuse=" + m.group(4);
                say(result);
                save(result);
            }
            waitingTown = null;
            ticks = 0;
        }
    }

    private void tick(Minecraft client) {
        if (!running) return;
        if (client.player == null) {
            running = false;
            return;
        }
        ticks++;
        if (waitingPage || waitingTown != null) {
            if (ticks < TIMEOUT) return;
            if (waitingPage) {
                running = false;
                say("No reply to /town list. Resume with /townscan " + (page + 1));
                return;
            }
            skipped++;
            save("NO REPLY: " + waitingTown);
            waitingTown = null;
        }
        if (ticks < DELAY) return;
        ticks = 0;

        if (!towns.isEmpty()) {
            waitingTown = towns.poll();
            client.player.connection.sendCommand("town " + waitingTown);
        } else if (page < lastPage) {
            waitingPage = true;
            client.player.connection.sendCommand("town list " + (page + 1));
        } else {
            running = false;
            say("Done. " + flagged + " of " + checked + " towns have perms on, " + skipped + " had no reply.");
        }
    }

    private void say(String text) {
        Minecraft client = Minecraft.getInstance();
        if (client.player != null) client.player.sendSystemMessage(Component.literal("[TownScan] " + text));
    }

    private void save(String text) {
        try {
            Files.writeString(file, text + System.lineSeparator(),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            say("Could not write townscan.txt");
        }
    }
}
