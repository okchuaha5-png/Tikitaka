package com.example.mylitematic;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;
import java.util.Map;

public record LitematicData(
        String fileName,
        String schematicName,
        int enclosingSizeX,
        int enclosingSizeY,
        int enclosingSizeZ,
        List<RegionInfo> regions,
        List<SchematicBlock> blocks,
        Map<Block, Integer> blockCounts
) {
    public record SchematicBlock(int x, int y, int z, BlockState state) {}

    public record RegionInfo(
            String name,
            int posX, int posY, int posZ,
            int sizeX, int sizeY, int sizeZ
    ) {}
}
