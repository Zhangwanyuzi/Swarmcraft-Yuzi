package net.minecraft.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3fc;

/**
 * 熔炉煅烧动画：绿箭头把粗矿/生肉 + 煤放进熔炉，火焰燃烧约 2 秒，成品由绿箭头逐个回收。
 *
 * <p>真正的冶炼由服务端 {@code /arrowsmelt} 完成（2 秒后掉落成品），这里只负责视觉。
 */
public final class SmeltAnimation {
    private static final int COLOR = 0x99FFC5;
    private static final float PANEL_H = 1.05F;
    private static final String UI_PATH = "config/mcp-ui/furnace.png";
    /** 燃料/输入/输出/进度条 的归一化坐标（由 UI 锚点标定工具导出）。 */
    private static final double[] FUEL_COORD = {0.362, 0.638};
    private static final double[] INPUT_COORD = {0.364, 0.255};
    private static final double[] OUTPUT_COORD = {0.706, 0.45};
    private static final double[] PROGRESS_COORD = {0.511, 0.443};

    private static boolean active;
    private static Item raw;
    private static BlockPos furnacePos;
    private static double fx;
    private static double fy;
    private static double fz;

    /** 半径 10 格内所有熔炉（最多 4 个），动画会同时画在每个熔炉上。 */
    private static final java.util.List<BlockPos> furnacePositions = new java.util.ArrayList<>();

    private static int phase; // 0=找炉子 1=放材料 2=燃烧 3=结束
    private static long phaseStartMs;
    private static Vec3 arrowPos;
    private static Vec3 flyPos;

    private SmeltAnimation() {
    }

    public static boolean isActive() {
        return active;
    }

    /** 半径 10 格内已放置的熔炉数量。 */
    public static int nearbyFurnaceCount(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null) {
            return 0;
        }
        BlockPos center = minecraft.player.blockPosition();
        int n = 0;
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-10, -6, -10), center.offset(10, 6, 10))) {
            if (minecraft.level.getBlockState(pos).is(Blocks.FURNACE)) {
                n++;
                if (n >= 4) {
                    break;
                }
            }
        }
        return n;
    }

    /** 强制结束动画（例如 /arrow again 重置时）。 */
    public static void cancel() {
        active = false;
    }

    /** 由 SurvivalPlanner 调用。 */
    public static void start(Minecraft minecraft, Item rawItem) {
        if (minecraft == null || minecraft.player == null || minecraft.level == null) {
            return;
        }

        raw = rawItem;
        active = true;
        phase = 0;
        phaseStartMs = System.currentTimeMillis();
        arrowPos = minecraft.player.position().add(0.0, minecraft.player.getBbHeight() * 0.7, 0.0);
        flyPos = null;

        findFurnace(minecraft);
    }

    private static void findFurnace(Minecraft minecraft) {
        furnacePositions.clear();
        BlockPos center = minecraft.player.blockPosition();
        // 半径 10 格内找熔炉（最多 4 个一起烧）
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-10, -6, -10), center.offset(10, 6, 10))) {
            if (minecraft.level.getBlockState(pos).is(Blocks.FURNACE)) {
                furnacePositions.add(pos.immutable());
                if (furnacePositions.size() >= 4) {
                    break;
                }
            }
        }

        if (!furnacePositions.isEmpty()) {
            BlockPos first = furnacePositions.get(0);
            fx = first.getX() + 0.5;
            fy = first.getY() + 1.4;
            fz = first.getZ() + 0.5;
            phase = 1;
            phaseStartMs = System.currentTimeMillis();
            return;
        }

        // 没有熔炉：就地放一个（背包里得有熔炉，否则服务端会报「背包里没有这个物品」）
        BlockPos spot = findSpot(minecraft);
        if (spot != null && hasFurnaceItem(minecraft)) {
            send("arrowplace " + spot.getX() + " " + spot.getY() + " " + spot.getZ() + " minecraft:furnace");
            furnacePos = spot;
        }
    }

    private static boolean hasFurnaceItem(Minecraft minecraft) {
        var inventory = minecraft.player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (inventory.getItem(i).is(net.minecraft.world.item.Items.FURNACE)) {
                return true;
            }
        }

        return false;
    }

    private static BlockPos findSpot(Minecraft minecraft) {
        var player = minecraft.player;
        Vec3 look = player.getLookAngle();
        double h = Math.sqrt(look.x * look.x + look.z * look.z);
        int dx = h < 1.0E-4 ? 1 : (int)Math.round(look.x / h);
        int dz = h < 1.0E-4 ? 0 : (int)Math.round(look.z / h);

        for (int dist = 3; dist <= 5; dist++) {
            for (int dy = 1; dy >= -1; dy--) {
                BlockPos p = player.blockPosition().offset(dx * dist, dy, dz * dist);
                if (minecraft.level.getBlockState(p).isAir()
                        && minecraft.level.getBlockState(p.below()).isFaceSturdy(minecraft.level, p.below(), Direction.UP)) {
                    return p;
                }
            }
        }

        return null;
    }

    private static void send(String command) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null && minecraft.player.connection != null) {
            minecraft.player.connection.sendCommand(command);
        }
    }

    private static void tick(Minecraft minecraft, double dt) {
        long now = System.currentTimeMillis();
        Vec3 furnaceCenter = new Vec3(fx, fy, fz);
        Vec3 home = minecraft.player.position().add(0.0, minecraft.player.getBbHeight() * 0.7, 0.0);

        if (phase == 0) {
            if (furnacePos != null && minecraft.level.getBlockState(furnacePos).is(Blocks.FURNACE)) {
                fx = furnacePos.getX() + 0.5;
                fy = furnacePos.getY() + 1.4;
                fz = furnacePos.getZ() + 0.5;
                phase = 1;
                phaseStartMs = now;
            } else if (now - phaseStartMs > 2500L) {
                active = false;
            }

            return;
        }

        if (phase == 1) {
            // 绿箭头带着粗矿飞向熔炉
            if (flyPos == null) {
                flyPos = home;
            }

            flyPos = flyPos.add(furnaceCenter.subtract(flyPos).scale(1.0 - Math.exp(-9.0 * dt)));
            arrowPos = arrowPos == null ? home : arrowPos;
            arrowPos = arrowPos.add(flyPos.subtract(arrowPos).scale(1.0 - Math.exp(-10.0 * dt)));

            if (flyPos.distanceTo(furnaceCenter) < 0.6) {
                phase = 2; // 开始燃烧（服务端 2 秒后掉成品）
                phaseStartMs = now;
                flyPos = null;
            }

            return;
        }

        if (phase == 2) {
            // 火焰阶段，箭头停在熔炉上方
            arrowPos = arrowPos.add(furnaceCenter.add(0.0, 0.4, 0.0).subtract(arrowPos).scale(1.0 - Math.exp(-9.0 * dt)));
            if (now - phaseStartMs > 2100L) {
                active = false; // 成品已由服务端掉落、绿箭头回收
            }
        }
    }

    public static void submit(PoseStack pose, MultiBufferSource.BufferSource buffers) {
        if (!ArrowSettings.modEnabled) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (!active || minecraft == null || minecraft.level == null || minecraft.player == null) {
            return;
        }

        Camera camera = minecraft.gameRenderer.getMainCamera();
        if (!camera.isInitialized()) {
            return;
        }

        double dt = MthClamp(minecraft.getDeltaTracker().getRealtimeDeltaTicks() / 20.0);
        if (dt > 0.0) {
            tick(minecraft, dt);
        }

        if (!active) {
            return;
        }

        Matrix4f matrix = pose.last().pose();
        Vec3 right = toVec(camera.leftVector()).scale(-1.0);
        Vec3 up = toVec(camera.upVector());

        // 半径 10 格内所有熔炉一起播动画；没有列表时用单个
        java.util.List<Vec3> bases = new java.util.ArrayList<>();
        for (BlockPos p : furnacePositions) {
            bases.add(new Vec3(p.getX() + 0.5, p.getY() + 1.4, p.getZ() + 0.5));
        }
        if (bases.isEmpty()) {
            bases.add(new Vec3(fx, fy, fz));
        }

        Identifier ui = net.minecraft.client.tools.CursorArrowTexture.loadExternal(minecraft, UI_PATH);
        float iconSize = PANEL_H * 0.22F;

        for (Vec3 base : bases) {
            Vec3 origin = base.subtract(camera.position());
            if (ui != null) {
                textureRect(buffers, matrix, origin, right, up, worldWidth(), PANEL_H, ui);
            }

            // 粗矿/生肉图标（放入输入格后）
            if (raw != null && phase >= 1) {
                Vec3 input = coordWorldPos(base, INPUT_COORD).subtract(camera.position());
                Identifier icon = net.minecraft.client.tools.CursorArrowTexture.getItemIcon(minecraft, raw);
                if (icon != null) {
                    texture(buffers, matrix, input.add(up.scale(0.002)), right, up, iconSize, icon);
                }
            }

            // 橙色进度条（燃烧阶段逐渐拉长）
            if (phase == 2) {
                double progress = Math.min(1.0, (System.currentTimeMillis() - phaseStartMs) / 2000.0);
                Vec3 bar = coordWorldPos(base, PROGRESS_COORD).subtract(camera.position());
                float barW = Math.max(0.02F, worldWidth() * 0.11F * (float)progress);
                billboard(buffers, matrix, bar, right, up, barW, PANEL_H * 0.06F, 0xFFFF7A00);
            }
        }

        // 绿箭头
        if (arrowPos != null) {
            Identifier green = net.minecraft.client.tools.CursorArrowTexture.getSolid(
                    minecraft, CursorArrow.mask(), CursorArrow.maskSize(), COLOR);
            if (green != null) {
                texture(buffers, matrix, arrowPos.subtract(camera.position()), right, up, 0.3F, green);
            }
        }
    }

    private static float worldWidth() {
        return PANEL_H * net.minecraft.client.tools.CursorArrowTexture.externalAspect(UI_PATH);
    }

    private static Vec3 coordWorldPos(Vec3 base, double[] coord) {
        Camera camera = Minecraft.getInstance().gameRenderer.getMainCamera();
        Vec3 right = toVec(camera.leftVector()).scale(-1.0);
        Vec3 up = toVec(camera.upVector());
        Vec3 offset = right.scale((coord[0] - 0.5) * worldWidth()).add(up.scale((0.5 - coord[1]) * PANEL_H));
        return base.add(offset);
    }

    private static void billboard(MultiBufferSource.BufferSource buffers, Matrix4f matrix, Vec3 center,
                                  Vec3 right, Vec3 up, float w, float h, int argb) {
        Identifier white = net.minecraft.client.tools.CursorArrowTexture.getFlatSolid(
                Minecraft.getInstance(), argb & 0xFFFFFF);
        if (white == null) {
            return;
        }

        VertexConsumer consumer = buffers.getBuffer(RenderTypes.textPolygonOffset(white));
        Vec3 tl = center.add(right.scale(-w * 0.5)).add(up.scale(h * 0.5));
        Vec3 tr = tl.add(right.scale(w));
        Vec3 bl = tl.add(up.scale(-h));
        Vec3 br = bl.add(right.scale(w));
        quad(consumer, matrix, tl, bl, br, tr);
        buffers.endBatch(RenderTypes.textPolygonOffset(white));
    }

    private static void texture(MultiBufferSource.BufferSource buffers, Matrix4f matrix, Vec3 center,
                                Vec3 right, Vec3 up, float size, Identifier texture) {
        VertexConsumer consumer = buffers.getBuffer(RenderTypes.textPolygonOffset(texture));
        Vec3 tl = center.add(right.scale(-size * 0.5)).add(up.scale(size * 0.5));
        Vec3 tr = tl.add(right.scale(size));
        Vec3 bl = tl.add(up.scale(-size));
        Vec3 br = bl.add(right.scale(size));
        vertex(consumer, matrix, tl, 0.0F, 0.0F);
        vertex(consumer, matrix, bl, 0.0F, 1.0F);
        vertex(consumer, matrix, br, 1.0F, 1.0F);
        vertex(consumer, matrix, tr, 1.0F, 0.0F);
        buffers.endBatch(RenderTypes.textPolygonOffset(texture));
    }

    /** 矩形带贴图的广告牌（UI 图片背景用）。 */
    private static void textureRect(MultiBufferSource.BufferSource buffers, Matrix4f matrix, Vec3 center,
                                    Vec3 right, Vec3 up, float w, float h, Identifier texture) {
        VertexConsumer consumer = buffers.getBuffer(RenderTypes.textPolygonOffset(texture));
        Vec3 tl = center.add(right.scale(-w * 0.5)).add(up.scale(h * 0.5));
        Vec3 tr = tl.add(right.scale(w));
        Vec3 bl = tl.add(up.scale(-h));
        Vec3 br = bl.add(right.scale(w));
        vertex(consumer, matrix, tl, 0.0F, 0.0F);
        vertex(consumer, matrix, bl, 0.0F, 1.0F);
        vertex(consumer, matrix, br, 1.0F, 1.0F);
        vertex(consumer, matrix, tr, 1.0F, 0.0F);
        buffers.endBatch(RenderTypes.textPolygonOffset(texture));
    }

    private static void quad(VertexConsumer consumer, Matrix4f matrix, Vec3 p0, Vec3 p1, Vec3 p2, Vec3 p3) {
        vertex(consumer, matrix, p0, 0.0F, 0.0F);
        vertex(consumer, matrix, p1, 0.0F, 1.0F);
        vertex(consumer, matrix, p2, 1.0F, 1.0F);
        vertex(consumer, matrix, p3, 1.0F, 0.0F);
    }

    private static void vertex(VertexConsumer consumer, Matrix4f matrix, Vec3 p, float u, float v) {
        consumer.addVertex(matrix, (float)p.x, (float)p.y, (float)p.z)
                .setColor(255, 255, 255, 255)
                .setUv(u, v)
                .setLight(LightTexture.FULL_BRIGHT);
    }

    private static Vec3 toVec(Vector3fc vector) {
        return new Vec3(vector.x(), vector.y(), vector.z());
    }

    private static double MthClamp(double value) {
        return Math.max(0.0, Math.min(0.05, value));
    }
}
