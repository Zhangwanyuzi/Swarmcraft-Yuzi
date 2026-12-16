package net.minecraft.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3fc;

/**
 * 按 U 召唤的光标箭头：红色填充 + 黑色描边，悬在玩家脸前 1 格，阻尼跟随头部朝向。
 *
 * 它是真正的世界物体（3D 公告板）：在 LevelRenderer 的世界渲染阶段提交一个面向相机的
 * 贴图四边形，因此有透视大小、会被方块和玩家自己遮挡，F5 第三人称下就在角色脸前飘。
 * 但它没有任何实体语义：不注册 Entity、没有碰撞箱、没有血量、不参与网络同步。
 */
public final class CursorArrow {
    private static final String[] MASK = {
        "................................",
        "................................",
        "................................",
        ".....BBBB.......................",
        ".....BBBBBBB....................",
        ".....BBRRBBBBB..................",
        ".....BBBRRRBBBBB................",
        "......BBRRRRRRBBBB..............",
        "......BBRRRRRRRRBBBBB...........",
        "......BBRRRRRRRRRRBBBBB.........",
        ".......BBRRRRRRRRRRRBBBBB.......",
        ".......BBRRRRRRRRRRRRRRBBBB.....",
        ".......BBRRRRRRRRRRRRRRRRBBBB...",
        ".......BBBRRRRRRRRRRRRRRRRRBB...",
        "........BBRRRRRRRRRRRRRRRBBBB...",
        "........BBRRRRRRRRRRRBBBBBBB....",
        "........BBRRRRRRRRBBBBBBB.......",
        ".........BBRRRRRRBBBB...........",
        ".........BBRRRRRBB..............",
        ".........BBRRRRRBB..............",
        ".........BBBRRRRBB..............",
        "..........BBRRRBBB..............",
        "..........BBRRRBB...............",
        "..........BBRRRBB...............",
        "...........BBRRBB...............",
        "...........BBRBBB...............",
        "...........BBRBB................",
        "...........BBBBB................",
        "............BBB.................",
        "................................",
        "................................",
        "................................"
    };

    private static final int SIZE = 32;
    private static final int TIP_X = 5;
    private static final int TIP_Y = 3;
    private static final int RGB_RED = 0xF24822;
    private static final int RGB_BLACK = 0x141414;
    private static final Identifier TEXTURE = Identifier.fromNamespaceAndPath("mcp", "cursor_arrow");
    private static final float WIDTH = 0.42F;
    private static final float HEIGHT = 0.42F;
    private static final double DISTANCE = 1.0;
    private static final double MAX_LAG = Math.toRadians(80.0);
    /** 眼睛位置的跟随弹簧：负责走路时的顺滑，只需一点点拖尾（ω = 80 rad/s）。 */
    private static final double POS_SMOOTH = 45.0;   // 位置平滑速率（1/秒），一阶指数，任何 dt 都稳定
    private static final double DIR_SMOOTH = 30.0;   // 朝向平滑速率（1/秒）

    private static boolean enabled;
    /** 本次指令携带的物品（只用于左下角贴图）。 */
    private static net.minecraft.world.item.ItemStack carried = net.minecraft.world.item.ItemStack.EMPTY;
    /** 最近一次真正画出来的位置，给 HUD 上的物品贴图定位用。 */
    private static Vec3 lastAnchor = Vec3.ZERO;
    private static boolean lastVisible;
    private static Vec3 dir = Vec3.ZERO;
    private static Vec3 velocity = Vec3.ZERO;
    private static Vec3 eyeSmooth;
    private static Vec3 eyeVelocity = Vec3.ZERO;
    /** 飞行状态：0 待命（跟脸），1 飞向目标，2 飞回。 */
    private static int phase;
    private static Vec3 flightStart = Vec3.ZERO;
    private static Vec3 flightTarget = Vec3.ZERO;
    /** 去程要追随的实体 id（拾取/攻击），-1 表示固定坐标（放置/破坏）。 */
    private static int flightEntityId = -1;
    private static double flightElapsed;
    private static int outTicks = 1;
    private static int backTicks = 1;
    private static int hoverTicks;
    private static double hoverElapsed;
    private static String pendingAction = "R";
    /** true = 携带物贴图在「返程」显示（拾取模式），false = 在「去程」显示（放置/破坏）。 */
    private static boolean iconOnReturn;
    /** 攻击模式：目标位置列表、计时、间隔。 */
    private static Vec3 attackStart;
    private static double attackIntervalSec = 1.0;
    /** 当前锁定的目标实体 id（-1 = 没有）。 */
    private static int attackLockId = -1;
    /** 距离下一次挥砍还有多少秒。 */
    private static double attackCooldown;
    /** 玩家是否正按住 O。 */
    private static boolean attackHeld;
    /** true = 正在飞向攻击目标，落地后才开始挥砍（1 秒前摇）。 */
    private static boolean attackPending;
    private static Vec3 attackOrigin;
    private static BlockPos pendingPos;
    private static float alpha;

    private CursorArrow() {
    }

    /** 供工程5 复用同一套箭头掩膜。 */
    static String[] mask() {
        return MASK;
    }

    static int maskSize() {
        return SIZE;
    }

    /** 设置加载时套用上次的指针开关，不再触发保存。 */
    public static void applyLoadedEnabled(boolean value) {
        enabled = value;
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static void setEnabled(boolean value) {
        if (enabled == value) {
            return;
        }

        enabled = value;
        alpha = 0.0F;
        phase = 0;
        eyeSmooth = null;
        eyeVelocity = Vec3.ZERO;
        lastVisible = false;
        Minecraft minecraft = Minecraft.getInstance();
        if (enabled && minecraft != null && minecraft.player != null) {
            dir = minecraft.player.getLookAngle();
            velocity = Vec3.ZERO;
        }
    }

    /** 兼容旧的 U 键切换入口（现在 U 打开控制台了）。 */
    public static void toggle(Minecraft minecraft) {
        enabled = !enabled;
        alpha = 0.0F;
        if (enabled) {
            dir = minecraft.player == null ? new Vec3(0.0, 0.0, 1.0) : minecraft.player.getLookAngle();
            velocity = Vec3.ZERO;
            eyeSmooth = null;
            eyeVelocity = Vec3.ZERO;
            phase = 0;
        }

        if (minecraft.player != null) {
            minecraft.player.displayClientMessage(
                    Component.literal(enabled ? "光标箭头：开" : "光标箭头：关")
                            .withStyle(enabled ? ChatFormatting.RED : ChatFormatting.GRAY),
                    true);
        }
    }

    /** 在世界渲染阶段（相机相对坐标、PoseStack 为单位矩阵）提交这个公告板。 */
    public static void submit(PoseStack pose, MultiBufferSource.BufferSource buffers) {

        Minecraft minecraft = Minecraft.getInstance();

        lastVisible = false;
        if (!enabled || minecraft == null || minecraft.level == null || minecraft.player == null) {
            return;
        }

        Camera camera = minecraft.gameRenderer.getMainCamera();
        if (!camera.isInitialized()) {
            return;
        }

        DeltaTracker delta = minecraft.getDeltaTracker();

        Vec3 target = minecraft.player.getLookAngle();
        double dt = Mth.clamp(delta.getRealtimeDeltaTicks() / 20.0, 0.0, 0.05);
        update(target, dt);

        alpha = Mth.clamp(alpha + (float)dt * 6.0F, 0.0F, 1.0F);
        if (alpha <= 0.01F) {
            return;
        }

        // 眼睛位置：用帧插值 + 阻尼弹簧。直接取 getEyePosition() 只有 20Hz，走路会一格一格跳
        smoothEye(minecraft.player.getEyePosition(delta.getGameTimeDeltaPartialTick(false)), dt);
        Vec3 faceAnchor = eyeSmooth.add(dir.scale(DISTANCE));
        Vec3 anchor = applyFlight(faceAnchor, dt);

        // 若 1 格处正是实心方块（贴墙），不画，避免箭头插进墙里
        // 安全网：任何情况下箭头都不该离玩家太远，飞丢了就强制复位
        if (anchor.distanceTo(minecraft.player.position()) > 256.0) {
            phase = 0;
            attackLockId = -1;
            attackFlight = null;
            anchor = faceAnchor;
        }

        Level level = minecraft.level;
        BlockPos blockPos = BlockPos.containing(anchor);
        if (level.getBlockState(blockPos).canOcclude()) {
            return;
        }

        boolean carrying = !carried.isEmpty() && ArrowSettings.showCarriedItem
                && ((phase == 1 && !iconOnReturn) || (phase == 2 && iconOnReturn) || phase == 5);
        Identifier textureId = net.minecraft.client.tools.CursorArrowTexture.get(
                minecraft, MASK, SIZE, carrying ? carried.getItem() : net.minecraft.world.item.Items.AIR);
        if (textureId == null) {
            return;
        }

        Vec3 right = toVec(camera.leftVector()).scale(-1.0);
        Vec3 up = toVec(camera.upVector());
        Vec3 base = anchor.subtract(camera.position());

        float uTip = (float)TIP_X / (float)SIZE;
        float vTip = (float)TIP_Y / (float)SIZE;
        Vec3 topLeft = base.add(right.scale((double)(-uTip) * WIDTH)).add(up.scale((double)vTip * HEIGHT));
        Vec3 topRight = topLeft.add(right.scale(WIDTH));
        Vec3 bottomLeft = topLeft.add(up.scale(-HEIGHT));
        Vec3 bottomRight = bottomLeft.add(right.scale(WIDTH));

        lastAnchor = anchor;
        lastVisible = true;

        Matrix4f matrix = pose.last().pose();
        int a = Mth.clamp((int)(alpha * 255.0F), 0, 255);
        VertexConsumer consumer = buffers.getBuffer(RenderTypes.textPolygonOffset(textureId));

        // 两种绕序各画一遍，避免背面剔除导致看不见
        quad(consumer, matrix, topLeft, bottomLeft, bottomRight, topRight, a);

        // 背面那一遍往相机方向挪 0.01 格：既不与正面共面打架，又保证从任何角度都看得到
        Vec3 closer = base.subtract(toVec(camera.forwardVector()).scale(0.01));
        Vec3 closerTopLeft = closer.add(right.scale((double)(-uTip) * WIDTH)).add(up.scale((double)vTip * HEIGHT));
        Vec3 closerTopRight = closerTopLeft.add(right.scale(WIDTH));
        Vec3 closerBottomLeft = closerTopLeft.add(up.scale(-HEIGHT));
        Vec3 closerBottomRight = closerBottomLeft.add(right.scale(WIDTH));
        quad(consumer, matrix, closerTopLeft, closerTopRight, closerBottomRight, closerBottomLeft, a);

        buffers.endBatch(RenderTypes.textPolygonOffset(textureId));
    }

    private static void quad(VertexConsumer consumer, Matrix4f matrix, Vec3 p0, Vec3 p1, Vec3 p2, Vec3 p3, int alpha) {
        consumer.addVertex(matrix, (float)p0.x, (float)p0.y, (float)p0.z).setColor(255, 255, 255, alpha).setUv(0.0F, 0.0F).setLight(LightTexture.FULL_BRIGHT);
        consumer.addVertex(matrix, (float)p1.x, (float)p1.y, (float)p1.z).setColor(255, 255, 255, alpha).setUv(0.0F, 1.0F).setLight(LightTexture.FULL_BRIGHT);
        consumer.addVertex(matrix, (float)p2.x, (float)p2.y, (float)p2.z).setColor(255, 255, 255, alpha).setUv(1.0F, 1.0F).setLight(LightTexture.FULL_BRIGHT);
        consumer.addVertex(matrix, (float)p3.x, (float)p3.y, (float)p3.z).setColor(255, 255, 255, alpha).setUv(1.0F, 0.0F).setLight(LightTexture.FULL_BRIGHT);
    }

    /**
     * 按 I：扫描前方 180°、半径 {@link ArrowSettings#pickRadius} 内的掉落物，
     * 飞到最近的那个位置捡起来，返程时箭头携带该物品的图标。
     * 半径为 0（滑动条显示「关闭」）时按 I 没有任何反应。
     */
    public static void startPick(Minecraft minecraft) {
        if (minecraft == null || minecraft.player == null || minecraft.level == null) {
            return;
        }

        if (!ArrowSettings.pickEnabled()) {
            return;
        }

        if (phase != 0) {
            minecraft.player.displayClientMessage(Component.literal("箭头还没归位，等一下再捡").withStyle(ChatFormatting.GRAY), true);
            return;
        }

        // 按 I 即视为要用指针：自动打开并写进配置
        if (!enabled) {
            setEnabled(true);
        }

        net.minecraft.world.entity.item.ItemEntity target = findPickTarget(minecraft);
        if (target == null) {
            minecraft.player.displayClientMessage(
                    Component.literal("前方 " + ArrowSettings.pickRadius + " 格内没有掉落物").withStyle(ChatFormatting.GRAY), true);
            return;
        }

        net.minecraft.world.item.ItemStack stack = target.getItem().copy();
        stack.setCount(1);
        carried = stack;
        iconOnReturn = true;
        pendingAction = "P";
        pendingPos = target.blockPosition();
        flightStart = eyeSmooth == null ? facePoint() : eyeSmooth;
        flightTarget = target.position().add(0.0, target.getBbHeight() * 0.5, 0.0);
        outTicks = net.minecraft.server.commands.ArrowCommand.FLIGHT_TICKS;
        backTicks = outTicks;
        phase = 1;
        flightElapsed = 0.0;
        hoverTicks = 0;
        hoverElapsed = 0.0;
        minecraft.player.connection.sendCommand("arrowpick " + target.getId());
    }

    /** 前方 180° 扇形内最近的掉落物。 */
    private static net.minecraft.world.entity.item.ItemEntity findPickTarget(Minecraft minecraft) {
        net.minecraft.client.player.LocalPlayer player = minecraft.player;
        double radius = ArrowSettings.pickRadius;
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();

        net.minecraft.world.entity.item.ItemEntity best = null;
        double bestDistance = Double.MAX_VALUE;

        for (net.minecraft.world.entity.item.ItemEntity entity : minecraft.level.getEntitiesOfClass(
                net.minecraft.world.entity.item.ItemEntity.class, player.getBoundingBox().inflate(radius))) {
            if (!entity.isAlive() || entity.getItem().isEmpty()) {
                continue;
            }

            Vec3 delta = entity.position().subtract(eye);
            double distance = delta.length();
            if (distance > radius || distance < 1.0E-4) {
                continue;
            }

            if (delta.scale(1.0 / distance).dot(look) < 0.0) {
                continue;
            }

            if (distance < bestDistance) {
                bestDistance = distance;
                best = entity;
            }
        }

        return best;
    }
    /**
     * 按住 O 持续攻击。
     *
     * <ul>
     *   <li>按下瞬间立刻打一次（瞬发），之后每隔 1.2 秒（有剑）/ 1.0 秒（空手）再打一次</li>
     *   <li>只锁定「离玩家最近的」那个生物；一旦锁定，玩家不松手就一直打它，
     *       哪怕它跑出攻击范围、哪怕别的生物更近</li>
     *   <li>锁定目标死亡后自动切到下一个最近的生物</li>
     *   <li>松开 O 立即停手并返航</li>
     * </ul>
     */
    public static void setAttackHeld(Minecraft minecraft, boolean down) {
        if (minecraft == null || minecraft.player == null || minecraft.level == null) {
            return;
        }

        boolean wasHeld = attackHeld;
        attackHeld = down;

        if (down && !wasHeld) {
            beginAttack(minecraft);
        } else if (!down && wasHeld) {
            endAttack();
        }
    }

    private static void beginAttack(Minecraft minecraft) {
        if (!ArrowSettings.attackEnabled() || phase != 0) {
            return;
        }

        net.minecraft.world.entity.LivingEntity target = nearestTarget(minecraft);
        if (target == null) {
            minecraft.player.displayClientMessage(
                    Component.literal("前方 " + ArrowSettings.attackRadius + " 格内没有生物").withStyle(ChatFormatting.GRAY), true);
            return;
        }

        if (!enabled) {
            enabled = true;
        }

        attackLockId = target.getId();
        carried = clientSword(minecraft);
        iconOnReturn = false;
        attackIntervalSec = carried.isEmpty() ? 0.3 : 0.65;
        attackPending = true;
        attackOrigin = eyeSmooth == null ? facePoint() : eyeSmooth;
        attackFlight = null;
        attackLastPos = null;

        // 前摇：先带着剑飞过去，落地后才开始挥砍
        flightStart = attackOrigin;
        flightTarget = target.position().add(0.0, target.getBbHeight() * 0.5, 0.0);
        flightEntityId = target.getId();
        flightEntityId = target.getId();
        outTicks = net.minecraft.server.commands.ArrowCommand.FLIGHT_TICKS;
        backTicks = outTicks;
        phase = 1;
        flightElapsed = 0.0;
    }

    private static void endAttack() {
        if (attackPending) {
            attackPending = false;
            flightStart = attackOrigin == null ? flightTarget : attackOrigin;
            phase = 2;
            flightElapsed = 0.0;
            attackLockId = -1;
            return;
        }

        if (phase != 5) {
            return;
        }

        Vec3 last = attackFlight != null ? attackFlight
                : (attackLastPos != null ? attackLastPos : (attackOrigin != null ? attackOrigin : facePoint()));
        flightStart = attackOrigin == null ? last : attackOrigin;
        flightTarget = last;
        phase = 2;
        flightElapsed = 0.0;
        attackLockId = -1;
    }

    private static Vec3 attackLastPos;
    private static Vec3 attackFlight;

    /** 锁定的目标还活着就继续锁；死了就切下一个最近的；都没有就结束。 */
    private static net.minecraft.world.entity.LivingEntity resolveLocked(Minecraft minecraft) {
        if (attackLockId >= 0 && minecraft.level.getEntity(attackLockId) instanceof net.minecraft.world.entity.LivingEntity locked
                && locked.isAlive()) {
            return locked;
        }

        net.minecraft.world.entity.LivingEntity next = nearestTarget(minecraft);
        if (next == null) {
            return null;
        }

        attackLockId = next.getId();
        return next;
    }

    /** 前方 180°、攻击半径内离玩家最近的活着的生物。 */
    private static net.minecraft.world.entity.LivingEntity nearestTarget(Minecraft minecraft) {
        net.minecraft.client.player.LocalPlayer player = minecraft.player;
        double radius = ArrowSettings.attackRadius;
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();

        net.minecraft.world.entity.LivingEntity best = null;
        double bestDistance = Double.MAX_VALUE;

        for (net.minecraft.world.entity.LivingEntity entity : minecraft.level.getEntitiesOfClass(
                net.minecraft.world.entity.LivingEntity.class, player.getBoundingBox().inflate(radius))) {
            if (entity == player || !entity.isAlive() || entity.isSpectator()) {
                continue;
            }

            Vec3 delta = entity.position().add(0.0, entity.getBbHeight() * 0.5, 0.0).subtract(eye);
            double distance = delta.length();
            if (distance > radius || distance < 1.0E-4) {
                continue;
            }

            if (delta.scale(1.0 / distance).dot(look) < 0.0) {
                continue;
            }

            if (distance < bestDistance) {
                bestDistance = distance;
                best = entity;
            }
        }

        return best;
    }

    /** 客户端这边判断"箭头用的是哪把剑"，只为了显示图标。 */
    private static net.minecraft.world.item.ItemStack clientSword(Minecraft minecraft) {
        net.minecraft.world.item.Item[] order = {
                net.minecraft.world.item.Items.NETHERITE_SWORD,
                net.minecraft.world.item.Items.DIAMOND_SWORD,
                net.minecraft.world.item.Items.GOLDEN_SWORD,
                net.minecraft.world.item.Items.IRON_SWORD,
                net.minecraft.world.item.Items.STONE_SWORD,
                net.minecraft.world.item.Items.WOODEN_SWORD
        };
        for (net.minecraft.world.item.Item sword : order) {
            for (int slot = 0; slot < minecraft.player.getInventory().getContainerSize(); slot++) {
                net.minecraft.world.item.ItemStack stack = minecraft.player.getInventory().getItem(slot);
                if (!stack.isEmpty() && stack.is(sword)) {
                    return stack;
                }
            }
        }

        return net.minecraft.world.item.ItemStack.EMPTY;
    }
    public static boolean onCommand(String line) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null) {
            return true;
        }

        String text = line.trim();
        if (text.startsWith("/")) {
            text = text.substring(1);
        }

        String[] parts = text.split("\\s+");
        if (parts.length != 6 || !parts[0].equalsIgnoreCase("arrow")) {
            return true;
        }

        String action = parts[5];
        if (!action.equalsIgnoreCase("L") && !action.equalsIgnoreCase("R")) {
            return true;
        }

        // 收到 /arrow 就说明要用指针：自动打开（并写进配置），否则会出现"指令生效但看不见箭头"
        if (!enabled) {
            setEnabled(true);
        }

        if (phase != 0) {
            minecraft.player.displayClientMessage(Component.literal("箭头还没归位，等一下再下指令").withStyle(ChatFormatting.GRAY), true);
            return false;
        }

        try {
            double bx = parseCoordinate(parts[2], Mth.floor(minecraft.player.getX()));
            double by = parseCoordinate(parts[3], Mth.floor(minecraft.player.getY()));
            double bz = parseCoordinate(parts[4], Mth.floor(minecraft.player.getZ()));
            Vec3 target = new Vec3(bx + 0.5, by + 0.5, bz + 0.5);
            iconOnReturn = false;
            pendingAction = action.toUpperCase();
            pendingPos = new BlockPos((int)bx, (int)by, (int)bz);

            carried = resolveItem(parts[1]);

            flightStart = eyeSmooth == null ? facePoint() : applyFlight(facePoint(), 0.0);
            flightTarget = target;
            flightEntityId = -1;
            outTicks = net.minecraft.server.commands.ArrowCommand.FLIGHT_TICKS;
            backTicks = outTicks;
            flightElapsed = 0.0;
            phase = 1;
            return true;
        } catch (Exception exception) {
            System.out.println("[CursorArrow] 解析 /arrow 失败: " + exception);
            return true;
        }
    }

    private static net.minecraft.world.item.ItemStack resolveItem(String name) {
        if (name.equalsIgnoreCase("none")) {
            return net.minecraft.world.item.ItemStack.EMPTY;
        }

        try {
            net.minecraft.resources.Identifier id = net.minecraft.resources.Identifier.parse(name);
            net.minecraft.world.item.Item item = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(id)
                    .map(net.minecraft.core.Holder::value).orElse(null);
            return item == null ? net.minecraft.world.item.ItemStack.EMPTY : new net.minecraft.world.item.ItemStack(item);
        } catch (Exception exception) {
            return net.minecraft.world.item.ItemStack.EMPTY;
        }
    }

    /** 在 HUD 上画出箭头左下角携带的物品贴图（只在飞出去的路上显示）。 */
    /** 用服务端同一套公式估算敲碎要多久：L 且生存式才需要悬停。 */
private static int estimateMiningTicks() {
        Minecraft minecraft = Minecraft.getInstance();
        if (!"L".equals(pendingAction) || !ArrowSettings.survivalMining || pendingPos == null
                || minecraft == null || minecraft.level == null || minecraft.player == null) {
            return 0;
        }

        return net.minecraft.server.commands.ArrowCommand.ticksFor(minecraft.player, carried, minecraft.level, pendingPos);
    }

    private static Vec3 facePoint() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null) {
            return flightStart;
        }

        Vec3 eye = eyeSmooth != null ? eyeSmooth : minecraft.player.getEyePosition();
        return eye.add(dir.scale(DISTANCE));
    }

    private static double parseCoordinate(String text, double origin) {
        if (text.startsWith("~")) {
            return text.length() == 1 ? origin : origin + Double.parseDouble(text.substring(1));
        }

        return Double.parseDouble(text);
    }

    /** 平滑缓动，保证飞到的时刻和服务端动作时刻一致。 */
    private static double smooth(double t) {
        return t * t * (3.0 - 2.0 * t);
    }

    private static Vec3 applyFlight(Vec3 faceAnchor, double dt) {
        if (phase == 5) {
            Minecraft client = Minecraft.getInstance();
            net.minecraft.world.entity.LivingEntity locked = client == null || client.level == null
                    ? null
                    : resolveLocked(client);
            if (locked == null) {
                endAttack();
                return faceAnchor;
            }

            Vec3 pos = locked.position().add(0.0, locked.getBbHeight() * 0.5, 0.0);
            attackLastPos = pos;

            attackCooldown -= dt;
            if (attackCooldown <= 0.0) {
                attackCooldown = attackIntervalSec;
                if (client != null && client.player != null && client.player.connection != null) {
                    client.player.connection.sendCommand("arrowattack " + locked.getId());
                }
            }

            if (attackFlight == null) {
                attackFlight = faceAnchor;
            }

            double alpha = 1.0 - Math.exp(-40.0 * Math.min(dt, 0.05));
            attackFlight = attackFlight.add(pos.subtract(attackFlight).scale(alpha));
            return attackFlight;
        }

        if (phase == 1) {
            // 目标在动就实时更新终点，避免飞到"下达指令那一刻的位置"
            if (flightEntityId >= 0) {
                Minecraft client = Minecraft.getInstance();
                if (client != null && client.level != null
                        && client.level.getEntity(flightEntityId) instanceof net.minecraft.world.entity.Entity moving) {
                    flightTarget = moving.position().add(0.0, moving.getBbHeight() * 0.5, 0.0);
                }
            }

            flightElapsed += dt;
            double duration = Math.max(outTicks / 20.0, 0.001);
            double u = Mth.clamp(flightElapsed / duration, 0.0, 1.0);
            Vec3 point = flightStart.add(flightTarget.subtract(flightStart).scale(smooth(u)));
            if (u >= 1.0) {
                if (attackPending) {
                    attackPending = false;
                    phase = 5;
                    attackFlight = null;
                    attackCooldown = 0.0;
                    return point;
                }

                int wait = estimateMiningTicks();
                if (wait > 2) {
                    hoverTicks = wait;
                    hoverElapsed = 0.0;
                    phase = 3;
                } else {
                    phase = 2;
                    flightElapsed = 0.0;
                }
            }

            return point;
        }

        if (phase == 3) {
            hoverElapsed += dt;
            if (hoverElapsed >= hoverTicks / 20.0) {
                phase = 2;
                flightElapsed = 0.0;
            }

            return flightTarget;
        }

        if (phase == 2) {
            flightElapsed += dt;
            double duration = Math.max(backTicks / 20.0, 0.001);
            double u = Mth.clamp(flightElapsed / duration, 0.0, 1.0);
            Vec3 point = flightTarget.add(faceAnchor.subtract(flightTarget).scale(smooth(u)));
            if (u >= 1.0) {
                phase = 0;
            }

            return point;
        }

        return faceAnchor;
    }

    /** 位置弹簧：让箭头原点平滑跟随眼睛，走路不会一顿一顿。 */
    private static void smoothEye(Vec3 target, double dt) {
        if (eyeSmooth == null || target.distanceToSqr(eyeSmooth) > 9.0) {
            eyeSmooth = target;
            eyeVelocity = Vec3.ZERO;
            return;
        }

        if (dt <= 0.0) {
            return;
        }

        // 一阶指数平滑：任何 dt 都稳定，不会像弹簧那样在掉帧时发散
        double alpha = 1.0 - Math.exp(-POS_SMOOTH * Math.min(dt, 0.05));
        eyeSmooth = eyeSmooth.add(target.subtract(eyeSmooth).scale(alpha));
    }

    /** 临界阻尼弹簧：让 dir 追向玩家头部朝向，但允许它落后一段。 */
    private static void update(Vec3 target, double dt) {
        if (dir.lengthSqr() < 1.0E-6) {
            dir = target;
            velocity = Vec3.ZERO;
            return;
        }

        if (dt <= 0.0) {
            return;
        }

        double alpha = 1.0 - Math.exp(-DIR_SMOOTH * Math.min(dt, 0.05));
        dir = dir.add(target.subtract(dir).scale(alpha)).normalize();

        double dot = Mth.clamp(dir.dot(target), -1.0, 1.0);
        double lag = Math.acos(dot);
        if (lag > MAX_LAG) {
            Vec3 axis = dir.cross(target);
            if (axis.lengthSqr() > 1.0E-8) {
                dir = rotate(dir, axis.normalize(), lag - MAX_LAG);
            } else {
                dir = target;
            }
        }
    }

    private static Vec3 rotate(Vec3 vector, Vec3 axis, double angle) {
        double cos = Math.cos(angle);
        double sin = Math.sin(angle);
        Vec3 cross = axis.cross(vector);
        double dot = axis.dot(vector);
        return vector.scale(cos).add(cross.scale(sin)).add(axis.scale(dot * (1.0 - cos)));
    }

    private static Vec3 toVec(Vector3fc vector) {
        return new Vec3(vector.x(), vector.y(), vector.z());
    }
}
