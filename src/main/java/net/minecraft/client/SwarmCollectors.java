package net.minecraft.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3fc;

/**
 * 工程6：绿色（#99FFC5）交互指针，第一阶段只做「收集掉落物」。
 *
 * <p>行为：
 * <ul>
 *   <li>空闲时绕玩家漂浮；</li>
 *   <li>半径 = 控制台的「拾取半径」，范围内出现掉落物 → 派最近的空闲绿箭头飞过去；</li>
 *   <li>贴到掉落物后给服务端发 {@code /arrowpick <实体id>}（工程2 已经实现的原版拾取）；</li>
 *   <li>捡起后箭头**带着该物品的图标**（直接烘进箭头贴图）飞回玩家，交付后变回普通绿箭头。</li>
 * </ul>
 */
public final class SwarmCollectors {
    /** 上限（实际数量由控制台「绿箭头数量」决定）。 */
    private static final int MAX = 100;
    private static final int COLOR = 0x99FFC5;
    private static final float ARROW_SIZE = 0.30F;
    private static final double ORBIT_MIN = 1.8;
    private static final double ORBIT_MAX = 3.0;
    private static final double ORBIT_SPEED = 0.5;
    /** 贴到掉落物多近算捡到。 */
    private static final double REACH = 1.2;
    /** 飞回玩家多近算交付。 */
    private static final double DELIVER = 1.6;

    private static final Cursor[] CURSORS = new Cursor[MAX];

    static {
        for (int i = 0; i < MAX; i++) {
            CURSORS[i] = new Cursor(i);
        }
    }

    private SwarmCollectors() {
    }

    private static final class Cursor {
        double angle;
        double radius;
        double baseHeight;
        double angleSpeed;
        double phase;
        Vec3 pos;
        /** 正在前往的掉落物实体 id（-1 = 没有）。 */
        int targetId = -1;
        /** 是否已经捡起、正在送回。 */
        boolean carrying;
        ItemStack carried = ItemStack.EMPTY;

        Cursor(int index) {
            this.angle = index * Math.PI * 2.0 / MAX;
            this.radius = ORBIT_MIN + (ORBIT_MAX - ORBIT_MIN) * (index % 4) / 3.0;
            this.baseHeight = 0.3 + (index % 6) * 0.1;
            this.angleSpeed = ORBIT_SPEED * ((index % 2 == 0) ? 1.0 : -1.0);
            this.phase = index * 0.7;
        }

        void moveTo(Vec3 desired, double rate, double dt) {
            double follow = 1.0 - Math.exp(-rate * dt);
            if (this.pos == null) {
                this.pos = desired;
            } else {
                this.pos = this.pos.add(desired.subtract(this.pos).scale(follow));
            }
        }
    }

    public static void submit(PoseStack pose, MultiBufferSource.BufferSource buffers) {
        if (!ArrowSettings.modEnabled) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null || minecraft.level == null) {
            return;
        }

        Camera camera = minecraft.gameRenderer.getMainCamera();
        if (!camera.isInitialized()) {
            return;
        }

        double dt = Mth.clamp(minecraft.getDeltaTracker().getRealtimeDeltaTicks() / 20.0, 0.0, 0.05);
        if (dt <= 0.0) {
            return;
        }

        int count = Math.min(MAX, Math.max(0, ArrowSettings.greenCount));
        for (int i = count; i < MAX; i++) {
            CURSORS[i].targetId = -1;
            CURSORS[i].carrying = false;
            CURSORS[i].carried = ItemStack.EMPTY;
        }

        if (count <= 0) {
            return;
        }

        updateAi(minecraft, dt, count);

        Matrix4f matrix = pose.last().pose();
        Vec3 right = toVec(camera.leftVector()).scale(-1.0);
        Vec3 up = toVec(camera.upVector());

        Identifier plain = net.minecraft.client.tools.CursorArrowTexture.getSolid(
                minecraft, CursorArrow.mask(), CursorArrow.maskSize(), COLOR);

        for (int i = 0; i < count; i++) {
            Cursor cursor = CURSORS[i];
            if (cursor.pos == null) {
                continue;
            }

            // 绿色拖尾
            ArrowTrails.update(2000 + i, cursor.pos);
            ArrowTrails.render(buffers, matrix, camera, 2000 + i, COLOR);

            Identifier textureId = plain;
            if (cursor.carrying && !cursor.carried.isEmpty()) {
                textureId = net.minecraft.client.tools.CursorArrowTexture.getTinted(
                        minecraft, CursorArrow.mask(), CursorArrow.maskSize(), cursor.carried.getItem(), COLOR);
            }

            if (textureId == null) {
                continue;
            }

            Vec3 base = cursor.pos.subtract(camera.position());
            double half = ARROW_SIZE * 0.5;
            Vec3 topLeft = base.add(right.scale(-half)).add(up.scale(half));
            Vec3 topRight = topLeft.add(right.scale(half * 2.0));
            Vec3 bottomLeft = topLeft.add(up.scale(-half * 2.0));
            Vec3 bottomRight = bottomLeft.add(right.scale(half * 2.0));

            VertexConsumer consumer = buffers.getBuffer(RenderTypes.textPolygonOffset(textureId));
            quad(consumer, matrix, topLeft, bottomLeft, bottomRight, topRight,
                    0.0F, 0.0F, 0.0F, 1.0F, 1.0F, 1.0F, 1.0F, 0.0F);
            quad(consumer, matrix, topRight, bottomRight, bottomLeft, topLeft,
                    1.0F, 0.0F, 1.0F, 1.0F, 0.0F, 1.0F, 0.0F, 0.0F);
            buffers.endBatch(RenderTypes.textPolygonOffset(textureId));
        }
    }

    private static void updateAi(Minecraft minecraft, double dt, int count) {
        var player = minecraft.player;
        var level = minecraft.level;
        long time = level.getGameTime();
        double radius = ArrowSettings.pickRadius;
        // 仅在生存模式「正在采集」时扩大回收半径（否则尊重拾取半径，0=关闭）
        if (ArrowSettings.isSurvival() && (SurvivalPlanner.isGathering() || CollectList.isGathering())) {
            radius = Math.max(radius, 50);
        }

        // 已经被某个箭头盯上的掉落物，不再重复分配
        Set<Integer> claimed = new HashSet<>();
        for (int i = 0; i < count; i++) {
            if (!CURSORS[i].carrying && CURSORS[i].targetId != -1) {
                claimed.add(CURSORS[i].targetId);
            }
        }

        List<ItemEntity> nearby = new ArrayList<>();
        if (radius > 0) {
            AABB box = player.getBoundingBox().inflate(radius);
            for (ItemEntity entity : level.getEntitiesOfClass(ItemEntity.class, box)) {
                if (entity.isAlive() && !entity.getItem().isEmpty()
                        && entity.distanceToSqr(player) <= radius * radius) {
                    nearby.add(entity);
                }
            }

            nearby.sort((a, b) -> Double.compare(a.distanceToSqr(player), b.distanceToSqr(player)));
        }

        for (int i = 0; i < count; i++) {
            Cursor cursor = CURSORS[i];

            // ---- 送回阶段 ----
            if (cursor.carrying) {
                Vec3 home = player.position().add(0.0, player.getBbHeight() * 0.7, 0.0);
                cursor.moveTo(home, 8.0, dt);
                if (cursor.pos.distanceTo(home) < DELIVER) {
                    cursor.carrying = false;
                    cursor.carried = ItemStack.EMPTY;
                }

                continue;
            }

            // ---- 前往掉落物 ----
            if (cursor.targetId != -1) {
                ItemEntity item = level.getEntity(cursor.targetId) instanceof ItemEntity found ? found : null;
                if (item == null || !item.isAlive() || item.getItem().isEmpty()) {
                    cursor.targetId = -1;
                } else {
                    Vec3 aim = item.position().add(0.0, item.getBbHeight() * 0.5, 0.0);
                    cursor.moveTo(aim, 10.0, dt);
                    if (cursor.pos.distanceTo(aim) < REACH) {
                        ItemStack stack = item.getItem().copy();
                        stack.setCount(1);
                        cursor.carried = stack;
                        cursor.carrying = true;
                        cursor.targetId = -1;
                        if (player.connection != null) {
                            player.connection.sendCommand("arrowpick " + item.getId());
                        }
                    }

                    continue;
                }
            }

            // ---- 分配新目标 ----
            if (cursor.targetId == -1) {
                for (ItemEntity candidate : nearby) {
                    if (claimed.contains(candidate.getId())) {
                        continue;
                    }

                    claimed.add(candidate.getId());
                    cursor.targetId = candidate.getId();
                    break;
                }
            }

            // ---- 空闲漂浮 ----
            if (cursor.targetId == -1) {
                cursor.angle += cursor.angleSpeed * dt;
                double bob = Math.sin(time * 0.05 + cursor.phase) * 0.3;
                Vec3 orbit = player.position().add(new Vec3(
                        Math.cos(cursor.angle) * cursor.radius,
                        player.getBbHeight() * 0.6 + cursor.baseHeight + bob,
                        Math.sin(cursor.angle) * cursor.radius));
                cursor.moveTo(orbit, 3.5, dt);
            }
        }
    }

    private static void quad(VertexConsumer consumer, Matrix4f matrix,
                             Vec3 p0, Vec3 p1, Vec3 p2, Vec3 p3,
                             float u0, float v0, float u1, float v1,
                             float u2, float v2, float u3, float v3) {
        vertex(consumer, matrix, p0, u0, v0);
        vertex(consumer, matrix, p1, u1, v1);
        vertex(consumer, matrix, p2, u2, v2);
        vertex(consumer, matrix, p3, u3, v3);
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
}
