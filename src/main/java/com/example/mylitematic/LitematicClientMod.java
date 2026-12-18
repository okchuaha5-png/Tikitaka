package com.example.mylitematic;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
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

    private static final double PLACE_REACH_SQ = 4.5 * 4.5;
    private static final double RENDER_RANGE_SQ = 32.0 * 32.0;
    private static final int MAX_RENDER_BOXES = 1500;

    private KeyMapping loadSchematicKey;
    private KeyMapping moveOriginKey;
    private KeyMapping togglePrinterKey;

    private LitematicData currentSchematic;
    private BlockPos originPos;
    private boolean printerEnabled = false;
    private int placeCooldown = 0;

    // Biên thực tế của công trình để vẽ khung xanh lá bao ngoài
    private int boundsMinX, boundsMinY, boundsMinZ;
    private int boundsMaxX, boundsMaxY, boundsMaxZ;

    @Override
    public void onInitializeClient() {
        loadSchematicKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.mylitematic.load",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_O,
                "category.mylitematic"
        ));

        moveOriginKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.mylitematic.move_origin",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_U,
                "category.mylitematic"
        ));

        togglePrinterKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.mylitematic.toggle_printer",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_I,
                "category.mylitematic"
        ));

        ClientTickEvents.END_CLIENT_TICK.register(this::onEndClientTick);
        HudRenderCallback.EVENT.register(this::onHudRender);
        WorldRenderEvents.AFTER_TRANSLUCENT.register(this::onWorldRender);
    }

    private void onEndClientTick(Minecraft client) {
        while (loadSchematicKey.consumeClick()) {
            loadFirstSchematic(client);
        }

        while (moveOriginKey.consumeClick()) {
            if (client.player != null && currentSchematic != null) {
                originPos = computeOriginInFront(client.player);
                LOGGER.info("Đã dời vị trí schematic tới: {}", originPos);
            }
        }

        while (togglePrinterKey.consumeClick()) {
            printerEnabled = !printerEnabled;
            LOGGER.info("Printer: {}", printerEnabled ? "ON" : "OFF");
        }

        if (printerEnabled && currentSchematic != null && originPos != null) {
            if (placeCooldown > 0) {
                placeCooldown--;
            } else if (tryPlaceNextBlock(client)) {
                placeCooldown = 2; // ~10 block/giây
            }
        }
    }

    private BlockPos computeOriginInFront(LocalPlayer player) {
        return player.blockPosition().relative(player.getDirection(), 2);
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
            computeBounds(data);

            if (client.player != null) {
                this.originPos = computeOriginInFront(client.player);
            }
            logSchematicSummary(data);

        } catch (IOException e) {
            LOGGER.error("Lỗi khi đọc file .litematic trong {}", schematicsDir, e);
        }
    }

    private void computeBounds(LitematicData data) {
        if (data.blocks().isEmpty()) {
            boundsMinX = boundsMinY = boundsMinZ = 0;
            boundsMaxX = boundsMaxY = boundsMaxZ = 0;
            return;
        }
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

        for (LitematicData.SchematicBlock b : data.blocks()) {
            if (b.x() < minX) minX = b.x();
            if (b.y() < minY) minY = b.y();
            if (b.z() < minZ) minZ = b.z();
            if (b.x() > maxX) maxX = b.x();
            if (b.y() > maxY) maxY = b.y();
            if (b.z() > maxZ) maxZ = b.z();
        }

        boundsMinX = minX;
        boundsMinY = minY;
        boundsMinZ = minZ;
        boundsMaxX = maxX;
        boundsMaxY = maxY;
        boundsMaxZ = maxZ;
    }

    /**
     * Tìm 1 block còn thiếu trong tầm với có sẵn item trên hotbar và có khối tựa bên cạnh để đặt.
     */
    private boolean tryPlaceNextBlock(Minecraft client) {
        LocalPlayer player = client.player;
        ClientLevel level = client.level;
        MultiPlayerGameMode gameMode = client.gameMode;
        if (player == null || level == null || gameMode == null) {
            return false;
        }

        Vec3 eyePos = player.getEyePosition();

        for (LitematicData.SchematicBlock b : currentSchematic.blocks()) {
            BlockPos targetPos = originPos.offset(b.x(), b.y(), b.z());

            double distSq = eyePos.distanceToSqr(
                    targetPos.getX() + 0.5,
                    targetPos.getY() + 0.5,
                    targetPos.getZ() + 0.5
            );
            if (distSq > PLACE_REACH_SQ) {
                continue;
            }

            BlockState worldState = level.getBlockState(targetPos);
            if (worldState.is(b.state().getBlock()) || !worldState.canBeReplaced()) {
                continue;
            }

            // Tránh đặt khối đặc đè vào thân nhân vật
            if (!b.state().getCollisionShape(level, targetPos).isEmpty()
                    && player.getBoundingBox().intersects(new AABB(targetPos))) {
                continue;
            }

            Item requiredItem = b.state().getBlock().asItem();
            if (requiredItem == Items.AIR) {
                continue;
            }

            int hotbarSlot = findInHotbar(player, requiredItem);
            if (hotbarSlot == -1) {
                continue;
            }

            Direction supportDir = findSupportDirection(level, targetPos);
            if (supportDir == null) {
                continue;
            }

            BlockPos supportPos = targetPos.relative(supportDir);
            Direction clickFace = supportDir.getOpposite();
            Vec3 hitVec = Vec3.atCenterOf(supportPos).add(
                    clickFace.getStepX() * 0.5,
                    clickFace.getStepY() * 0.5,
                    clickFace.getStepZ() * 0.5
            );

            // Tự chuyển tay sang ô hotbar chứa block cần đặt
            player.getInventory().selected = hotbarSlot;

            BlockHitResult hitResult = new BlockHitResult(hitVec, clickFace, supportPos, false);
            InteractionResult result = gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hitResult);
            if (result != InteractionResult.PASS && result != InteractionResult.FAIL) {
                player.swing(InteractionHand.MAIN_HAND);
                return true;
            }
        }

        return false;
    }

    private int findInHotbar(LocalPlayer player, Item item) {
        for (int slot = 0; slot < 9; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(item)) {
                return slot;
            }
        }
        return -1;
    }

    private Direction findSupportDirection(ClientLevel level, BlockPos targetPos) {
        // Ưu tiên đặt tựa vào mặt dưới trước (xây từ dưới lên)
        if (isSolidSupport(level, targetPos.below())) {
            return Direction.DOWN;
        }
        for (Direction dir : Direction.values()) {
            if (dir == Direction.DOWN) continue;
            if (isSolidSupport(level, targetPos.relative(dir))) {
                return dir;
            }
        }
        return null;
    }

    private boolean isSolidSupport(ClientLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return !state.isAir() && !state.canBeReplaced();
    }

    /**
     * Vẽ khung 3D: viền xanh lá bao ngoài công trình, viền xanh dương cho block thiếu, viền cam cho block sai.
     */
    private void onWorldRender(WorldRenderContext context) {
        if (currentSchematic == null || originPos == null) {
            return;
        }

        Minecraft client = Minecraft.getInstance();
        ClientLevel level = client.level;
        if (level == null) {
            return;
        }

        PoseStack poseStack = context.matrixStack();
        MultiBufferSource consumers = context.consumers();
        if (poseStack == null || consumers == null) {
            return;
        }

        Vec3 cam = context.camera().getPosition();
        poseStack.pushPose();
        poseStack.translate(-cam.x, -cam.y, -cam.z);

        VertexConsumer buffer = consumers.getBuffer(RenderType.lines());
        PoseStack.Pose pose = poseStack.last();

        // 1. Khung xanh lá bao quanh toàn bộ công trình
        if (!currentSchematic.blocks().isEmpty()) {
            drawBox(
                    buffer, pose,
                    originPos.getX() + boundsMinX,
                    originPos.getY() + boundsMinY,
                    originPos.getZ() + boundsMinZ,
                    originPos.getX() + boundsMaxX + 1,
                    originPos.getY() + boundsMaxY + 1,
                    originPos.getZ() + boundsMaxZ + 1,
                    0.2f, 1.0f, 0.3f, 0.85f
            );
        }

        // 2. Khung từng block còn thiếu hoặc đặt sai trong phạm vi 32 block
        int rendered = 0;
        for (LitematicData.SchematicBlock b : currentSchematic.blocks()) {
            if (rendered >= MAX_RENDER_BOXES) {
                break;
            }

            BlockPos worldPos = originPos.offset(b.x(), b.y(), b.z());
            double distSq = cam.distanceToSqr(
                    worldPos.getX() + 0.5,
                    worldPos.getY() + 0.5,
                    worldPos.getZ() + 0.5
            );
            if (distSq > RENDER_RANGE_SQ) {
                continue;
            }

            BlockState worldState = level.getBlockState(worldPos);
            if (worldState.is(b.state().getBlock())) {
                continue; // Đã đặt đúng loại block -> ẩn khung
            }

            float r, g, bl;
            if (worldState.isAir() || worldState.canBeReplaced()) {
                // Thiếu block -> màu xanh dương giống Litematica
                r = 0.0f; g = 0.85f; bl = 1.0f;
            } else {
                // Đặt nhầm block khác -> màu cam
                r = 1.0f; g = 0.45f; bl = 0.0f;
            }

            float eps = 0.003f;
            drawBox(
                    buffer, pose,
                    worldPos.getX() + eps,
                    worldPos.getY() + eps,
                    worldPos.getZ() + eps,
                    worldPos.getX() + 1.0f - eps,
                    worldPos.getY() + 1.0f - eps,
                    worldPos.getZ() + 1.0f - eps,
                    r, g, bl, 0.9f
            );
            rendered++;
        }

        poseStack.popPose();
    }

    private static void drawBox(
            VertexConsumer buffer, PoseStack.Pose pose,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float r, float g, float b, float a
    ) {
        // 4 cạnh đáy
        drawLine(buffer, pose, x1, y1, z1, x2, y1, z1, r, g, b, a);
        drawLine(buffer, pose, x2, y1, z1, x2, y1, z2, r, g, b, a);
        drawLine(buffer, pose, x2, y1, z2, x1, y1, z2, r, g, b, a);
        drawLine(buffer, pose, x1, y1, z2, x1, y1, z1, r, g, b, a);
        // 4 cạnh nắp
        drawLine(buffer, pose, x1, y2, z1, x2, y2, z1, r, g, b, a);
        drawLine(buffer, pose, x2, y2, z1, x2, y2, z2, r, g, b, a);
        drawLine(buffer, pose, x2, y2, z2, x1, y2, z2, r, g, b, a);
        drawLine(buffer, pose, x1, y2, z2, x1, y2, z1, r, g, b, a);
        // 4 cạnh đứng
        drawLine(buffer, pose, x1, y1, z1, x1, y2, z1, r, g, b, a);
        drawLine(buffer, pose, x2, y1, z1, x2, y2, z1, r, g, b, a);
        drawLine(buffer, pose, x2, y1, z2, x2, y2, z2, r, g, b, a);
        drawLine(buffer, pose, x1, y1, z2, x1, y2, z2, r, g, b, a);
    }

    private static void drawLine(
            VertexConsumer buffer, PoseStack.Pose pose,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float r, float g, float b, float a
    ) {
        float dx = x2 - x1;
        float dy = y2 - y1;
        float dz = z2 - z1;
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        float nx = len > 0 ? dx / len : 0f;
        float ny = len > 0 ? dy / len : 1f;
        float nz = len > 0 ? dz / len : 0f;

        buffer.addVertex(pose, x1, y1, z1).setColor(r, g, b, a).setNormal(pose, nx, ny, nz);
        buffer.addVertex(pose, x2, y2, z2).setColor(r, g, b, a).setNormal(pose, nx, ny, nz);
    }

    private void logSchematicSummary(LitematicData data) {
        LOGGER.info("========== LITEMATIC LOADED ==========");
        LOGGER.info("Tên file      : {}", data.fileName());
        LOGGER.info("Tên schematic : {}", data.schematicName());
        LOGGER.info("Kích thước tổng (EnclosingSize): {} x {} x {}",
                data.enclosingSizeX(), data.enclosingSizeY(), data.enclosingSizeZ());
        LOGGER.info("Tổng số block (không tính air): {}", data.blocks().size());

        data.blockCounts().entrySet().stream()
                .sorted(Map.Entry.<Block, Integer>comparingByValue().reversed())
                .forEach(entry -> {
                    String blockId = BuiltInRegistries.BLOCK.getKey(entry.getKey()).toString();
                    LOGGER.info("  {} : {}", blockId, entry.getValue());
                });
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
        String line3 = "Printer [I]: " + (printerEnabled ? "ON" : "OFF");

        int x = 10;
        int y = 10;
        int padding = 4;
        int lineHeight = font.lineHeight + 2;
        int boxWidth = Math.max(font.width(line1), Math.max(font.width(line2), font.width(line3)));

        guiGraphics.fill(
                x - padding,
                y - padding,
                x + boxWidth + padding,
                y + lineHeight * 3 + padding - 2,
                0x90000000
        );

        guiGraphics.drawString(font, line1, x, y, 0xFFFFFFFF, true);
        guiGraphics.drawString(font, line2, x, y + lineHeight, 0xFF55FF55, true);
        guiGraphics.drawString(font, line3, x, y + lineHeight * 2, printerEnabled ? 0xFF55FFFF : 0xFFFF5555, true);
    }
}
