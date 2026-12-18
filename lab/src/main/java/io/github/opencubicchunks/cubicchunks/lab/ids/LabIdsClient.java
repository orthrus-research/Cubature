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
package io.github.opencubicchunks.cubicchunks.lab.ids;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.github.opencubicchunks.cubicchunks.api.client.CubeSource;
import io.github.opencubicchunks.cubicchunks.api.client.ICubeSource;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.ModelResourceLocation;
import net.minecraft.client.renderer.block.statemap.IStateMapper;
import net.minecraft.entity.item.EntityFallingBlock;
import net.minecraft.inventory.ClickType;
import net.minecraft.item.EnumDyeColor;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.CraftingManager;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.network.play.client.CPacketPlaceRecipe;
import net.minecraft.network.play.server.SPacketConfirmTransaction;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.ScreenShotHelper;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.client.event.ModelRegistryEvent;
import net.minecraftforge.client.model.ModelLoader;
import net.minecraftforge.event.entity.EntityJoinWorldEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.common.network.FMLNetworkEvent;
import net.minecraftforge.fml.relauncher.Side;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * The client half of the id filler. Every filler and probe borrows a model the game already has, so that tens of
 * thousands of blocks and items with no model files of their own load without a failure logged for each: a filler
 * is cobblestone, each of the probe's 16 states is the wool of its number's colour, and the falling block is gold,
 * so that a picture shows whether a renderer read a probe's state number whole. It logs
 * each falling block the server spawns and each answer the server gives to a click, and does what the server asks
 * ({@link LabIdsCommand}): reads its own world and player back, or sends what a player's hands would.
 */
@Mod.EventBusSubscriber(value = Side.CLIENT, modid = LabIds.MODID)
public final class LabIdsClient {
    private static final ModelResourceLocation BLOCK = new ModelResourceLocation("minecraft:cobblestone", "normal");
    private static final ModelResourceLocation ITEM = new ModelResourceLocation("minecraft:stick", "inventory");
    private static final ModelResourceLocation FALLING = new ModelResourceLocation("minecraft:gold_block", "normal");
    /** How long a screenshot waits for a view that does not settle, and for one with no cube source to ask. */
    private static final int SHOT_LIMIT_TICKS = 600, SHOT_PLAIN_TICKS = 100, SHOT_QUIET_TICKS = 20;

    /** The screenshot asked for and not taken yet: its tag, its name, the states to read back, and its wait so far. */
    private static String shotTag, shotName;
    private static BlockPos shotFrom;
    private static int shotCount, shotWaited;

    static {
        LabIds.client = text -> Minecraft.getMinecraft().addScheduledTask(() -> act(text));
    }

    private LabIdsClient() {
    }

    @SubscribeEvent public static void models(ModelRegistryEvent event) {
        if (!LabIds.ACTIVE) return;
        IStateMapper borrowed = block -> {
            Map<IBlockState, ModelResourceLocation> models = new HashMap<>();
            for (IBlockState state : block.getBlockState().getValidStates()) {
                ModelResourceLocation model = BLOCK;
                if (block == LabIds.probeBlock) {
                    model = new ModelResourceLocation("minecraft:"
                            + EnumDyeColor.byMetadata(block.getMetaFromState(state)).getName() + "_wool", "normal");
                } else if (block == LabIds.fallingBlock) {
                    model = FALLING;
                }
                models.put(state, model);
            }
            return models;
        };
        int blocks = 0, items = 0;
        for (Block block : Block.REGISTRY) {
            if (!LabIds.MODID.equals(block.getRegistryName().getNamespace())) continue;
            ModelLoader.setCustomStateMapper(block, borrowed);
            blocks++;
        }
        for (Item item : Item.REGISTRY) {
            if (!LabIds.MODID.equals(item.getRegistryName().getNamespace())) continue;
            ModelLoader.setCustomMeshDefinition(item, stack -> ITEM);
            ModelLoader.registerItemVariants(item, ITEM);
            items++;
        }
        LabIds.say("models blocks=" + blocks + " items=" + items);
    }

    /** A falling block as the client made it from the server's spawn packet. */
    @SubscribeEvent public static void joined(EntityJoinWorldEvent event) {
        if (!LabIds.ACTIVE || !event.getWorld().isRemote || !(event.getEntity() instanceof EntityFallingBlock)) return;
        IBlockState state = ((EntityFallingBlock) event.getEntity()).getBlock();
        LabIds.say("falling state=" + (state == null ? "none" : LabIdsReport.desc(state)) + " pos="
                + LabIdsReport.at(event.getEntity().getPosition()));
    }

    /** The server's answer to each click in a container: whether it read the clicked stack as the client sent it. */
    @SubscribeEvent public static void connected(FMLNetworkEvent.ClientConnectedToServerEvent event) {
        if (!LabIds.ACTIVE) return;
        try {
            event.getManager().channel().pipeline().addBefore("packet_handler", LabIds.MODID, new ChannelInboundHandlerAdapter() {
                @Override public void channelRead(ChannelHandlerContext context, Object message) throws Exception {
                    if (message instanceof SPacketConfirmTransaction) {
                        SPacketConfirmTransaction answer = (SPacketConfirmTransaction) message;
                        LabIds.say("transaction window=" + answer.getWindowId() + " action=" + answer.getActionNumber()
                                + " accepted=" + answer.wasAccepted());
                    }
                    super.channelRead(context, message);
                }
            });
        } catch (RuntimeException failure) {
            LabIds.say("transaction tap=failed reason=" + failure);
        }
    }

    private static void say(String topic, String tag, String rest) {
        LabIds.say(topic + " tag=" + tag + " " + rest);
    }

    @SubscribeEvent public static void ticked(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END && shotName != null) shotWaited++;
    }

    /**
     * Takes the screenshot asked for once the frame is whole and the view has settled: the cube source says so
     * where a renderer is attached to it, and the game's own renderer is given a few seconds.
     */
    @SubscribeEvent public static void rendered(TickEvent.RenderTickEvent event) {
        Minecraft game = Minecraft.getMinecraft();
        if (event.phase != TickEvent.Phase.END || shotName == null || game.world == null || game.player == null) return;
        ICubeSource source = CubeSource.get();
        boolean attached = source != null && source.attached();
        boolean settled = attached ? source.settled(SHOT_QUIET_TICKS) && shotWaited >= SHOT_QUIET_TICKS
                : shotWaited >= SHOT_PLAIN_TICKS;
        if (!settled && shotWaited < SHOT_LIMIT_TICKS) return;
        String tag = shotTag, name = shotName + ".png";
        shotName = null;
        String result = ScreenShotHelper.saveScreenshot(game.gameDir, name, game.displayWidth, game.displayHeight,
                game.getFramebuffer()).getUnformattedText();
        StringBuilder held = new StringBuilder();
        for (int i = 0; i < shotCount; i++) {
            held.append(i == 0 ? "" : ",").append(LabIdsReport.desc(game.world.getBlockState(shotFrom.add(i, 0, 0))));
        }
        File file = new File(new File(game.gameDir, "screenshots"), name);
        say(file.isFile() ? "shot" : "failed", tag, "action=shot name=" + shotName(name) + " file=" + file.getPath().replace(' ', '_')
                + " saved=" + file.isFile() + " result=" + result.replace(' ', '_') + " settled=" + settled + " attached=" + attached
                + " waited=" + shotWaited + " size=" + game.displayWidth + "x" + game.displayHeight + " pose="
                + String.format("%.1f,%.1f,%.1f,%.0f,%.0f", game.player.posX, game.player.posY, game.player.posZ,
                game.player.rotationYaw, game.player.rotationPitch) + " held=" + held);
    }

    private static String shotName(String file) {
        return file.substring(0, file.length() - 4);
    }

    /** {@code <tag> <action> ...}, on the client thread. */
    private static void act(String text) {
        String[] a = text.split(" ");
        String tag = a[0];
        Minecraft game = Minecraft.getMinecraft();
        if (game.world == null || game.player == null) {
            say("failed", tag, "action=" + a[1] + " reason=no-world");
            return;
        }
        try {
            switch (a[1]) {
                case "state": {
                    BlockPos at = new BlockPos(Integer.parseInt(a[2]), Integer.parseInt(a[3]), Integer.parseInt(a[4]));
                    say("state", tag, "pos=" + LabIdsReport.at(at) + " is=" + LabIdsReport.desc(game.world.getBlockState(at)));
                    break;
                }
                case "cube":
                    say("cube", tag, LabIdsReport.cube(game.world, Integer.parseInt(a[2]), Integer.parseInt(a[3]), Integer.parseInt(a[4])));
                    break;
                case "inventory":
                    LabIdsReport.inventory(game.player, line -> say("inventory", tag, line));
                    break;
                case "enderman":
                    LabIdsReport.endermen(game.world, line -> say("enderman", tag, line));
                    break;
                case "creative": {
                    ItemStack stack = new ItemStack(Item.getByNameOrId(a[3]), Integer.parseInt(a[4]));
                    game.playerController.sendSlotPacket(stack, Integer.parseInt(a[2]));
                    say("creative", tag, "slot=" + a[2] + " " + LabIdsReport.stack(stack));
                    break;
                }
                case "click": {
                    int slot = Integer.parseInt(a[2]);
                    ItemStack clicked = game.player.inventoryContainer.getSlot(slot).getStack().copy();
                    game.playerController.windowClick(game.player.inventoryContainer.windowId, slot, 0, ClickType.PICKUP, game.player);
                    say("click", tag, "slot=" + slot + " " + LabIdsReport.stack(clicked));
                    break;
                }
                case "shot": {
                    shotTag = tag;
                    shotFrom = new BlockPos(Integer.parseInt(a[3]), Integer.parseInt(a[4]), Integer.parseInt(a[5]));
                    shotCount = Integer.parseInt(a[6]);
                    shotWaited = 0;
                    game.gameSettings.hideGUI = true;
                    shotName = a[2];
                    break;
                }
                case "recipe": {
                    IRecipe recipe = CraftingManager.getRecipe(new ResourceLocation(a[2]));
                    game.getConnection().sendPacket(new CPacketPlaceRecipe(game.player.openContainer.windowId, recipe, false));
                    say("recipe", tag, "sent=" + a[2] + " window=" + game.player.openContainer.windowId);
                    break;
                }
                case "respawn": {
                    boolean alive = game.player.isEntityAlive();
                    int dimension = game.player.dimension;
                    game.player.respawnPlayer();
                    game.displayGuiScreen(null);
                    say("respawn", tag, "wasAlive=" + alive + " dim=" + dimension);
                    break;
                }
                default:
                    say("failed", tag, "action=" + a[1] + " reason=unknown");
            }
        } catch (RuntimeException failure) {
            say("failed", tag, "action=" + a[1] + " reason=" + String.valueOf(failure).replace(' ', '_'));
        }
    }
}
