package io.github.opencubicchunks.cubicchunks.core.server;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import io.github.opencubicchunks.cubicchunks.api.util.Coords;
import io.github.opencubicchunks.cubicchunks.api.world.ICube;
import io.github.opencubicchunks.cubicchunks.api.world.ICubeProviderServer.Requirement;
import io.github.opencubicchunks.cubicchunks.api.world.IColumn;
import io.github.opencubicchunks.cubicchunks.api.world.IHeightMap;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.ICubicWorldInternal;
import io.github.opencubicchunks.cubicchunks.core.server.chunkio.ICubeIO;
import io.github.opencubicchunks.cubicchunks.core.util.ticket.ITicket;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import io.github.opencubicchunks.cubicchunks.lab.LabData;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Phase 6.0 probe: what a cube saved apart from its column does in play after an unclean stop.
 *
 * <p>A site is a stone room on the surface of one column: a 5x5 ring of walls four blocks high on a stone floor, with
 * or without a 5x5 roof. A change builds the roof (BUILD), digs it out (DIG), or generates a column never saved before
 * (NEW). In the forced trial the probe turns saving off ({@code save-off}), makes every change, and then saves for
 * each site exactly what its case names: its changed cubes, its column, both or neither, and flushes. In a natural
 * trial saving stays on and each site's change falls at a random tick of the window; the ordinary autosave decides
 * what reaches the disk. An unload trial is a natural one in which each site, once changed, is let go, as a player
 * walking away lets it go: its cubes unload and save one by one, and its column saves only once they all have. Either
 * way the probe then writes {@code ready.json}, and the controller kills the server.
 *
 * <p>The inspection, in a new server on the same world, loads each site's cubes as play would, lets the world settle,
 * and compares the column's height map with the blocks, and the sky light, rain and darkness inside each room with
 * what its blocks call for. Every cube of a site's column and its neighbours is held by a ticket for the whole run
 * (until an unload trial lets the site go), so no unload saves a cube or a column behind the probe's back.
 */
public final class LabUnitMismatch {
    public static LabUnitMismatch active;

    private enum Change { NONE, BUILD, DIG, NEW }

    private static final int SETTLE_TICKS = 60;
    private static final int INSPECT_SETTLE_TICKS = 100;
    private static final int CLEAR_HEIGHT = 12;
    private static final int SCAN_ABOVE = 40;
    private static final int SCAN_BELOW = 24;
    private static final int NEW_OFFSET_COLUMNS = 256;

    private final MinecraftServer server;
    private final WorldServer world;
    private final CubeProviderServer provider;
    private final ICubeIO io;
    private final Path root;
    private final String id;
    private final String mode;
    private final String label;
    private final int window;
    private final List<Site> sites = new ArrayList<>();
    private final ITicket hold = () -> false;
    private final List<Cube> held = new ArrayList<>();
    private final Map<String, Object> out = new LinkedHashMap<>();
    private int tick;
    private int stage;
    private int stageTick;
    private boolean done;

    static final class Site {
        String name;
        String change;
        /** forced: cubes, column, both or neither; natural: autosave. */
        String saved;
        int columnX, columnZ;
        int ground;
        boolean roofAtBaseline;
        int changeTick = -1;
        List<List<Integer>> savedCubes = new ArrayList<>();
        boolean columnSaved;
        boolean columnExistedBefore;
        boolean released;
        Map<String, Object> beforeCrash;
    }

    private LabUnitMismatch(MinecraftServer server, String id, String mode, String label, int window) {
        if (!id.matches("[a-z0-9-]{1,48}")) throw new IllegalArgumentException("Invalid unit probe id");
        this.server = server;
        this.world = server.getWorld(0);
        this.provider = (CubeProviderServer) world.getChunkProvider();
        this.io = provider.getCubeIO();
        this.root = server.getFile("cubiclab-unit-mismatch").toPath().resolve(id);
        this.id = id;
        this.mode = mode;
        this.label = label;
        this.window = window;
    }

    /** cubiclab unit-mismatch &lt;id&gt; forced|natural|unload &lt;seed&gt; &lt;window ticks&gt; &lt;natural sites&gt; &lt;trial&gt; */
    public static void start(MinecraftServer server, String id, String mode, long seed, int window, int count, int trial)
            throws IOException {
        if (active != null) throw new IllegalStateException("A unit probe is active");
        if (!mode.equals("forced") && !mode.equals("natural") && !mode.equals("unload"))
            throw new IllegalArgumentException("forced, natural or unload");
        if (window < 1 || window > 72000 || count < 1 || count > 64 || trial < 0 || trial > 64)
            throw new IllegalArgumentException("Window, site count or trial out of range");
        LabUnitMismatch probe = new LabUnitMismatch(server, id, mode, null, window);
        if (Files.exists(probe.root)) throw new IOException("Unit probe fixture exists; use a new id");
        Files.createDirectories(probe.root);
        BlockPos spawn = probe.world.getSpawnPoint();
        int sx = Coords.blockToCube(spawn.getX()), sz = Coords.blockToCube(spawn.getZ());
        Random random = new Random(seed);
        if (mode.equals("forced")) {
            String[][] cases = {
                    {"build-control", "BUILD", "both"}, {"build-cube-only", "BUILD", "cubes"},
                    {"build-column-only", "BUILD", "column"}, {"dig-control", "DIG", "both"},
                    {"dig-column-only", "DIG", "column"}, {"dig-cube-only", "DIG", "cubes"},
                    {"untouched", "NONE", "neither"}, {"new-control", "NEW", "both"},
                    {"new-cube-only", "NEW", "cubes"}, {"new-column-only", "NEW", "column"}};
            for (int i = 0; i < cases.length; i++) {
                Site site = new Site();
                site.name = cases[i][0];
                site.change = cases[i][1];
                site.saved = cases[i][2];
                boolean fresh = site.change.equals("NEW");
                site.columnX = sx + 3 * i + (fresh ? NEW_OFFSET_COLUMNS : 0);
                site.columnZ = sz - 12 + (fresh ? NEW_OFFSET_COLUMNS : 0);
                site.roofAtBaseline = !site.change.equals("BUILD");
                probe.sites.add(site);
            }
        } else {
            for (int i = 0; i < count; i++) {
                Site site = new Site();
                site.change = i % 2 == 0 ? "BUILD" : "DIG";
                site.name = mode + "-" + trial + "-" + i;
                site.saved = mode.equals("unload") ? "unload" : "autosave";
                site.columnX = sx + 3 * (i % 8);
                // An unload trial's sites lie beyond the spawn area the server keeps loaded.
                site.columnZ = sz + (mode.equals("unload") ? 24 : 6) + 3 * (i / 8) + 9 * trial;
                site.roofAtBaseline = site.change.equals("DIG");
                site.changeTick = random.nextInt(window);
                probe.sites.add(site);
            }
        }
        probe.out.put("schema", 1);
        probe.out.put("id", id);
        probe.out.put("mode", mode);
        probe.out.put("seed", seed);
        probe.out.put("windowTicks", window);
        probe.out.put("trial", trial);
        probe.out.put("runtime", LabData.runtime());
        active = probe;
    }

    /** cubiclab unit-inspect &lt;id&gt; &lt;label&gt;: loads the sites of ready.json and measures them after settling. */
    public static void inspect(MinecraftServer server, String id, String label) throws IOException {
        if (active != null) throw new IllegalStateException("A unit probe is active");
        if (!label.matches("[a-z0-9-]{1,24}")) throw new IllegalArgumentException("Invalid label");
        LabUnitMismatch probe = new LabUnitMismatch(server, id, "inspect", label, 0);
        Path ready = probe.root.resolve("ready.json");
        if (!Files.isRegularFile(ready)) throw new IOException("No ready.json for " + id);
        if (Files.exists(probe.root.resolve("inspect-" + label + ".json"))) throw new IOException("Label used");
        Map<String, Object> record = new Gson().fromJson(new String(Files.readAllBytes(ready), StandardCharsets.UTF_8),
                new TypeToken<Map<String, Object>>() {}.getType());
        List<Site> sites = new Gson().fromJson(new Gson().toJson(record.get("sites")),
                new TypeToken<List<Site>>() {}.getType());
        probe.sites.addAll(sites);
        probe.out.put("schema", 1);
        probe.out.put("id", id);
        probe.out.put("label", label);
        probe.out.put("runtime", LabData.runtime());
        active = probe;
    }

    /** One server tick; true once the probe has finished and written its record. */
    public static void tickActive() {
        LabUnitMismatch probe = active;
        if (probe == null) return;
        try {
            probe.tick();
        } catch (Exception | Error failure) {
            active = null;
            probe.releaseTickets();
            probe.server.sendMessage(new TextComponentString("CUBICLAB_UNIT_RESULT id=" + probe.id + " FAIL " + failure));
            return;
        }
        if (probe.done) active = null;
    }

    public static void stopping() {
        LabUnitMismatch probe = active;
        active = null;
        if (probe != null) probe.releaseTickets();
    }

    private void tick() throws IOException {
        tick++;
        if (mode.equals("inspect")) {
            tickInspect();
        } else if (mode.equals("forced")) {
            tickForced();
        } else {
            tickNatural();
        }
    }

    // ----- crash side -----

    private void tickForced() throws IOException {
        switch (stage) {
            case 0:
                for (Site site : sites) {
                    if (site.change.equals("NEW")) {
                        site.columnExistedBefore = io.columnExists(site.columnX, site.columnZ);
                        if (site.columnExistedBefore) throw new IllegalStateException(site.name + " column already saved");
                    } else {
                        prepare(site);
                    }
                }
                next();
                break;
            case 1:
                if (stageTick() < SETTLE_TICKS) break;
                baselineSave();
                if (server.getCommandManager().executeCommand(server, "save-off") != 1 || !world.disableLevelSaving)
                    throw new IllegalStateException("save-off failed");
                out.put("savingTurnedOffAtTick", tick);
                for (Site site : sites) {
                    if (site.change.equals("NEW")) generate(site);
                    else if (!site.change.equals("NONE")) applyChange(site);
                    site.changeTick = tick;
                }
                next();
                break;
            case 2:
                holdNeighbourhoods();
                if (stageTick() < SETTLE_TICKS) break;
                drainLight();
                for (Site site : sites) {
                    site.beforeCrash = measure(site);
                    saveForced(site);
                }
                io.flush();
                writeReady();
                break;
            default:
                break;
        }
    }

    private void tickNatural() throws IOException {
        switch (stage) {
            case 0:
                for (Site site : sites) prepare(site);
                next();
                break;
            case 1:
                if (stageTick() < SETTLE_TICKS) break;
                baselineSave();
                if (world.disableLevelSaving) throw new IllegalStateException("Saving is off before a natural trial");
                for (Site site : sites) site.changeTick += tick + 1;
                out.put("windowStartTick", tick + 1);
                next();
                break;
            case 2:
                holdNeighbourhoods();
                for (Site site : sites) if (site.changeTick == tick) applyChange(site);
                if (stageTick() < window) break;
                for (Site site : sites) site.beforeCrash = measure(site);
                writeReady();
                break;
            default:
                break;
        }
    }

    private void prepare(Site site) {
        loadRange(site, 0, -4, 12);
        Chunk column = provider.getLoadedColumn(site.columnX, site.columnZ);
        int top = ((IColumn) column).getOpacityIndex().getTopBlockY(7, 7);
        if (top == Coords.NO_HEIGHT || top < -64 || top > 300) throw new IllegalStateException(site.name + " surface " + top);
        site.ground = top;
        loadRange(site, 1, Coords.blockToCube(top - SCAN_BELOW), Coords.blockToCube(top + SCAN_ABOVE));
        int x0 = site.columnX * 16, z0 = site.columnZ * 16, g = site.ground;
        for (int x = 4; x <= 10; x++) {
            for (int z = 4; z <= 10; z++) {
                set(x0 + x, g, z0 + z, Blocks.STONE.getDefaultState());
                for (int y = g + 1; y <= g + CLEAR_HEIGHT; y++) set(x0 + x, y, z0 + z, Blocks.AIR.getDefaultState());
            }
        }
        for (int x = 5; x <= 9; x++) {
            for (int z = 5; z <= 9; z++) {
                boolean wall = x == 5 || x == 9 || z == 5 || z == 9;
                if (wall) for (int y = g + 1; y <= g + 4; y++) set(x0 + x, y, z0 + z, Blocks.STONE.getDefaultState());
                if (site.roofAtBaseline) set(x0 + x, g + 5, z0 + z, Blocks.STONE.getDefaultState());
            }
        }
        holdNeighbourhood(site);
    }

    private void generate(Site site) {
        loadRange(site, 1, -4, 12);
        Chunk column = provider.getLoadedColumn(site.columnX, site.columnZ);
        int top = ((IColumn) column).getOpacityIndex().getTopBlockY(7, 7);
        if (top == Coords.NO_HEIGHT) throw new IllegalStateException(site.name + " generated no surface");
        site.ground = top;
        loadRange(site, 1, Coords.blockToCube(top - SCAN_BELOW), Coords.blockToCube(top + SCAN_ABOVE));
        holdNeighbourhood(site);
    }

    private void applyChange(Site site) {
        boolean roof = site.change.equals("BUILD");
        int x0 = site.columnX * 16, z0 = site.columnZ * 16;
        for (int x = 5; x <= 9; x++)
            for (int z = 5; z <= 9; z++)
                set(x0 + x, site.ground + 5, z0 + z, roof ? Blocks.STONE.getDefaultState() : Blocks.AIR.getDefaultState());
        if (!mode.equals("forced")) site.changeTick = tick;
        if (mode.equals("unload")) release(site);
    }

    private void set(int x, int y, int z, IBlockState state) {
        world.setBlockState(new BlockPos(x, y, z), state, 2);
    }

    /** Loads the cubes of a site's column, with its neighbours' when radius is 1, for cube y in [minY, maxY]. */
    private void loadRange(Site site, int radius, int minY, int maxY) {
        for (int dx = -radius; dx <= radius; dx++)
            for (int dz = -radius; dz <= radius; dz++)
                for (int y = minY; y <= maxY; y++)
                    if (provider.getCube(site.columnX + dx, y, site.columnZ + dz, Requirement.LIGHT) == null)
                        throw new IllegalStateException("Cube did not load for " + site.name);
    }

    private void holdNeighbourhoods() {
        for (Site site : sites) holdNeighbourhood(site);
    }

    private void holdNeighbourhood(Site site) {
        if (site.released) return;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Chunk column = provider.getLoadedColumn(site.columnX + dx, site.columnZ + dz);
                if (column == null) continue;
                for (ICube cube : ((IColumn) column).getLoadedCubes()) {
                    Cube c = (Cube) cube;
                    if (!c.getTickets().contains(hold)) {
                        c.getTickets().add(hold);
                        held.add(c);
                    }
                }
            }
        }
    }

    /** Lets a site's cubes go, so that the server unloads them, and then its column, as it would anywhere. */
    private void release(Site site) {
        site.released = true;
        for (java.util.Iterator<Cube> it = held.iterator(); it.hasNext(); ) {
            Cube cube = it.next();
            if (Math.abs(cube.getX() - site.columnX) <= 1 && Math.abs(cube.getZ() - site.columnZ) <= 1) {
                cube.getTickets().remove(hold);
                it.remove();
            }
        }
    }

    private void releaseTickets() {
        for (Cube cube : held) cube.getTickets().remove(hold);
        held.clear();
    }

    private void baselineSave() throws IOException {
        if (server.getCommandManager().executeCommand(server, "save-all flush") != 1)
            throw new IOException("Baseline save failed");
        drainLight();
        provider.saveChunks(true);
        io.flush();
        for (Site site : sites) {
            if (site.change.equals("NEW")) continue;
            Chunk column = provider.getLoadedColumn(site.columnX, site.columnZ);
            if (column.needsSaving(false)) throw new IllegalStateException(site.name + " column dirty after baseline");
            for (ICube cube : ((IColumn) column).getLoadedCubes())
                if (((Cube) cube).needsSaving()) throw new IllegalStateException(site.name + " cube dirty after baseline");
        }
        out.put("baselineSavedAtTick", tick);
    }

    private void saveForced(Site site) {
        Chunk column = provider.getLoadedColumn(site.columnX, site.columnZ);
        boolean cubes = site.saved.equals("cubes") || site.saved.equals("both");
        boolean col = site.saved.equals("column") || site.saved.equals("both");
        if (cubes) {
            for (ICube cube : ((IColumn) column).getLoadedCubes()) {
                Cube c = (Cube) cube;
                if (c.needsSaving() || site.change.equals("NEW")) {
                    io.saveCube(c);
                    site.savedCubes.add(Arrays.asList(c.getX(), c.getY(), c.getZ()));
                }
            }
        }
        if (col) {
            io.saveColumn(column);
            site.columnSaved = true;
        }
    }

    private void writeReady() {
        out.put("readyAtTick", tick);
        out.put("worldTime", world.getTotalWorldTime());
        List<Object> list = new ArrayList<>();
        for (Site site : sites) list.add(site);
        out.put("sites", list);
        out.put("pendingCubeWritesAtReady", io.getPendingCubeCount());
        out.put("pendingColumnWritesAtReady", io.getPendingColumnCount());
        LabData.write(root.resolve("ready.json"), out);
        server.sendMessage(new TextComponentString("CUBICLAB_UNIT_READY id=" + id));
        stage = 99;
        // The controller kills the server now; the probe stays active so nothing else runs.
    }

    // ----- inspection side -----

    private void tickInspect() {
        if (stage == 0) {
            for (Site site : sites) {
                site.released = false;
                site.columnExistedBefore = io.columnExists(site.columnX, site.columnZ);
                loadRange(site, 1, Coords.blockToCube(site.ground - SCAN_BELOW), Coords.blockToCube(site.ground + SCAN_ABOVE));
                holdNeighbourhood(site);
            }
            next();
            return;
        }
        holdNeighbourhoods();
        if (stageTick() < INSPECT_SETTLE_TICKS) return;
        drainLight();
        List<Object> results = new ArrayList<>();
        int harmed = 0;
        for (Site site : sites) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", site.name);
            row.put("change", site.change);
            row.put("saved", site.saved);
            row.put("changeTick", site.changeTick);
            row.put("columnOnDisk", site.columnExistedBefore);
            Map<String, Object> after = measure(site);
            row.put("after", after);
            row.put("beforeCrash", site.beforeCrash);
            if (Boolean.TRUE.equals(after.get("harmed"))) harmed++;
            results.add(row);
        }
        out.put("inspectedAtTick", tick);
        out.put("sites", results);
        out.put("harmedSites", harmed);
        // Design F: cubes this server tracked again as they loaded, since their column did not record them.
        out.put("surfaceHeals", Cube.surfaceHeals());
        out.put("surfaceHealNanos", Cube.surfaceHealNanos());
        releaseTickets();
        LabData.write(root.resolve("inspect-" + label + ".json"), out);
        server.sendMessage(new TextComponentString("CUBICLAB_UNIT_INSPECTED id=" + id + " label=" + label + " PASS harmed=" + harmed));
        done = true;
    }

    /** The site's height map against its blocks, and for a room, the light, rain and darkness inside it. */
    private Map<String, Object> measure(Site site) {
        Chunk column = provider.getLoadedColumn(site.columnX, site.columnZ);
        if (column == null) {
            Map<String, Object> unloaded = new LinkedHashMap<>();
            unloaded.put("columnLoaded", false);
            unloaded.put("harmed", false);
            return unloaded;
        }
        IHeightMap heights = ((IColumn) column).getOpacityIndex();
        int x0 = site.columnX * 16, z0 = site.columnZ * 16, g = site.ground;
        boolean room = !site.change.equals("NEW");
        int from = room ? 5 : 0, to = room ? 9 : 15;
        int cells = 0, wrong = 0, sumDiff = 0, maxDiff = 0, precipitationWrong = 0, skyAboveTopWrong = 0;
        List<Map<String, Object>> wrongCells = new ArrayList<>();
        for (int x = from; x <= to; x++) {
            for (int z = from; z <= to; z++) {
                cells++;
                int map = heights.getTopBlockY(x, z);
                int truth = scanTop(x0 + x, z0 + z, g + SCAN_ABOVE, g - SCAN_BELOW);
                int precipitation = world.getPrecipitationHeight(new BlockPos(x0 + x, 0, z0 + z)).getY();
                if (precipitation != truth + 1) precipitationWrong++;
                if (!room && world.getLightFor(EnumSkyBlock.SKY, new BlockPos(x0 + x, truth + 1, z0 + z)) != 15) skyAboveTopWrong++;
                if (map != truth) {
                    wrong++;
                    int diff = map == Coords.NO_HEIGHT ? 9999 : Math.abs(map - truth);
                    sumDiff += Math.min(diff, 9999);
                    maxDiff = Math.max(maxDiff, diff);
                    if (wrongCells.size() < 16) {
                        Map<String, Object> cell = new LinkedHashMap<>();
                        cell.put("x", x0 + x);
                        cell.put("z", z0 + z);
                        cell.put("heightMap", map == Coords.NO_HEIGHT ? null : map);
                        cell.put("blocks", truth);
                        wrongCells.add(cell);
                    }
                }
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cells", cells);
        result.put("heightMapWrongCells", wrong);
        result.put("heightMapMeanAbsError", cells == 0 ? 0 : sumDiff / (double) cells);
        result.put("heightMapMaxError", maxDiff);
        result.put("precipitationWrongCells", precipitationWrong);
        if (!room) result.put("skyBelowFifteenAboveTopCells", skyAboveTopWrong);
        result.put("wrongCellSample", wrongCells);
        boolean harmed = wrong > 0 || precipitationWrong > 0;
        if (room) {
            boolean roof = world.getBlockState(new BlockPos(x0 + 7, g + 5, z0 + 7)).getBlock() == Blocks.STONE;
            result.put("roofInBlocks", roof);
            int skyWrong = 0, rainWrong = 0, darkWrong = 0;
            List<Integer> sky = new ArrayList<>();
            for (int x = 6; x <= 8; x++) {
                for (int z = 6; z <= 8; z++) {
                    BlockPos pos = new BlockPos(x0 + x, g + 1, z0 + z);
                    int s = world.getLightFor(EnumSkyBlock.SKY, pos);
                    int b = world.getLightFor(EnumSkyBlock.BLOCK, pos);
                    sky.add(s);
                    if (s != (roof ? 0 : 15)) skyWrong++;
                    boolean rain = world.getPrecipitationHeight(pos).getY() <= pos.getY();
                    if (rain == roof) rainWrong++;
                    // Hostile mobs spawn at a combined light of 7 or less (the night's sky light is 4).
                    boolean darkByDay = Math.max(s, b) <= 7;
                    if (darkByDay != roof) darkWrong++;
                }
            }
            result.put("interiorSkyLight", sky);
            result.put("interiorSkyLightWrong", skyWrong);
            result.put("interiorRainWrong", rainWrong);
            result.put("interiorDarknessWrong", darkWrong);
            harmed |= skyWrong > 0 || rainWrong > 0;
        }
        List<Object> tracked = new ArrayList<>();
        for (ICube cube : ((IColumn) column).getLoadedCubes()) {
            if (!((Cube) cube).isSurfaceTracked()) tracked.add(cube.getY());
        }
        result.put("untrackedCubeYs", tracked);
        result.put("harmed", harmed);
        return result;
    }

    private int scanTop(int x, int z, int high, int low) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = high; y >= low; y--) {
            pos.setPos(x, y, z);
            if (world.getBlockState(pos).getLightOpacity(world, pos) != 0) return y;
        }
        return Coords.NO_HEIGHT;
    }

    private void drainLight() {
        ((ICubicWorldInternal) world).getLightingManager().processUpdates();
    }

    private void next() {
        stage++;
        stageTick = tick;
    }

    private int stageTick() {
        return tick - stageTick;
    }
}
