package com.example.mylitematic;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

public class LitematicClientMod implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("MyLitematic");

    private KeyMapping loadSchematicKey;
    private LitematicData currentSchematic;

    @Override
    public void onInitializeClient() {
        loadSchematicKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.mylitematic.load",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_P,
                "category.mylitematic"
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (loadSchematicKey.consumeClick()) {
                loadFirstSchematic(client);
            }
        });

        HudRenderCallback.EVENT.register(this::onHudRender);
    }

    private void loadFirstSchematic(Minecraft client) {
        Path schematicsDir = client.gameDirectory.toPath().resolve("schematics");

        try {
            if (!Files.exists(schematicsDir)) {
                Files.createDirectories(schematicsDir);
                LOGGER.warn("Chưa có thư mục schematics, đã tạo tại: {}", schematicsDir.toAbsolutePath());
                return;
            }

            Optional<Path> firstFile;
            try (Stream<Path> stream = Files.list(schematicsDir)) {
                firstFile = stream
                        .filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".litematic"))
                        .sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                        .findFirst();
            }

            if (firstFile.isEmpty()) {
                LOGGER.warn("Không tìm thấy file .litematic nào trong: {}", schematicsDir.toAbsolutePath());
                return;
            }

            LitematicData data = LitematicReader.read(firstFile.get());
            this.currentSchematic = data;
            logSchematicSummary(data);

        } catch (IOException e) {
            LOGGER.error("Lỗi khi đọc file .litematic trong {}", schematicsDir, e);
        }
    }

    private void logSchematicSummary(LitematicData data) {
        LOGGER.info("========== LITEMATIC LOADED ==========");
        LOGGER.info("Tên file      : {}", data.fileName());
        LOGGER.info("Tên schematic : {}", data.schematicName());
        LOGGER.info("Kích thước tổng (EnclosingSize): {} x {} x {}",
                data.enclosingSizeX(), data.enclosingSizeY(), data.enclosingSizeZ());

        for (LitematicData.RegionInfo r : data.regions()) {
            LOGGER.info("  Region '{}' | Position=({}, {}, {}) | Size=({}, {}, {})",
                    r.name(), r.posX(), r.posY(), r.posZ(), r.sizeX(), r.sizeY(), r.sizeZ());
        }

        LOGGER.info("Tổng số block (không tính air): {}", data.blocks().size());

        LOGGER.info("--- Số lượng block mỗi loại ---");
        data.blockCounts().entrySet().stream()
                .sorted(Map.Entry.<Block, Integer>comparingByValue().reversed())
                .forEach(entry -> {
                    String blockId = BuiltInRegistries.BLOCK.getKey(entry.getKey()).toString();
                    LOGGER.info("  {} : {}", blockId, entry.getValue());
                });

        LOGGER.info("--- 10 block đầu tiên ---");
        int limit = Math.min(10, data.blocks().size());
        for (int i = 0; i < limit; i++) {
            LitematicData.SchematicBlock b = data.blocks().get(i);
            LOGGER.info("  [{}] ({}, {}, {}) -> {}", i, b.x(), b.y(), b.z(), b.state());
        }
        LOGGER.info("======================================");
    }

    private void onHudRender(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {
        if (currentSchematic == null) {
            return;
        }

        Minecraft client = Minecraft.getInstance();
        if (client.options.hideGui) {
            return;
        }

        Font font = client.font;
        String line1 = "Schematic: " + currentSchematic.schematicName();
        String line2 = "Blocks: " + currentSchematic.blocks().size();

        int x = 10;
        int y = 10;
        int padding = 4;
        int lineHeight = font.lineHeight + 2;
        int boxWidth = Math.max(font.width(line1), font.width(line2));

        guiGraphics.fill(
                x - padding,
                y - padding,
                x + boxWidth + padding,
                y + lineHeight * 2 + padding - 2,
                0x90000000
        );

        guiGraphics.drawString(font, line1, x, y, 0xFFFFFFFF, true);
        guiGraphics.drawString(font, line2, x, y + lineHeight, 0xFF55FF55, true);
    }
}
