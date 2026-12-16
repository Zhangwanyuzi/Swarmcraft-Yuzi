package net.minecraft.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3fc;

/**
 * 工程5：蓝色（#1D50A1）专职挖掘的箭头群。
 *
 * <p>规则（对照 wheelchair 模组）：
 * <ul>
 *   <li><b>盯视判定</b>：盯住方块达到门槛 tick 数才开始挖——矿物/原木/作物 2 tick，
 *       树叶玻璃 4 tick，石头泥土类 2 tick，其它 16 tick。</li>
 *   <li><b>黑名单</b>：容器、工作站、铁砧、附魔台、黑曜石等永不作为目标；
 *       控制台开「暴力」模式时无视黑名单。</li>
 *   <li><b>每块最多 4 支</b>：多余的箭头依次向准星外扩，去敲同类的相邻方块。</li>
 *   <li><b>裸露矿物</b>：玩家 100 格内的矿石只要有任意一面暴露在空气里，就主动去挖。</li>
 *   <li><b>数量与开关</b>由控制台控制：数量 0 = 不生成；破坏模式 关闭 / 开启 / 暴力。</li>
 * </ul>
 */
public final class SwarmMiner {
    private static final int MAX_CURSORS = 50;
    private static final int MAX_PER_BLOCK = 4;
    private static final int MAX_ACTIVE_BLOCKS = 22;
    private static final int COLOR = 0x1D50A1;
    private static final float ARROW_SIZE = 0.30F;
    private static final double ORBIT_MIN = 2.2;
    private static final double ORBIT_MAX = 3.4;
    private static final double ORBIT_SPEED = 0.45;
    private static final double STARE_DISTANCE = 10.0;
    /** 裸露矿物扫描半径由控制台「蜂群挖掘范围」决定。 */
    /** 每帧扫描的方块数（分摊开销）。 */
    private static final int SCAN_BUDGET = 3000;

    private static final Random RANDOM = new Random();
    private static final Cursor[] CURSORS = new Cursor[MAX_CURSORS];

    private static BlockPos lastLooked;
    private static int stareTicks;
    private static final List<Target> TARGETS = new ArrayList<>();


    /** 本帧扫描游标。 */
    private static int scanX;
    private static int scanY;
    private static int scanZ;
    private static boolean scanning;
    private static BlockPos scanOrigin;
    /** 上一轮扫描用的半径，滑动条一改动就重扫。 */
    private static int scanRadiusUsed = -1;
    /** 搭桥：目标格、执行箭头、放块冷却、已请求的位置。 */
    private static BlockPos bridgeTarget;
    private static int bridgeCursor = -1;
    private static double bridgeCooldown;
    /** 锁定下来的搭桥高度（脚下方块层），Integer.MIN_VALUE 表示未锁定。 */
    private static int bridgeY = Integer.MIN_VALUE;
    /** 垫脚：冷却与是否正在生效。 */
    private static double cushionCooldown;
    /** 坠落起点 Y，用于"掉够 4 格才垫脚"。 */
    private static double fallStartY = Double.NaN;
    /** 铺出来的临时方块：2 秒后必须全部拆掉。 */

    private static boolean cushionActive;
    private static int bridgeRequested = -1;
    private static String bridgeBlockId;
    /** 搭桥：目标格、负责的箭头、放块冷却。 */
    /** 一遍扫描累加出来的可见矿石，扫完才换入正式列表。 */
    private static final List<BlockPos> SCAN_BUFFER = new ArrayList<>();
    /** 当前确认"看得见"的白名单矿石，按距离近到远。 */
    private static final List<BlockPos> VISIBLE_ORES = new ArrayList<>();

    static {
        for (int i = 0; i < MAX_CURSORS; i++) {
            CURSORS[i] = new Cursor(i);
        }
    }

    private SwarmMiner() {
    }

    private static final class Cursor {
        double angle;
        double radius;
        double baseHeight;
        double angleSpeed;
        double phase;
        Vec3 pos;
        BlockPos target;

        Cursor(int index) {
            this.angle = index * Math.PI * 2.0 / MAX_CURSORS;
            this.radius = ORBIT_MIN + (ORBIT_MAX - ORBIT_MIN) * (index % 4) / 3.0;
            this.baseHeight = 0.30 + (index % 8) * 0.08;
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
    }

    private static final class Target {
        final BlockPos pos;
        final int priority;
        int assigned;
        boolean reported;

        Target(BlockPos pos, int priority) {
            this.pos = pos;
            this.priority = priority;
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

        Identifier textureId = net.minecraft.client.tools.CursorArrowTexture.getSolid(
                minecraft, CursorArrow.mask(), CursorArrow.maskSize(), COLOR);
        if (textureId == null) {
            return;
        }

        double dt = Mth.clamp(minecraft.getDeltaTracker().getRealtimeDeltaTicks() / 20.0, 0.0, 0.05);
        if (dt <= 0.0) {
            return;
        }

        updateAi(minecraft, dt);

        int count = Math.min(MAX_CURSORS, ArrowSettings.minerCount);
        if (count <= 0) {
            return;
        }

        Matrix4f matrix = pose.last().pose();
        Vec3 right = toVec(camera.leftVector()).scale(-1.0);
        Vec3 up = toVec(camera.upVector());

        for (int i = 0; i < count; i++) {
            Cursor cursor = CURSORS[i];
            if (cursor.pos == null) {
                continue;
            }

            // 蓝色拖尾（会 flush 自己的 buffer，所以箭头 consumer 必须在这之后再取）
            ArrowTrails.update(1000 + i, cursor.pos);
            ArrowTrails.render(buffers, matrix, camera, 1000 + i, COLOR);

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

    private static void updateAi(Minecraft minecraft, double dt) {
        var player = minecraft.player;
        var level = minecraft.level;
        int count = Math.min(MAX_CURSORS, ArrowSettings.minerCount);

        // 协助生存模式的发育路线规划（独立于破坏模式运行）
        SurvivalPlanner.tick(minecraft);
        // 收集清单（第三条线路，与发育路线并行）
        CollectList.tick(minecraft);

        for (int i = count; i < MAX_CURSORS; i++) {
            CURSORS[i].target = null;
        }

        // 搭桥独立于挖掘模式：哪怕蜂群破坏关着，只要有箭头就能铺路
        // 拆除临时路面优先于一切：到期后所有箭头只干这件事

        cushionActive = false;
        if (!updateCushion(level, player, dt, count)) {
            updateBridge(level, player, dt, count);
        }

        // 生存模式下蓝箭头被征用做采集，即使「蜂群破坏」关着也要能挖采集目标
        if (count <= 0 || (!ArrowSettings.minerActive() && !ArrowSettings.isSurvival())) {
            TARGETS.clear();
            for (int i = 0; i < count; i++) {
                Cursor cursor = CURSORS[i];
                if (bridgeCursor == i && bridgeTarget != null) {
                    Vec3 hover = Vec3.atCenterOf(bridgeTarget).add(0.0, 0.9, 0.0);
                    cursor.moveTo(hover, 12.0, dt);
                    cursor.target = null;
                } else {
                    orbit(cursor, player, level.getGameTime(), dt);
                }
            }

            return;
        }

        // ---- 盯视判定 / 裸露矿物扫描（生存模式下仅按住 Z 或自由模式才做）----
        boolean survival = ArrowSettings.isSurvival();
        boolean freeMining = !survival || SurvivalPlanner.zHeld();

        if (freeMining) {
            HitResult hit = player.pick(STARE_DISTANCE, minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false), false);
            BlockPos looked = hit instanceof BlockHitResult blockHit && hit.getType() == HitResult.Type.BLOCK
                    ? blockHit.getBlockPos()
                    : null;

            if (looked != null && looked.equals(lastLooked)) {
                stareTicks++;
            } else {
                lastLooked = looked;
                stareTicks = 1;
            }

            if (looked != null) {
                BlockState lookedState = level.getBlockState(looked);
                int threshold = stareThreshold(lookedState, player, level, looked);
                if (threshold >= 0 && stareTicks == threshold) {
                    expandBatch(level, looked, player);
                }
            }

            // ---- 裸露矿物扫描 ----
            updateOreScan(level, player, player.getLookAngle());
            for (int i = VISIBLE_ORES.size() - 1; i >= 0; i--) {
                BlockPos ore = VISIBLE_ORES.get(i);
                if (!isOre(level.getBlockState(ore))) {
                    VISIBLE_ORES.remove(i);
                }
            }

            ensureTargetsFromOres(level, player);
            // 只要视野里出现白名单矿石，就放弃所有低优先级（盯出来的）目标
            boolean oreAvailable = false;
            for (Target target : TARGETS) {
                if (target.priority >= 2) {
                    oreAvailable = true;
                    break;
                }
            }

            if (oreAvailable) {
                TARGETS.removeIf(target -> target.priority < 2);
            }
        } else {
            // 生存模式且没按 Z：发育路线 + 收集清单两条线交替排布，避免一方把箭头全占走
            TARGETS.clear();
            VISIBLE_ORES.clear();
            java.util.List<BlockPos> dev = SurvivalPlanner.gatherTargets();
            java.util.List<BlockPos> col = CollectList.gatherTargets();
            int max = Math.max(dev.size(), col.size());
            for (int i = 0; i < max; i++) {
                if (i < dev.size()) {
                    BlockPos p = dev.get(i);
                    if (!level.getBlockState(p).isAir() && !containsTarget(p)) {
                        TARGETS.add(new Target(p, 90));
                    }
                }

                if (i < col.size()) {
                    BlockPos p = col.get(i);
                    if (!level.getBlockState(p).isAir() && !containsTarget(p)) {
                        TARGETS.add(new Target(p, 80));
                    }
                }
            }
        }

        // 目标方块没了就移除
        TARGETS.removeIf(target -> level.getBlockState(target.pos).isAir() || isFootAreaProtected(player, target.pos));

        // ---- 搭桥（优先级高于挖掘）----

        // ---- 分配 ----
        redistribute(count);

        // 搭桥箭头优先：悬在目标格上方
        if (bridgeCursor >= 0 && bridgeCursor < count && bridgeTarget != null) {
            Cursor builder = CURSORS[bridgeCursor];
            Vec3 hover = Vec3.atCenterOf(bridgeTarget).add(0.0, 0.9, 0.0);
            builder.moveTo(hover, 12.0, dt);
            builder.target = null;
        }

        // ---- 移动 ----
        long time = level.getGameTime();
        for (int i = 0; i < count; i++) {
            Cursor cursor = CURSORS[i];
            BlockPos target = cursor.target;

            if (target != null && !level.getBlockState(target).isAir()) {
                Vec3 center = Vec3.atCenterOf(target);
                double a = time * 0.22 + cursor.angle;
                Vec3 desired = center.add(new Vec3(
                        Math.cos(a) * 0.85,
                        Math.sin(time * 0.3 + cursor.phase) * 0.25,
                        Math.sin(a) * 0.85));
                desired = keepInAir(level, desired, player.getEyePosition());
                cursor.moveTo(desired, 10.0, dt);
            } else {
                cursor.target = null;
                orbit(cursor, player, time, dt);
            }
        }

        // ---- 通知服务端 ----
        for (Target target : TARGETS) {
            if (!target.reported && target.assigned > 0 && player.connection != null) {
                target.reported = true;
                boolean isGather = SurvivalPlanner.isGatherTarget(target.pos) || CollectList.isGatherTarget(target.pos);
                String cmd = isGather ? "arrowgather" : "arrowmine";
                player.connection.sendCommand(cmd + " " + target.pos.getX() + " "
                        + target.pos.getY() + " " + target.pos.getZ() + " " + target.assigned);
            }
        }
    }

    /**
     * 射线可见判定（和工程1 一致）：从眼睛向方块中心步进，先碰到目标算可见，
     * 先碰到实心方块算看不见。嵌在墙里只露一面的矿石也能被正确识别。
     */
    private static boolean isBlockVisible(Level level, Vec3 eye, BlockPos target) {
        Vec3 delta = Vec3.atCenterOf(target).subtract(eye);
        double distance = delta.length();
        if (distance < 0.2) {
            return true;
        }

        Vec3 direction = delta.scale(1.0 / distance);
        for (double travelled = 0.2; travelled < distance; travelled += 0.2) {
            BlockPos pos = BlockPos.containing(eye.add(direction.scale(travelled)));
            if (pos.equals(target)) {
                return true;
            }

            if (level.getBlockState(pos).canOcclude()) {
                return false;
            }
        }

        return true;
    }

    /** 把箭头的位置从实心方块里推出来，朝玩家方向最多推 6 次。 */
    private static Vec3 keepInAir(Level level, Vec3 desired, Vec3 eye) {
        Vec3 pos = desired;
        for (int i = 0; i < 6; i++) {
            if (!level.getBlockState(BlockPos.containing(pos)).canOcclude()) {
                return pos;
            }

            pos = pos.add(eye.subtract(pos).normalize().scale(0.45));
        }

        return pos;
    }
    /**
     * 自动搭桥。
     *
     * <p>判定：视线水平方向前面 1 格，如果那一格以及它下方连续超过 2 格都是空气/流体，
     * 就认为前方是深坑，需要铺路。
     *
     * <p>执行：8 支箭头里离玩家最近的一支转为"搭桥工"，其余继续挖矿；
     * 搭桥工负责把背包里最多的建筑方块放到那个格子上。
     */
    /**
     * 自动搭桥。
     *
     * <p>判定：视线水平方向前面 1 格（脚下那一层）是空的，并且往下连续空/水超过 2 格，
     * 就认为前方是深坑。
     *
     * <p>两个关键点：
     * <ul>
     *   <li><b>锁定高度</b>：一旦开始搭桥就记住脚下那一层，之后哪怕玩家正在下落，
     *       也继续在同一个高度铺，避免铺成阶梯；玩家落到别的地面才解锁。</li>
     *   <li><b>三列宽</b>：以中线为基准，左右各延伸一格，一起铺。</li>
     * </ul>
     */
    /**
     * 垫脚（坠落救援）。
     *
     * <p>玩家下落速度超过阈值时，在脚下若干格铺一个 3×3 平台接住他。
     * 落点由下落速度推算：掉得越快放得越远，给箭头留反应时间。
     *
     * @return true 表示本帧正在执行垫脚
     */
    /**
     * 铺路/垫脚开启时，玩家脚下 3×3 的方块受保护（脚下那一层 + 再下一层）。
     * 即使同时开着蜂群破坏，箭头也不会把玩家脚下的地板挖掉。
     */
    private static boolean isFootAreaProtected(Player player, BlockPos pos) {
        if (!ArrowSettings.autoBridge) {
            return false;
        }

        BlockPos feet = player.blockPosition();
        int dy = pos.getY() - (feet.getY() - 1);
        if (dy > 0 || dy < -2) {
            return false;
        }

        return Math.abs(pos.getX() - feet.getX()) <= 1 && Math.abs(pos.getZ() - feet.getZ()) <= 1;
    }
    private static boolean updateCushion(Level level, Player player, double dt, int count) {
        cushionCooldown = Math.max(0.0, cushionCooldown - dt);

        if (count <= 0 || !ArrowSettings.autoBridge) {
            return false;
        }

        if (player.onGround()) {
            fallStartY = player.getY();
            return false;
        }

        if (Double.isNaN(fallStartY)) {
            fallStartY = player.getY();
        }

        // 掉够 4 格才开始垫脚
        if (fallStartY - player.getY() < 4.0) {
            return false;
        }

        double vy = player.getDeltaMovement().y;

        String blockId = findBridgeBlock(player);
        if (blockId == null) {
            return false;
        }

        int drop = (int)Mth.clamp(Math.ceil(-vy * 1.5) + 1.0, 2.0, 6.0);
        BlockPos center = player.blockPosition().below(drop);

        List<BlockPos> targets = new ArrayList<>(9);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos p = center.offset(dx, 0, dz);
                if (isEmptyOrFluid(level.getBlockState(p))) {
                    targets.add(p);
                }
            }
        }

        if (targets.isEmpty()) {
            return false;
        }

        cushionActive = true;
        bridgeTarget = center;
        bridgeCursor = 0;
        double best = Double.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            Vec3 pos = CURSORS[i].pos;
            double distance = pos == null ? Double.MAX_VALUE : pos.distanceToSqr(player.position());
            if (distance < best) {
                best = distance;
                bridgeCursor = i;
            }
        }

        if (cushionCooldown > 0.0) {
            return true;
        }

        cushionCooldown = 0.05;
        if (player instanceof net.minecraft.client.player.LocalPlayer local && local.connection != null) {
            for (BlockPos p : targets) {
                local.connection.sendCommand("arrowplace " + p.getX() + " " + p.getY() + " " + p.getZ() + " " + blockId);
            }
        }

        return true;
    }
    /** 记下这块是"临时路面"，2 秒后必须拆掉。 */
    /**
     * 处理临时路面：2 秒到期后，所有箭头必须集中拆掉它们，期间不干别的。
     *
     * @return true 表示正在拆除，本帧跳过其它逻辑
     */
    private static void updateBridge(Level level, Player player, double dt, int count) {
        bridgeCooldown = Math.max(0.0, bridgeCooldown - dt);

        if (count <= 0 || !ArrowSettings.autoBridge) {
            cushionActive = false;
            resetBridge();
            return;
        }

        // 没有可用的建筑材料就完全不搭桥
        String blockId = findBridgeBlock(player);
        if (blockId == null) {
            resetBridge();
            return;
        }

        Vec3 look = player.getLookAngle();
        double horizontal = Math.sqrt(look.x * look.x + look.z * look.z);
        if (horizontal < 1.0E-4) {
            resetBridge();
            return;
        }

        int dx = (int)Math.round(look.x / horizontal);
        int dz = (int)Math.round(look.z / horizontal);
        if (dx == 0 && dz == 0) {
            resetBridge();
            return;
        }

        // 玩家站的那块方块所在的层（blockPosition 是脚所在的空间格，再往下一层才是脚踩的方块）
        int feetY = player.blockPosition().getY() - 1;

        // 玩家高度和锁定的搭桥高度差太多（掉下去 / 爬上去）→ 解锁，重新判定
        if (bridgeY != Integer.MIN_VALUE && Math.abs(feetY - bridgeY) > 4) {
            bridgeY = Integer.MIN_VALUE;
            resetBridge();
            return;
        }
        int px = player.blockPosition().getX() + dx;
        int pz = player.blockPosition().getZ() + dz;

        // 高度锁定 / 解锁
        if (bridgeY == Integer.MIN_VALUE) {
            // 前方 1 格或 2 格有深坑都算
            boolean pit1 = isPitAhead(level, px, feetY, pz);
            boolean pit2 = isPitAhead(level, px + dx, feetY, pz + dz);
            if (!pit1 && !pit2) {
                resetBridge();
                return;
            }

            bridgeY = feetY;
        } else if (player.onGround() && feetY != bridgeY && !isPitAhead(level, px, bridgeY, pz)) {
            // 已经重新踩到别的地面，且锁定高度前方不再有坑 → 解锁
            bridgeY = Integer.MIN_VALUE;
            resetBridge();
            return;
        }

        // 三列：中线 + 左右各一格
        int perpX = -dz;
        int perpZ = dx;
        // 两排 × 三列：先铺远的一排（提前 2 格），再铺近的一排
        List<BlockPos> targets = new ArrayList<>(6);
        for (int dist = 2; dist >= 1; dist--) {
            int cx = px + dx * (dist - 1);
            int cz = pz + dz * (dist - 1);
            for (int off = -1; off <= 1; off++) {
                BlockPos p = new BlockPos(cx + perpX * off, bridgeY, cz + perpZ * off);
                if (isEmptyOrFluid(level.getBlockState(p))) {
                    targets.add(p);
                }
            }
        }

        if (targets.isEmpty()) {
            // 这一排已经铺好，等玩家往前走
            bridgeCursor = -1;
            bridgeTarget = null;
            return;
        }

        bridgeTarget = targets.get(targets.size() - 1);

        // 最近的箭头当搭桥工
        bridgeCursor = 0;
        double best = Double.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            Vec3 pos = CURSORS[i].pos;
            double distance = pos == null ? Double.MAX_VALUE : pos.distanceToSqr(player.position());
            if (distance < best) {
                best = distance;
                bridgeCursor = i;
            }
        }

        Cursor cursor = CURSORS[bridgeCursor];
        if (cursor.pos == null || bridgeCooldown > 0.0) {
            return;
        }

        if (cursor.pos.distanceTo(Vec3.atCenterOf(bridgeTarget)) > 2.2) {
            return;
        }

        bridgeCooldown = 0.12;
        bridgeBlockId = blockId;
        if (player instanceof net.minecraft.client.player.LocalPlayer local && local.connection != null) {
            for (BlockPos p : targets) {
                local.connection.sendCommand("arrowplace " + p.getX() + " " + p.getY() + " " + p.getZ() + " " + blockId);
            }
        }
    }

    private static void resetBridge() {
        bridgeTarget = null;
        bridgeCursor = -1;
        bridgeY = Integer.MIN_VALUE;
    }

    /** 前方那一格（指定高度）是不是深坑：本身空，且往下连续空/水超过 2 格。 */
    private static boolean isPitAhead(Level level, int x, int y, int z) {
        BlockPos cell = new BlockPos(x, y, z);
        if (!isEmptyOrFluid(level.getBlockState(cell))) {
            return false;
        }

        int drop = 1;
        for (int i = 1; i <= 3; i++) {
            if (isEmptyOrFluid(level.getBlockState(cell.below(i)))) {
                drop++;
            } else {
                break;
            }
        }

        return drop > 2;
    }

    private static boolean isEmptyOrFluid(BlockState state) {
        return state.isAir() || !state.getFluidState().isEmpty() || !state.canOcclude();
    }

    /** 背包里数量最多的"适合搭桥"的方块 id。 */
    private static String findBridgeBlock(Player player) {
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty() || !(stack.getItem() instanceof net.minecraft.world.item.BlockItem blockItem)) {
                continue;
            }

            // 垫脚方块只允许：泥土 / 圆石台阶 / 深层圆石台阶 / 各种木制台阶
            boolean allowed = stack.is(net.minecraft.world.item.Items.DIRT)
                    || blockItem.getBlock() == Blocks.COBBLESTONE_SLAB
                    || blockItem.getBlock() == Blocks.COBBLED_DEEPSLATE_SLAB
                    || stack.is(net.minecraft.tags.ItemTags.WOODEN_SLABS);
            if (!allowed) {
                continue;
            }

            String id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(blockItem.getBlock()).toString();
            counts.merge(id, stack.getCount(), Integer::sum);
        }

        String best = null;
        int bestCount = 0;
        for (var entry : counts.entrySet()) {
            if (entry.getValue() > bestCount) {
                bestCount = entry.getValue();
                best = entry.getKey();
            }
        }

        return best;
    }

    private static void orbit(Cursor cursor, Player player, long time, double dt) {
        cursor.angle += cursor.angleSpeed * dt;
        double bob = Math.sin(time * 0.05 + cursor.phase) * 0.3;
        Vec3 desired = player.position().add(new Vec3(
                Math.cos(cursor.angle) * cursor.radius,
                player.getBbHeight() * 0.6 + cursor.baseHeight + bob,
                Math.sin(cursor.angle) * cursor.radius));
        cursor.moveTo(desired, 3.5, dt);
    }

    /**
     * 盯住一个方块 → 连通泛洪（BFS）：沿 6 邻域只扩散同种方块，先近后远，
     * 最多取 MAX_ACTIVE_BLOCKS 个；不再使用固定方盒（rx/up/down）。
     */
    private static void expandBatch(Level level, BlockPos center, Player player) {
        BlockState centerState = level.getBlockState(center);
        Block block = centerState.getBlock();

        // 沿连通块最多走多少步（6 邻域图距离），防止在无限大的石层里跑太远
        final int MAX_FLOOD_STEPS = 8;

        List<BlockPos> found = new ArrayList<>();
        java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
        java.util.Set<BlockPos> visited = new java.util.HashSet<>();

        BlockPos start = center.immutable();
        queue.add(start);
        visited.add(start);

        while (!queue.isEmpty() && found.size() < MAX_ACTIVE_BLOCKS) {
            BlockPos pos = queue.poll();
            BlockState state = level.getBlockState(pos);
            if (!state.is(block)) {
                continue;
            }

            if (stareThreshold(state, player, level, pos) < 0) {
                continue;
            }

            if (!containsTarget(pos) && !isFootAreaProtected(player, pos)) {
                found.add(pos);
            }

            for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.values()) {
                BlockPos next = pos.relative(dir);
                if (next.distManhattan(center) > MAX_FLOOD_STEPS) {
                    continue;
                }

                if (!visited.add(next)) {
                    continue;
                }

                if (level.getBlockState(next).is(block)) {
                    queue.add(next);
                }
            }
        }

        for (BlockPos p : found) {
            if (TARGETS.size() >= MAX_ACTIVE_BLOCKS) {
                return;
            }

            TARGETS.add(new Target(p, 0));
        }
    }

    private static void ensureTargetsFromOres(Level level, Player player) {
        for (BlockPos ore : VISIBLE_ORES) {
            if (containsTarget(ore) || !isBlockVisible(level, player.getEyePosition(), ore)) {
                continue;
            }

            int score = ArrowSettings.oreScore(blockId(level, ore));
            if (score < 2) {
                continue;
            }

            if (TARGETS.size() >= MAX_ACTIVE_BLOCKS && !evictLowestPriority()) {
                return;
            }

            TARGETS.add(new Target(ore, score));
        }
    }

    /** 目标已满时踢掉一个优先级 0 的（盯视产生的）目标，给矿石让位。 */
    private static boolean evictLowestPriority() {
        for (int i = TARGETS.size() - 1; i >= 0; i--) {
            if (TARGETS.get(i).priority <= 0) {
                TARGETS.remove(i);
                return true;
            }
        }

        return false;
    }

    private static boolean containsTarget(BlockPos pos) {
        for (Target target : TARGETS) {
            if (target.pos.equals(pos)) {
                return true;
            }
        }

        return false;
    }

    /** 每块最多 4 支，剩下的按距离就近挂到别的目标上。 */
    private static void redistribute(int count) {
        for (Cursor cursor : CURSORS) {
            cursor.target = null;
        }

        for (Target target : TARGETS) {
            target.assigned = 0;
        }

        boolean[] used = new boolean[MAX_CURSORS];
        if (bridgeCursor >= 0 && bridgeCursor < count) {
            used[bridgeCursor] = true;
            CURSORS[bridgeCursor].target = null;
        }
        for (Target target : TARGETS) {
            Vec3 center = Vec3.atCenterOf(target.pos);

            for (int k = 0; k < MAX_PER_BLOCK; k++) {
                int best = -1;
                double bestDist = Double.MAX_VALUE;
                for (int i = 0; i < count; i++) {
                    if (used[i]) {
                        continue;
                    }

                    Cursor cursor = CURSORS[i];
                    double distance = cursor.pos == null ? 0.0 : cursor.pos.distanceToSqr(center);
                    if (distance < bestDist) {
                        bestDist = distance;
                        best = i;
                    }
                }

                if (best == -1) {
                    return;
                }

                used[best] = true;
                CURSORS[best].target = target.pos;
                target.assigned++;
            }
        }
    }

    /**
     * 工程1 式扫描：半径 = 蜂群挖掘范围，只扫前方 180°，用射线判定可见。
     *
     * <p>分帧推进（每帧 20000 个方块），扫完一遍换入 {@link #VISIBLE_ORES}，
     * 相当于每秒刷新一次"我现在能看见哪些白名单矿石"。
     */
    private static void updateOreScan(Level level, Player player, Vec3 forward) {
        int radius = Math.max(0, ArrowSettings.minerRadius);
        if (radius <= 0) {
            VISIBLE_ORES.clear();
            return;
        }

        Vec3 eye = player.getEyePosition();
        BlockPos feet = player.blockPosition();

        // 玩家移动太远或第一轮：从最小角重新开始
        if (!scanning || scanOrigin == null || scanRadiusUsed != radius || scanOrigin.distSqr(feet) > 16 * 16) {
            scanRadiusUsed = radius;
            scanning = true;
            scanOrigin = feet;
            scanX = -radius;
            scanY = -radius;
            scanZ = -radius;
            SCAN_BUFFER.clear();
        }

        int budget = 20000;
        while (budget > 0 && scanX <= radius) {
            budget--;
            BlockPos pos = scanOrigin.offset(scanX, scanY, scanZ);
            BlockState state = level.getBlockState(pos);

            if (!state.isAir()
                    && ArrowSettings.oreScore(blockId(level, pos)) >= 2
                    && inFront(pos, eye, forward)
                    && isBlockVisible(level, eye, pos)) {
                SCAN_BUFFER.add(pos.immutable());
            }

            scanZ += 1;
            if (scanZ > radius) {
                scanZ = -radius;
                scanY += 1;
                if (scanY > radius) {
                    scanY = -radius;
                    scanX += 1;
                }
            }
        }

        // 扫完一整遍 → 换入正式列表（按距离排序，近的先挖）
        if (scanX > radius) {
            scanning = false;
            VISIBLE_ORES.clear();
            double radiusSq = (double)radius * radius;
            for (BlockPos candidate : SCAN_BUFFER) {
                if (candidate.distSqr(feet) <= radiusSq
                        && isBlockVisible(level, eye, candidate)
                        && inFront(candidate, eye, forward)) {
                    VISIBLE_ORES.add(candidate);
                }
            }

            SCAN_BUFFER.clear();
            VISIBLE_ORES.sort((a, b) -> Double.compare(a.distSqr(feet), b.distSqr(feet)));

            while (VISIBLE_ORES.size() > 24) {
                VISIBLE_ORES.remove(VISIBLE_ORES.size() - 1);
            }
        }
    }

    /** 是否在前方 180°（只看水平方向，和工程1 一致）。 */
    private static boolean inFront(BlockPos pos, Vec3 eye, Vec3 forward) {
        double dx = pos.getX() + 0.5 - eye.x;
        double dz = pos.getZ() + 0.5 - eye.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        if (horizontal < 1.0E-4) {
            return true;
        }

        return (dx * forward.x + dz * forward.z) / horizontal > 0.0;
    }
    private static boolean isExposed(Level level, BlockPos pos) {
        return !level.getBlockState(pos.above()).canOcclude()
                || !level.getBlockState(pos.below()).canOcclude()
                || !level.getBlockState(pos.north()).canOcclude()
                || !level.getBlockState(pos.south()).canOcclude()
                || !level.getBlockState(pos.east()).canOcclude()
                || !level.getBlockState(pos.west()).canOcclude();
    }

    private static boolean isOre(BlockState state) {
        String id = state.getBlock().getDescriptionId();
        return id.contains("_ore") || state.is(Blocks.ANCIENT_DEBRIS);
    }

    /** 允许挖 → 返回需要盯的 tick 数；不允许 → -1。 */
    private static int stareThreshold(BlockState state, Player player, Level level, BlockPos pos) {
        if (state.isAir() || state.getDestroySpeed(level, pos) < 0.0F) {
            return -1;
        }

        Block block = state.getBlock();

        // 暴力模式：什么都挖，而且立刻动手
        if (ArrowSettings.minerBrutal()) {
            return 1;
        }

        // 黑名单：玩家可在「禁止挖掘的黑名单」里自行增减
        if (state.hasBlockEntity() || ArrowSettings.isBlacklisted(blockId(level, pos))) {
            return -1;
        }
        String id = block.getDescriptionId();
        if (id.contains("_ore") || state.is(BlockTags.LOGS) || state.is(BlockTags.CROPS)
                || block == Blocks.SUGAR_CANE || block == Blocks.MELON || block == Blocks.PUMPKIN) {
            return 2;
        }

        if (state.is(BlockTags.LEAVES) || id.contains("glass")) {
            return 4;
        }

        if (state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.DIRT)
                || state.is(BlockTags.SAND) || state.is(BlockTags.STONE_BRICKS)
                || block == Blocks.GRAVEL) {
            return 2;
        }

        return 16;
    }

    private static String blockId(Level level, BlockPos pos) {
        return net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toString();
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
