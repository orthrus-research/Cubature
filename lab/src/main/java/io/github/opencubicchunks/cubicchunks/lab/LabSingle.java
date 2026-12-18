/*
 *  This file is part of Cubic Chunks Mod, licensed under the MIT License (MIT).
 *
 *  Copyright (c) 2026 Orthrus Research
 *
 *  Permission is hereby granted, free of charge, to any person obtaining a copy
 *  of this software and associated documentation files (the "Software"), to deal
 *  in the Software without restriction, including without limitation the rights
 *  to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 *  copies of the Software, and to permit persons to whom the Software is
 *  furnished to do so, subject to the following conditions:
 *
 *  The above copyright notice and this permission notice shall be included in
 *  all copies or substantial portions of the Software.
 *
 *  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 *  IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 *  FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 *  AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 *  LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 *  OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 *  THE SOFTWARE.
 */
package io.github.opencubicchunks.cubicchunks.lab;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.world.GameType;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Single player for the lab's steps: a client started with {@code -Dcubiclab.single=<plan file>} and no server to
 * join opens a world of its own from the title screen, and runs the plan's lines one after another on its own
 * integrated server. tools/kinds_single.py writes the plan from the tours a dedicated server plays, so the same
 * steps run on both.
 *
 * <p>A plan's lines:
 * <ul>
 * <li>{@code open <folder>}: opens the saved world of that folder, or makes it (creative, with commands, the
 * default world type), and waits until the player is in it;</li>
 * <li>{@code server <command>}: runs a command on the integrated server, as its console would;</li>
 * <li>{@code settle}: waits until the kinds proof has nothing left to do for a while;</li>
 * <li>{@code wait <ticks>};</li>
 * <li>{@code close}: saves and quits to the title screen, and waits until the integrated server has stopped (see
 * {@link #close});</li>
 * <li>{@code exit}: closes the game.</li>
 * </ul>
 * Each line that has run is logged as {@code CUBICLAB_SINGLE ran}; the end is {@code CUBICLAB_SINGLE done}, or
 * {@code CUBICLAB_SINGLE FAIL} with the line that did not end, after which the game closes too.
 */
public final class LabSingle {

    static final String PROPERTY = "cubiclab.single";
    private static final Logger LOG = LogManager.getLogger("cubiclab");
    /** A line that has not ended after this many client ticks fails the plan. */
    private static final int LIMIT = 6000;

    private final List<String> plan;
    private int line;
    private int waited;
    private int quiet;
    private int phase;
    private MinecraftServer closing;
    private boolean over;

    private LabSingle(List<String> plan) {
        this.plan = plan;
    }

    static void initialize() {
        String path = System.getProperty(PROPERTY);
        if (path == null) {
            return;
        }
        List<String> plan = new ArrayList<>();
        try {
            for (String text : Files.readAllLines(Paths.get(path), StandardCharsets.UTF_8)) {
                if (!text.trim().isEmpty() && !text.trim().startsWith("#")) {
                    plan.add(text.trim());
                }
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        MinecraftForge.EVENT_BUS.register(new LabSingle(plan));
        LOG.info("CUBICLAB_SINGLE plan of {} lines", plan.size());
    }

    @SubscribeEvent public void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || over) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        try {
            if (line >= plan.size()) {
                end(mc, null);
            } else if (waited++ > LIMIT) {
                end(mc, "line " + (line + 1) + " (" + plan.get(line) + ") did not end in " + LIMIT + " ticks; on screen "
                        + (mc.currentScreen == null ? "nothing" : mc.currentScreen.getClass().getName()));
            } else if (run(mc, plan.get(line))) {
                LOG.info("CUBICLAB_SINGLE ran {} ({} ticks)", plan.get(line), waited);
                line++;
                waited = quiet = phase = 0;
            }
        } catch (RuntimeException | Error failure) {
            LOG.error("CUBICLAB_SINGLE threw", failure);
            end(mc, "line " + (line + 1) + " (" + plan.get(line) + ") threw " + failure);
        }
    }

    private void end(Minecraft mc, String failure) {
        over = true;
        if (failure == null) {
            LOG.info("CUBICLAB_SINGLE done lines={}", line);
        } else {
            LOG.error("CUBICLAB_SINGLE FAIL {}", failure);
        }
        mc.shutdown();
    }

    /** One tick of a line; true once the line has ended. */
    private boolean run(Minecraft mc, String text) {
        String[] parts = text.split(" ", 2);
        String rest = parts.length > 1 ? parts[1] : "";
        switch (parts[0]) {
            case "open":
                return open(mc, rest);
            case "server":
                IntegratedServer server = mc.getIntegratedServer();
                if (server == null) {
                    throw new IllegalStateException("no world is open");
                }
                server.addScheduledTask(() -> LOG.info("CUBICLAB_SINGLE server '{}' gave {}", rest,
                        server.getCommandManager().executeCommand(server, rest)));
                return true;
            case "settle":
                if (waited < 40 || LabKinds.pending()) {
                    quiet = 0;
                    return false;
                }
                return ++quiet >= 60;
            case "wait":
                return waited >= Integer.parseInt(rest);
            case "close":
                return close(mc);
            case "exit":
                end(mc, null);
                return false;
            default:
                throw new IllegalArgumentException("not a line of a plan: " + text);
        }
    }

    private boolean open(Minecraft mc, String folder) {
        if (phase == 0) {
            if (!(mc.currentScreen instanceof GuiMainMenu) || mc.world != null || mc.getIntegratedServer() != null
                    || waited < 20) {
                return false;
            }
            boolean saved = mc.getSaveLoader().getWorldInfo(folder) != null;
            WorldSettings settings = null;
            if (!saved) {
                settings = new WorldSettings(Long.getLong("cubiclab.singleSeed", 8675309L), GameType.CREATIVE, false, false,
                        WorldType.DEFAULT);
                settings.enableCommands();
            }
            LOG.info("CUBICLAB_SINGLE opening {} ({})", folder, saved ? "saved before" : "new");
            phase = 1;
            mc.launchIntegratedServer(folder, folder, settings);
            return false;
        }
        if (mc.player == null || mc.world == null || mc.getIntegratedServer() == null || mc.currentScreen != null) {
            quiet = 0;
            return false;
        }
        return ++quiet >= 40;
    }

    /**
     * Saves and quits to the title screen, through {@code Minecraft.loadWorld(null)}: what the game itself calls when
     * its window is closed over a world. The game menu's "Save and Quit to Title" first closes the player's
     * connection ({@code sendQuittingDisconnectingPacket}) and then calls the same. This does not: a plan has no pause
     * screen open, and the two calls together, made while the game is not paused, can leave it hung, and did in this
     * plan's first run. An integrated server that is not paused stops by itself when its owner's connection closes,
     * and {@code IntegratedServer.initiateShutdown} then waits for a task it gave a server that will run no more
     * tasks. From the menu the server is paused: it runs its tasks and handles no connection, so the menu does not
     * meet this.
     */
    private boolean close(Minecraft mc) {
        if (phase == 0) {
            closing = mc.getIntegratedServer();
            if (closing == null || mc.world == null) {
                throw new IllegalStateException("no world is open");
            }
            phase = 1;
            mc.loadWorld((WorldClient) null);
            mc.displayGuiScreen(new GuiMainMenu());
            return false;
        }
        if (!closing.isServerStopped()) {
            return false;
        }
        if (++quiet < 20) {
            return false;
        }
        closing = null;
        return true;
    }
}
