package net.minecraft.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3fc;

/**
 * 合成动画：绿箭头把材料逐件放到工作台上方悬浮的 3×3 合成 UI 上，
 * 放满后成品出现，绿箭头取回成品飞向玩家，交付瞬间服务端真正扣料产出（{@code /arrowcraft}）。
 *
 * <p>由 {@link SurvivalPlanner} 触发；动画期间暂停规划，避免指令冲突。
 */
public final class CraftAnimation {
    private static final int SLOT_MS = 400;
    private static final int COLOR = 0x99FFC5; // 绿箭头
    private static final float PANEL_H = 1.25F; // 3×3 面板高度（格）
    private static final float PANEL_H_2X2 = 1.45F; // 2×2 随身合成台面板高度（格）
    private static final String UI_PATH = "config/mcp-ui/Crafting_Grid.png";
    private static final String UI_PATH_2X2 = "config/mcp-ui/inventory.png";
    /** 9 个格子 + 输出框的归一化坐标（由 UI 锚点标定工具导出）。 */
    private static final double[][] SLOT_COORDS = {
            {0.145, 0.334}, {0.278, 0.340}, {0.411, 0.337},
            {0.150, 0.560}, {0.280, 0.557}, {0.412, 0.557},
            {0.147, 0.788}, {0.280, 0.791}, {0.411, 0.788}
    };
    private static final double[] OUTPUT_COORD = {0.835, 0.519};
    /** 2×2 随身合成台（背包 4 格 + 输出格）。 */
    private static final double[][] SLOT2_COORDS = {
            {0.216, 0.367}, {0.420, 0.367},
            {0.216, 0.627}, {0.420, 0.627}
    };
    private static final double[] OUTPUT2_COORD = {0.847, 0.513};

    private static boolean small; // true = 2×2 随身合成台
    private static int smallRow;  // 2×2 时配方包围盒的行偏移
    private static int smallCol;  // 2×2 时配方包围盒的列偏移

    private static boolean active;
    private static Item output;
    private static String outputId;
    private static final List<ItemStack> materials = new ArrayList<>();
    private static final List<Integer> order = new ArrayList<>();

    private static BlockPos tablePos;
    private static double panelX;
    private static double panelY;
    private static double panelZ;

    private static int phase; // 0=找台子 1=放材料 2=出成品 3=取回
    private static long phaseStartMs;
    private static long lastPlaceMs;
    private static int placed;

    private static Vec3 arrowPos;
    private static Vec3 flyPos;

    private CraftAnimation() {
    }

    public static boolean isActive() {
        return active;
    }

    /** 强制结束动画（例如 /arrow again 重置时）。 */
    public static void cancel() {
        active = false;
    }

    /** 由 SurvivalPlanner 调用：开始一次合成动画。mats 是 9 格布局（含空位 EMPTY）。 */
    public static void start(Minecraft minecraft, Item out, List<ItemStack> mats) {
        if (minecraft == null || minecraft.player == null || minecraft.level == null) {
            return;
        }

        output = out;
        outputId = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(out).toString();
        materials.clear();
        materials.addAll(mats);
        while (materials.size() < 9) {
            materials.add(ItemStack.EMPTY);
        }

        // 按配方顺序，记录非空格子的下标
        order.clear();
        for (int i = 0; i < 9; i++) {
            if (!materials.get(i).isEmpty()) {
                order.add(i);
            }
        }

        // 判断 2×2 还是 3×3：看配方在 9 宫格里的包围盒，竖/横投影任一 >2 才用 3×3，否则一律 2×2
        int minRow = 3;
        int maxRow = -1;
        int minCol = 3;
        int maxCol = -1;
        for (int slot : order) {
            int row = slot / 3;
            int col = slot % 3;
            minRow = Math.min(minRow, row);
            maxRow = Math.max(maxRow, row);
            minCol = Math.min(minCol, col);
            maxCol = Math.max(maxCol, col);
        }

        smallRow = order.isEmpty() ? 0 : minRow;
        smallCol = order.isEmpty() ? 0 : minCol;
        small = order.isEmpty() || ((maxRow - minRow + 1) <= 2 && (maxCol - minCol + 1) <= 2);

        active = true;
        placed = 0;
        phase = 0;
        phaseStartMs = System.currentTimeMillis();
        lastPlaceMs = 0L;
        arrowPos = minecraft.player.position().add(0.0, minecraft.player.getBbHeight() * 0.7, 0.0);
        flyPos = null;

        findTable(minecraft);
    }

    private static void findTable(Minecraft minecraft) {
        // 2×2 合成（木板/木棍/工作台，材料 ≤4）不需要工作台，直接悬浮在玩家面前
        if (order.size() <= 4) {
            Vec3 look = minecraft.player.getLookAngle();
            double h = Math.sqrt(look.x * look.x + look.z * look.z);
            double dx = h < 1.0E-4 ? 1.0 : look.x / h;
            double dz = h < 1.0E-4 ? 0.0 : look.z / h;
            panelX = minecraft.player.getX() + dx * 2.0;
            panelY = minecraft.player.getEyeY() - 0.2;
            panelZ = minecraft.player.getZ() + dz * 2.0;
            phase = 1;
            phaseStartMs = System.currentTimeMillis();
            return;
        }

        BlockPos center = minecraft.player.blockPosition();
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;

        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-6, -3, -6), center.offset(6, 3, 6))) {
            if (minecraft.level.getBlockState(pos).is(Blocks.CRAFTING_TABLE)) {
                double d = pos.distSqr(center);
                if (d < bestDist) {
                    bestDist = d;
                    best = pos.immutable();
                }
            }
        }

        if (best != null) {
            tablePos = best;
            panelX = best.getX() + 0.5;
            panelY = best.getY() + 1.6;
            panelZ = best.getZ() + 0.5;
            phase = 1;
            phaseStartMs = System.currentTimeMillis();
            return;
        }

        // 没有已放置的工作台：背包里有就放一个（3×3 工具合成需要）
        if (hasCraftingTable(minecraft)) {
            BlockPos spot = findSpot(minecraft);
            if (spot != null) {
                send("arrowplace " + spot.getX() + " " + spot.getY() + " " + spot.getZ() + " minecraft:crafting_table");
                tablePos = spot;
                phase = 0; // 等它放下
                phaseStartMs = System.currentTimeMillis();
                return;
            }

            // 周围暂时没有可放置的位置（比如脚下是树叶）：进入重试，别直接悬浮 UI
            tablePos = null;
            phase = 0;
            phaseStartMs = System.currentTimeMillis();
            return;
        }

        // 没有工作台物品（合成工作台本身/木板/木棍）→ 面板悬浮在玩家面前
        Vec3 look = minecraft.player.getLookAngle();
        double h = Math.sqrt(look.x * look.x + look.z * look.z);
        double dx = h < 1.0E-4 ? 1.0 : look.x / h;
        double dz = h < 1.0E-4 ? 0.0 : look.z / h;
        panelX = minecraft.player.getX() + dx * 2.0;
        panelY = minecraft.player.getEyeY() - 0.2;
        panelZ = minecraft.player.getZ() + dz * 2.0;
        phase = 1;
        phaseStartMs = System.currentTimeMillis();
    }

    private static boolean hasCraftingTable(Minecraft minecraft) {
        var inventory = minecraft.player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (inventory.getItem(i).is(Items.CRAFTING_TABLE)) {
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

        for (int dist = 2; dist <= 4; dist++) {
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
        Vec3 panel = new Vec3(panelX, panelY, panelZ);
        Vec3 home = minecraft.player.position().add(0.0, minecraft.player.getBbHeight() * 0.7, 0.0);

        if (phase == 0) {
            if (tablePos == null) {
                // 还没找到可放置的位置：继续找（比如脚下树叶挡着）
                BlockPos spot = findSpot(minecraft);
                if (spot != null) {
                    send("arrowplace " + spot.getX() + " " + spot.getY() + " " + spot.getZ() + " minecraft:crafting_table");
                    tablePos = spot;
                    phaseStartMs = now;
                } else if (now - phaseStartMs > 8000L) {
                    active = false; // 8 秒都放不下，放弃
                }

                return;
            }

            // 等工作台真正放下
            if (minecraft.level.getBlockState(tablePos).is(Blocks.CRAFTING_TABLE)) {
                panelX = tablePos.getX() + 0.5;
                panelY = tablePos.getY() + 1.6;
                panelZ = tablePos.getZ() + 0.5;
                phase = 1;
                phaseStartMs = now;
            } else if (now - phaseStartMs > 3000L) {
                tablePos = null; // 放失败了，重新找位置
                phaseStartMs = now;
            }

            return;
        }

        // 放材料：绿箭头平滑飞向当前这一格（按配方顺序）
        if (phase == 1) {
            if (placed >= order.size()) {
                phase = 2;
                phaseStartMs = now;
                flyPos = null;
                return;
            }

            int slotIndex = order.get(placed);
            Vec3 slotPos = slotWorldPos(minecraft, slotIndex);

            if (flyPos == null) {
                flyPos = home;
            }

            flyPos = flyPos.add(slotPos.subtract(flyPos).scale(1.0 - Math.exp(-10.0 * dt)));

            if (now - lastPlaceMs >= SLOT_MS) {
                if (flyPos.distanceTo(slotPos) < 0.3) {
                    lastPlaceMs = now;
                    placed++;
                    flyPos = home;
                }
            }

            // 箭头跟着当前材料走
            arrowPos = arrowPos == null ? home : arrowPos;
            arrowPos = arrowPos.add(flyPos.subtract(arrowPos).scale(1.0 - Math.exp(-10.0 * dt)));
            return;
        }

        // 出成品，停 0.6 秒
        if (phase == 2) {
            Vec3 out = outputWorldPos(minecraft);
            arrowPos = arrowPos == null ? panel : arrowPos;
            arrowPos = arrowPos.add(out.subtract(arrowPos).scale(1.0 - Math.exp(-9.0 * dt)));
            if (now - phaseStartMs > 600L) {
                phase = 3;
                phaseStartMs = now;
                flyPos = out;
            }

            return;
        }

        // 取回 → 飞回玩家
        if (phase == 3) {
            if (flyPos == null) {
                flyPos = outputWorldPos(minecraft);
            }

            flyPos = flyPos.add(home.subtract(flyPos).scale(1.0 - Math.exp(-7.0 * dt)));
            arrowPos = arrowPos == null ? home : arrowPos;
            arrowPos = arrowPos.add(flyPos.subtract(arrowPos).scale(1.0 - Math.exp(-9.0 * dt)));

            if (flyPos.distanceTo(home) < 1.3) {
                send("arrowcraft " + outputId); // 交付：服务端真正扣料产出
                active = false;
            }
        }
    }

    private static String uiPath() {
        return small ? UI_PATH_2X2 : UI_PATH;
    }

    private static float panelHeight() {
        return small ? PANEL_H_2X2 : PANEL_H;
    }

    private static double[] slotCoord(int slot) {
        if (small) {
            // 9 宫格下标 → 2×2 本地坐标（相对配方包围盒左上角）
            int row = slot / 3 - smallRow;
            int col = slot % 3 - smallCol;
            int idx = Math.max(0, Math.min(3, row * 2 + col));
            return SLOT2_COORDS[idx];
        }
        return SLOT_COORDS[slot];
    }

    private static double[] outputCoord() {
        return small ? OUTPUT2_COORD : OUTPUT_COORD;
    }

    /** 面板实际宽度（按图片宽高比）。 */
    private static float worldWidth() {
        return panelHeight() * net.minecraft.client.tools.CursorArrowTexture.externalAspect(uiPath());
    }

    /** 某格子在面板（相机平面）里的世界坐标，和渲染一致。 */
    private static Vec3 slotWorldPos(Minecraft minecraft, int slot) {
        Camera camera = minecraft.gameRenderer.getMainCamera();
        Vec3 right = toVec(camera.leftVector()).scale(-1.0);
        Vec3 up = toVec(camera.upVector());
        double[] c = slotCoord(slot);
        Vec3 offset = right.scale((c[0] - 0.5) * worldWidth()).add(up.scale((0.5 - c[1]) * panelHeight()));
        return new Vec3(panelX, panelY, panelZ).add(offset);
    }

    /** 输出格的世界坐标。 */
    private static Vec3 outputWorldPos(Minecraft minecraft) {
        Camera camera = minecraft.gameRenderer.getMainCamera();
        Vec3 right = toVec(camera.leftVector()).scale(-1.0);
        Vec3 up = toVec(camera.upVector());
        double[] c = outputCoord();
        Vec3 offset = right.scale((c[0] - 0.5) * worldWidth()).add(up.scale((0.5 - c[1]) * panelHeight()));
        return new Vec3(panelX, panelY, panelZ).add(offset);
    }

    // ------------------------------------------------------------------
    // 渲染
    // ------------------------------------------------------------------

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
        Vec3 origin = new Vec3(panelX, panelY, panelZ).subtract(camera.position());

        // UI 图片作为背板（2×2 用背包合成台，3×3 用工作台）
        Identifier ui = net.minecraft.client.tools.CursorArrowTexture.loadExternal(minecraft, uiPath());
        if (ui != null) {
            textureRect(buffers, matrix, origin, right, up, worldWidth(), panelHeight(), ui);
        }

        float iconSize = panelHeight() * (small ? 0.20F : 0.15F);

        // 已放入的材料：按配方顺序，显示在对应格子里
        for (int i = 0; i < placed && i < order.size(); i++) {
            int slot = order.get(i);
            Vec3 slotPos = slotWorldPos(minecraft, slot).subtract(camera.position());
            Identifier icon = net.minecraft.client.tools.CursorArrowTexture.getItemIcon(minecraft, materials.get(slot).getItem());
            if (icon != null) {
                texture(buffers, matrix, slotPos.add(up.scale(0.002)), right, up, iconSize, icon);
            }
        }

        // 成品
        if (phase >= 2) {
            Vec3 outPos = outputWorldPos(minecraft).subtract(camera.position());
            Identifier icon = net.minecraft.client.tools.CursorArrowTexture.getItemIcon(minecraft, output);
            if (icon != null) {
                texture(buffers, matrix, outPos.add(up.scale(0.002)), right, up, iconSize, icon);
            }
        }

        // 绿箭头（携带中的材料 / 成品）
        if (arrowPos != null) {
            Identifier green = net.minecraft.client.tools.CursorArrowTexture.getSolid(
                    minecraft, CursorArrow.mask(), CursorArrow.maskSize(), COLOR);
            if (green != null) {
                texture(buffers, matrix, arrowPos.subtract(camera.position()), right, up, 0.34F, green);
            }
        }

        // 飞行中的物品
        if (flyPos != null && phase != 1) {
            Identifier icon = net.minecraft.client.tools.CursorArrowTexture.getItemIcon(minecraft, output);
            if (icon != null) {
                texture(buffers, matrix, flyPos.subtract(camera.position()), right, up, iconSize, icon);
            }
        }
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
