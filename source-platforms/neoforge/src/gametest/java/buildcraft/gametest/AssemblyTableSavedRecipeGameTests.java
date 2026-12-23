/*
 * Copyright (c) 2017 SpaceToad and the BuildCraft team
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not
 * distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/
 */

package buildcraft.gametest;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import io.netty.buffer.Unpooled;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import buildcraft.lib.BCLib;
import buildcraft.lib.misc.ItemStackUtil;
import buildcraft.lib.net.BCNetworkSide;
import buildcraft.silicon.BCSiliconBlocks;
import buildcraft.silicon.EnumAssemblyRecipeState;
import buildcraft.silicon.tile.TileAssemblyTable;

@GameTestHolder(BCLib.MODID)
@PrefixGameTestTemplate(false)
public final class AssemblyTableSavedRecipeGameTests {
    private static final String EMPTY_TEMPLATE = "empty3x3x3";
    private static final String RECIPE = "buildcraftsilicon:assembly/iron_chipset";

    private AssemblyTableSavedRecipeGameTests() {
    }

    private static TileAssemblyTable place(GameTestHelper helper, BlockPos pos) {
        helper.setBlock(pos, BCSiliconBlocks.ASSEMBLY_TABLE_BLOCK.get().defaultBlockState());
        return (TileAssemblyTable) GameTestCompat.getBlockEntity(helper, pos);
    }

    private static EnumAssemblyRecipeState state(TileAssemblyTable tile) {
        return tile.recipesStates.entrySet().stream()
            .filter(entry -> entry.getKey().recipeId.toString().equals(RECIPE))
            .map(java.util.Map.Entry::getValue).findFirst().orElse(null);
    }

    private static void require(GameTestHelper helper, TileAssemblyTable tile, EnumAssemblyRecipeState wanted, String when) {
        if (state(tile) != wanted) helper.fail("Saved recipe " + when + ": " + state(tile) + ", wanted " + wanted);
    }

    /** A table as a player sets it up: inputs in, then the packet the GUI sends for a click on the offered recipe. */
    private static void select(GameTestHelper helper, TileAssemblyTable tile) {
        tile.inv.setStackInSlot(0, new ItemStack(Items.REDSTONE));
        tile.inv.setStackInSlot(1, new ItemStack(Items.IRON_INGOT));
        tile.update();
        require(helper, tile, EnumAssemblyRecipeState.POSSIBLE, "not offered");
        TileAssemblyTable.AssemblyInstruction offered = tile.recipesStates.keySet().stream()
            .filter(instruction -> instruction.recipeId.toString().equals(RECIPE)).findFirst().orElseThrow();
        RegistryFriendlyByteBuf click = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
        try {
            click.writeUtf(RECIPE, 256);
            ItemStackUtil.writeOptional(click, offered.output);
            click.writeInt(EnumAssemblyRecipeState.SAVED.ordinal());
            tile.readPayload(TileAssemblyTable.NET_RECIPE_STATE, click, BCNetworkSide.SERVER, null);
        } catch (IOException e) {
            helper.fail("Selecting the recipe failed: " + e);
        } finally {
            click.release();
        }
        tile.update();
        require(helper, tile, EnumAssemblyRecipeState.SAVED_ENOUGH_ACTIVE, "not selected");
    }

    private static CompletableFuture<Void> reloadDatapacks(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        return server.reloadResources(List.copyOf(server.getPackRepository().getSelectedIds()));
    }

    private static void requireDone(GameTestHelper helper, CompletableFuture<Void> reload) {
        if (!reload.isDone()) helper.fail("Datapack reload still running");
        reload.join();
    }

    /** /reload with the table in the world. */
    @GameTest(templateNamespace = BCLib.MODID, template = EMPTY_TEMPLATE, timeoutTicks = 1200)
    public static void savedRecipeSurvivesDatapackReload(GameTestHelper helper) {
        TileAssemblyTable table = place(helper, new BlockPos(0, 1, 0));
        select(helper, table);
        CompletableFuture<Void> reload = reloadDatapacks(helper);
        helper.startSequence()
            .thenWaitUntil(() -> requireDone(helper, reload))
            .thenIdle(3)
            .thenExecute(() -> {
                require(helper, table, EnumAssemblyRecipeState.SAVED_ENOUGH_ACTIVE, "lost on /reload");
                if (table.getTarget() <= 0) helper.fail("The table no longer asks for power after /reload");
            })
            .thenSucceed();
    }

    /** A restart: only the saved bytes are left, and both the table and the recipes are new objects. */
    @GameTest(templateNamespace = BCLib.MODID, template = EMPTY_TEMPLATE, timeoutTicks = 1200)
    public static void savedRecipeSurvivesRestart(GameTestHelper helper) {
        TileAssemblyTable before = place(helper, new BlockPos(0, 1, 0));
        select(helper, before);
        ByteArrayOutputStream disk = new ByteArrayOutputStream();
        try {
            NbtIo.writeCompressed(GameTestCompat.saveBlockEntity(before, helper), disk);
        } catch (IOException e) {
            helper.fail("Saving failed: " + e);
        }
        helper.setBlock(new BlockPos(0, 1, 0), Blocks.AIR);
        CompletableFuture<Void> reload = reloadDatapacks(helper);
        helper.startSequence()
            .thenWaitUntil(() -> requireDone(helper, reload))
            .thenExecute(() -> {
                TileAssemblyTable after = place(helper, new BlockPos(2, 1, 2));
                try {
                    GameTestCompat.loadBlockEntity(after,
                        NbtIo.readCompressed(new ByteArrayInputStream(disk.toByteArray()), NbtAccounter.unlimitedHeap()), helper);
                } catch (IOException e) {
                    helper.fail("Loading failed: " + e);
                }
                after.onLoad();
                after.update();
                require(helper, after, EnumAssemblyRecipeState.SAVED_ENOUGH_ACTIVE, "lost on restart");
                if (after.getTarget() <= 0) helper.fail("The table does not ask for power after a restart");
            })
            .thenSucceed();
    }

    /** The chunk really unloads and comes back from disk. The table is empty then, as one waiting for deliveries is. */
    @GameTest(templateNamespace = BCLib.MODID, template = EMPTY_TEMPLATE, timeoutTicks = 1200)
    public static void savedRecipeSurvivesChunkReload(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos pos = helper.absolutePos(BlockPos.ZERO).offset(16 * 500, 0, 16 * 500);     // no other test's chunk
        int chunkX = pos.getX() >> 4, chunkZ = pos.getZ() >> 4;
        level.setChunkForced(chunkX, chunkZ, true);
        level.getChunk(chunkX, chunkZ);
        level.setBlockAndUpdate(pos, BCSiliconBlocks.ASSEMBLY_TABLE_BLOCK.get().defaultBlockState());
        TileAssemblyTable before = (TileAssemblyTable) level.getBlockEntity(pos);
        select(helper, before);
        before.inv.setStackInSlot(0, ItemStack.EMPTY);
        before.inv.setStackInSlot(1, ItemStack.EMPTY);
        before.update();
        require(helper, before, EnumAssemblyRecipeState.SAVED, "lost with the inputs");
        level.setChunkForced(chunkX, chunkZ, false);
        helper.startSequence()
            .thenWaitUntil(() -> {
                if (!before.isRemoved()) helper.fail("Chunk still loaded");
            })
            .thenExecute(() -> {
                level.setChunkForced(chunkX, chunkZ, true);
                level.getChunk(chunkX, chunkZ);
            })
            .thenIdle(5)
            .thenExecute(() -> {
                if (!(level.getBlockEntity(pos) instanceof TileAssemblyTable after) || after == before) {
                    helper.fail("The table did not come back from disk");
                    return;
                }
                after.update();
                require(helper, after, EnumAssemblyRecipeState.SAVED, "lost on chunk reload");
                after.inv.setStackInSlot(0, new ItemStack(Items.REDSTONE));
                after.inv.setStackInSlot(1, new ItemStack(Items.IRON_INGOT));
                after.update();
                require(helper, after, EnumAssemblyRecipeState.SAVED_ENOUGH_ACTIVE, "does not start after a chunk reload");
                level.removeBlock(pos, false);
                level.setChunkForced(chunkX, chunkZ, false);
            })
            .thenSucceed();
    }
}
