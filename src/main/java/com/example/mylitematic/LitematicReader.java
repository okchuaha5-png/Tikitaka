package com.example.mylitematic;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.Property;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class LitematicReader {
    private static final Logger LOGGER = LoggerFactory.getLogger("MyLitematic/Reader");

    private LitematicReader() {}

    public static LitematicData read(Path filePath) throws IOException {
        CompoundTag root = NbtIo.readCompressed(filePath, NbtAccounter.unlimitedHeap());

        String fileName = filePath.getFileName().toString();
        CompoundTag metadata = root.getCompound("Metadata");
        String schematicName = metadata.getString("Name");
        if (schematicName.isBlank()) {
            schematicName = fileName;
        }

        CompoundTag enclosingTag = metadata.getCompound("EnclosingSize");
        int enclosingX = enclosingTag.getInt("x");
        int enclosingY = enclosingTag.getInt("y");
        int enclosingZ = enclosingTag.getInt("z");

        CompoundTag regionsTag = root.getCompound("Regions");

        List<LitematicData.RegionInfo> regionInfos = new ArrayList<>();
        List<LitematicData.SchematicBlock> allBlocks = new ArrayList<>();
        Map<Block, Integer> blockCounts = new HashMap<>();

        for (String regionName : regionsTag.getAllKeys()) {
            CompoundTag regionTag = regionsTag.getCompound(regionName);

            CompoundTag posTag = regionTag.getCompound("Position");
            int posX = posTag.getInt("x");
            int posY = posTag.getInt("y");
            int posZ = posTag.getInt("z");

            CompoundTag sizeTag = regionTag.getCompound("Size");
            int sizeX = sizeTag.getInt("x");
            int sizeY = sizeTag.getInt("y");
            int sizeZ = sizeTag.getInt("z");

            regionInfos.add(new LitematicData.RegionInfo(
                    regionName, posX, posY, posZ, sizeX, sizeY, sizeZ
            ));

            int absSizeX = Math.abs(sizeX);
            int absSizeY = Math.abs(sizeY);
            int absSizeZ = Math.abs(sizeZ);
            if (absSizeX == 0 || absSizeY == 0 || absSizeZ == 0) {
                continue;
            }

            ListTag paletteTag = regionTag.getList("BlockStatePalette", Tag.TAG_COMPOUND);
            List<BlockState> palette = parsePalette(paletteTag);
            if (palette.isEmpty()) {
                continue;
            }

            int bitsPerEntry = Math.max(2, 32 - Integer.numberOfLeadingZeros(palette.size() - 1));
            long entryMask = (1L << bitsPerEntry) - 1L;
            long[] packedBlockStates = regionTag.getLongArray("BlockStates");

            long totalVolume = (long) absSizeX * absSizeY * absSizeZ;
            long expectedLongs = (totalVolume * bitsPerEntry + 63L) / 64L;
            if (packedBlockStates.length < expectedLongs) {
                LOGGER.warn("Region '{}' thiếu dữ liệu BlockStates (có {}, cần ít nhất {})",
                        regionName, packedBlockStates.length, expectedLongs);
            }

            int minX = sizeX < 0 ? posX + sizeX + 1 : posX;
            int minY = sizeY < 0 ? posY + sizeY + 1 : posY;
            int minZ = sizeZ < 0 ? posZ + sizeZ + 1 : posZ;

            long layerSize = (long) absSizeX * absSizeZ;
            for (int ly = 0; ly < absSizeY; ly++) {
                long yOffset = ly * layerSize;
                for (int lz = 0; lz < absSizeZ; lz++) {
                    long yzOffset = yOffset + (long) lz * absSizeX;
                    for (int lx = 0; lx < absSizeX; lx++) {
                        long blockIndex = yzOffset + lx;
                        int paletteIndex = extractPaletteIndex(
                                packedBlockStates, blockIndex, bitsPerEntry, entryMask
                        );

                        if (paletteIndex < 0 || paletteIndex >= palette.size()) {
                            continue;
                        }

                        BlockState state = palette.get(paletteIndex);
                        if (state.isAir()) {
                            continue;
                        }

                        int worldRelX = minX + lx;
                        int worldRelY = minY + ly;
                        int worldRelZ = minZ + lz;

                        allBlocks.add(new LitematicData.SchematicBlock(
                                worldRelX, worldRelY, worldRelZ, state
                        ));
                        blockCounts.merge(state.getBlock(), 1, Integer::sum);
                    }
                }
            }
        }

        return new LitematicData(
                fileName,
                schematicName,
                enclosingX, enclosingY, enclosingZ,
                regionInfos,
                allBlocks,
                blockCounts
        );
    }

    private static int extractPaletteIndex(long[] data, long blockIndex, int bitsPerEntry, long mask) {
        long startBit = blockIndex * (long) bitsPerEntry;
        int startLongIndex = (int) (startBit >>> 6);
        int endLongIndex = (int) ((startBit + bitsPerEntry - 1L) >>> 6);
        int startBitOffset = (int) (startBit & 63L);

        if (endLongIndex >= data.length) {
            return 0;
        }

        if (startLongIndex == endLongIndex) {
            return (int) ((data[startLongIndex] >>> startBitOffset) & mask);
        } else {
            int bitsInFirstLong = 64 - startBitOffset;
            long lowerBits = data[startLongIndex] >>> startBitOffset;
            long upperBits = data[endLongIndex] << bitsInFirstLong;
            return (int) ((lowerBits | upperBits) & mask);
        }
    }

    private static List<BlockState> parsePalette(ListTag paletteTag) {
        List<BlockState> palette = new ArrayList<>(paletteTag.size());

        for (int i = 0; i < paletteTag.size(); i++) {
            CompoundTag entryTag = paletteTag.getCompound(i);
            String blockIdStr = entryTag.getString("Name");
            ResourceLocation id = ResourceLocation.tryParse(blockIdStr);

            if (id == null || !BuiltInRegistries.BLOCK.containsKey(id)) {
                LOGGER.warn("Không tìm thấy block '{}' trong registry, tạm thay bằng air.", blockIdStr);
                palette.add(Blocks.AIR.defaultBlockState());
                continue;
            }

            Block block = BuiltInRegistries.BLOCK.getValue(id);
            BlockState state = block.defaultBlockState();

            if (entryTag.contains("Properties", Tag.TAG_COMPOUND)) {
                CompoundTag propsTag = entryTag.getCompound("Properties");
                StateDefinition<Block, BlockState> stateDef = block.getStateDefinition();

                for (String propName : propsTag.getAllKeys()) {
                    Property<?> property = stateDef.getProperty(propName);
                    if (property != null) {
                        state = applyProperty(state, property, propsTag.getString(propName));
                    }
                }
            }

            palette.add(state);
        }

        return palette;
    }

    private static <T extends Comparable<T>> BlockState applyProperty(
            BlockState state, Property<T> property, String valueStr
    ) {
        return property.getValue(valueStr)
                .map(val -> state.setValue(property, val))
                .orElse(state);
    }
}
