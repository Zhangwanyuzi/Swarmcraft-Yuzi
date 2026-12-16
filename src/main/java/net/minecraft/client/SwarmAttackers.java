package net.minecraft.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.Random;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3fc;

/**
 * 工程5：玩家身边漂浮的 4 个红色箭头，唯一职责是「攻击」。
 *
 * <p>它们活在<strong>世界坐标</strong>里，绕玩家缓慢漂浮（约 1.6~2.6 格），不绑定视角。
 *
 * <p>行为分两种：
 * <ul>
 *   <li><b>防御模式</b>（没有敌人）：继续漂浮，随时准备出手；
 *       半径 {@link ArrowSettings#defenseRadius}（0~50）内的任何敌对生物都会被锁定。</li>
 *   <li><b>攻击模式</b>（有敌人）：四支箭头飞向目标，各自按节奏挥砍——
 *       有剑 0.65 秒一次横扫，空手 0.30 秒一次跳劈暴击（数值与工程4 一致，
 *       走同一个 {@code /arrowattack} 由服务端结算）。</li>
 * </ul>
 *
 * <p>不需要任何按键，全自动。
 */
public final class SwarmAttackers {
    /** 箭头数量。 */
    private static final int COUNT = 4;
    /** 箭头上限（实际数量由控制台「攻击蜂群数量」决定）。 */
    private static final int MAX = 50;
    /** 颜色 #E60000。 */
    private static final int COLOR = 0xE60000;
    /** 箭头世界尺寸（格）。 */
    private static final float ARROW_SIZE = 0.34F;
    /** 漂浮半径范围（离玩家）。 */
    private static final double ORBIT_MIN = 1.6;
    private static final double ORBIT_MAX = 2.6;
    /** 防御模式下绕玩家的角速度（弧度/秒）。 */
    private static final double ORBIT_SPEED = 0.55;
    /** 攻击时贴到目标多近才开始挥砍。 */
    private static final double STRIKE_RANGE = 2.5;

    private static final Random RANDOM = new Random();
    private static final Cursor[] CURSORS = new Cursor[MAX];

    /** 当前锁定的目标（null = 防御模式）。 */
    private static LivingEntity target;
    private static int retargetTimer;

    static {
        for (int i = 0; i < MAX; i++) {
            CURSORS[i] = new Cursor(i);
        }
    }

    private SwarmAttackers() {
    }

    private static final class Cursor {
        double angle;
        double radius;
        double baseHeight;
        double angleSpeed;
        double phase;
        double cooldown;
        int targetId = -1;
        Vec3 pos;

        Cursor(int index) {
            this.angle = index * Math.PI * 2.0 / MAX;
            this.radius = ORBIT_MIN + (ORBIT_MAX - ORBIT_MIN) * (index % 3) / 2.0;
            this.baseHeight = 0.35 + index * 0.12;
            this.angleSpeed = ORBIT_SPEED * ((index % 2 == 0) ? 1.0 : -1.0);
            this.phase = RANDOM.nextDouble() * Math.PI * 2.0;
        }

        void moveTo(Vec3 desired, double rate, double dt) {
            double follow = 1.0 - Math.exp(-rate * dt);
            if (this.pos == null) {
                this.pos = desired;
            } else {
                this.pos = this.pos.add(desired.subtract(this.pos).scale(follow));
            }
        }

        /** 锁定的目标还活着且在范围内就返回它，否则返回 null。 */
        LivingEntity resolveTarget(Minecraft minecraft, double radius) {
            if (this.targetId == -1) {
                return null;
            }

            LivingEntity entity = minecraft.level.getEntity(this.targetId) instanceof LivingEntity living ? living : null;
            if (entity == null || !entity.isAlive() || entity.distanceToSqr(minecraft.player) > (radius + 8.0) * (radius + 8.0)) {
                return null;
            }

            return entity;
        }
    }

    /** 每帧调用：推进 AI 并渲染。 */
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

        Identifier textureId = net.minecraft.client.tools.CursorArrowTexture.getSolid(
                minecraft, CursorArrow.mask(), CursorArrow.maskSize(), COLOR);
        if (textureId == null) {
            return;
        }

        double dt = Mth.clamp(minecraft.getDeltaTracker().getRealtimeDeltaTicks() / 20.0, 0.0, 0.05);
        if (dt <= 0.0) {
            return;
        }

        int count = Math.min(MAX, Math.max(0, ArrowSettings.attackCount));
        if (count <= 0) {
            return;
        }

        updateAi(minecraft, dt, count);

        Matrix4f matrix = pose.last().pose();

        Vec3 right = toVec(camera.leftVector()).scale(-1.0);
        Vec3 up = toVec(camera.upVector());

        for (int index = 0; index < count && index < CURSORS.length; index++) {
            Cursor cursor = CURSORS[index];
            if (cursor.pos == null) {
                continue;
            }

            // 红色拖尾（会 flush 自己的 buffer，所以箭头 consumer 必须在这之后再取）
            ArrowTrails.update(3000 + index, cursor.pos);
            ArrowTrails.render(buffers, matrix, camera, 3000 + index, COLOR);

            VertexConsumer consumer = buffers.getBuffer(RenderTypes.textPolygonOffset(textureId));
            Vec3 base = cursor.pos.subtract(camera.position());

            double half = ARROW_SIZE * 0.5;
            Vec3 topLeft = base.add(right.scale(-half)).add(up.scale(half));
            Vec3 topRight = topLeft.add(right.scale(half * 2.0));
            Vec3 bottomLeft = topLeft.add(up.scale(-half * 2.0));
            Vec3 bottomRight = bottomLeft.add(right.scale(half * 2.0));

            quad(consumer, matrix, topLeft, bottomLeft, bottomRight, topRight,
                    0.0F, 0.0F, 0.0F, 1.0F, 1.0F, 1.0F, 1.0F, 0.0F);
            quad(consumer, matrix, topRight, bottomRight, bottomLeft, topLeft,
                    1.0F, 0.0F, 1.0F, 1.0F, 0.0F, 1.0F, 0.0F, 0.0F);
            buffers.endBatch(RenderTypes.textPolygonOffset(textureId));
        }
    }

    /** 索敌 + 每支箭头的漂浮/突进/挥砍。 */
    private static void updateAi(Minecraft minecraft, double dt, int count) {
        var player = minecraft.player;
        double radius = ArrowSettings.defenseRadius;
        Vec3 playerPos = player.position();
        long time = minecraft.level.getGameTime();
        double interval = hasSword(player) ? 0.65 : 0.30;

        if (retargetTimer-- <= 0) {
            retargetTimer = 5;
            refreshAssignments(minecraft, radius, count);
        }

        for (int index = 0; index < count; index++) {
            Cursor cursor = CURSORS[index];
            LivingEntity locked = cursor.resolveTarget(minecraft, radius);

            if (locked != null) {
                Vec3 around = new Vec3(
                        Math.cos(cursor.angle) * 1.1,
                        locked.getBbHeight() * 0.5 + Math.sin(time * 0.05 + cursor.phase) * 0.35,
                        Math.sin(cursor.angle) * 1.1);
                Vec3 desired = locked.position().add(around);
                cursor.angle += cursor.angleSpeed * 0.6 * dt;
                cursor.moveTo(desired, 9.0, dt);

                cursor.cooldown -= dt;
                Vec3 aim = locked.position().add(0.0, locked.getBbHeight() * 0.5, 0.0);
                if (cursor.cooldown <= 0.0 && cursor.pos.distanceTo(aim) <= STRIKE_RANGE) {
                    cursor.cooldown = interval;
                    if (minecraft.player.connection != null) {
                        minecraft.player.connection.sendCommand("arrowattack " + locked.getId());
                    }
                }
            } else {
                cursor.angle += cursor.angleSpeed * dt;
                double bob = Math.sin(time * 0.06 + cursor.phase) * 0.35;
                Vec3 desired = playerPos.add(new Vec3(
                        Math.cos(cursor.angle) * cursor.radius,
                        player.getBbHeight() * 0.6 + cursor.baseHeight + bob,
                        Math.sin(cursor.angle) * cursor.radius));
                cursor.moveTo(desired, 3.5, dt);
                cursor.cooldown = 0.0;
            }
        }
    }

    /**
     * 一个目标只派一个箭头：按「离玩家最近」的顺序给目标分配最近的空闲箭头。
     * 目标多于箭头时，多出来的目标这轮不管。
     */
    private static void refreshAssignments(Minecraft minecraft, double radius, int count) {
        for (int index = 0; index < count; index++) {
            Cursor cursor = CURSORS[index];
            if (cursor.targetId != -1 && cursor.resolveTarget(minecraft, radius) == null) {
                cursor.targetId = -1;
            }
        }

        if (!ArrowSettings.defenseEnabled()) {
            for (int index = 0; index < count; index++) {
                CURSORS[index].targetId = -1;
            }

            return;
        }

        java.util.List<LivingEntity> candidates = collectTargets(minecraft, radius);
        for (LivingEntity candidate : candidates) {
            if (isClaimed(candidate.getId(), count)) {
                continue;
            }

            Cursor best = null;
            double bestDistance = Double.MAX_VALUE;
            for (int index = 0; index < count; index++) {
                Cursor cursor = CURSORS[index];
                if (cursor.targetId != -1) {
                    continue;
                }

                double distance = cursor.pos == null ? 0.0 : cursor.pos.distanceToSqr(candidate.position());
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = cursor;
                }
            }

            if (best == null) {
                return;
            }

            best.targetId = candidate.getId();
            best.cooldown = RANDOM.nextDouble() * 0.12;
        }
    }

    private static boolean isClaimed(int entityId, int count) {
        for (int index = 0; index < count; index++) {
            if (CURSORS[index].targetId == entityId) {
                return true;
            }
        }

        return false;
    }

    /** 半径内所有符合当前模式的目标，按离玩家由近到远排序。 */
    private static java.util.List<LivingEntity> collectTargets(Minecraft minecraft, double radius) {
        AABB box = minecraft.player.getBoundingBox().inflate(radius);
        java.util.List<LivingEntity> found = new java.util.ArrayList<>();

        for (LivingEntity entity : minecraft.level.getEntitiesOfClass(LivingEntity.class, box)) {
            if (entity == minecraft.player || !entity.isAlive() || entity.isSpectator()) {
                continue;
            }

            if (entity.distanceToSqr(minecraft.player) > radius * radius) {
                continue;
            }

            if (!accepts(entity, minecraft)) {
                continue;
            }

            found.add(entity);
        }

        found.sort(java.util.Comparator.comparingDouble(entity -> entity.distanceToSqr(minecraft.player)));
        return found;
    }

    /** 目标类型筛选：0 全部（含玩家）、1 除玩家外所有生物、2 只打敌对生物。 */
    private static boolean accepts(LivingEntity entity, Minecraft minecraft) {
        return switch (ArrowSettings.targetMode) {
            case 0 -> true;
            case 1 -> entity != minecraft.player;
            default -> entity instanceof Enemy;
        };
    }

    private static boolean hasSword(net.minecraft.client.player.LocalPlayer player) {
        Item[] swords = {
                Items.NETHERITE_SWORD, Items.DIAMOND_SWORD, Items.GOLDEN_SWORD,
                Items.IRON_SWORD, Items.STONE_SWORD, Items.WOODEN_SWORD
        };
        for (Item sword : swords) {
            for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
                ItemStack stack = player.getInventory().getItem(slot);
                if (!stack.isEmpty() && stack.is(sword)) {
                    return true;
                }
            }
        }

        return false;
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
