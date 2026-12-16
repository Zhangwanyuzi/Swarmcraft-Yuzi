package net.minecraft.client;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * 蜂群协助生存模式：发育路线规划器。
 *
 * <p>严格顺序的 8 个里程碑：工作台 → 木镐 → 石镐 → 石斧 → 铁镐 → 铁斧 → 钻石镐 → 钻石剑。
 * 每 0.5 秒检查一次当前里程碑；卡住就无限重试（箭头待命，直到 50 格内出现可采集材料）。
 *
 * <p>目标驱动：缺成品 → 反查配方 → 缺材料再反查 → 直到"可直接采集"的叶子，
 * 生成采集任务交给蓝箭头，合成/冶炼交给服务端命令，掉落物由绿箭头回收。
 */
public final class SurvivalPlanner {
    /** 虚拟物品：代表"任意原木 / 任意木板"。 */
    private static final Item ANY_LOG = Items.OAK_LOG;
    private static final Item ANY_PLANK = Items.OAK_PLANKS;

    private static final Item[] MILESTONES = {
            Items.CRAFTING_TABLE, Items.WOODEN_PICKAXE, Items.STONE_PICKAXE, Items.STONE_AXE,
            Items.IRON_PICKAXE, Items.IRON_AXE, Items.DIAMOND_PICKAXE, Items.DIAMOND_SWORD
    };

    private static long lastTick;
    private static long lastScan;
    private static long busyUntil;

    /** 当前要采集的目标方块（批量）与物品类型。 */
    private static final List<BlockPos> gatherTargets = new ArrayList<>();
    private static Item gatherItem;

    /** 采集目标被挖掉后，等待掉落物被绿箭头回收。 */
    private static Item waitingItem;
    private static int waitingStart;
    private static long waitingUntil;

    // ---- 渐进式穿透扫描（分帧执行，避免 100 万格同步扫描卡死游戏）----
    private static final int SCAN_RADIUS = 50;
    private static final int SCAN_BUDGET = 150000; // 每 0.5s 扫这么多块（约 20ms）
    private static final List<int[]> SCAN_OFFSETS = new ArrayList<>(); // 按水平距离从近到远排序
    private static boolean scanActive;
    private static int scanOffsetIndex;
    private static int scanY;
    private static BlockPos scanOrigin;
    private static Predicate<BlockState> scanMatch;
    private static final List<BlockPos> SCAN_BUFFER = new ArrayList<>();

    // ---- 「附近没有 X」提示的频率控制 ----
    private static Item emptyNotifyItem;
    private static int emptyNotifyCount;
    private static long emptyNotifyLastShow;

    static {
        for (int dx = -SCAN_RADIUS; dx <= SCAN_RADIUS; dx++) {
            for (int dz = -SCAN_RADIUS; dz <= SCAN_RADIUS; dz++) {
                if (dx * dx + dz * dz <= SCAN_RADIUS * SCAN_RADIUS) {
                    SCAN_OFFSETS.add(new int[]{dx, dz});
                }
            }
        }
        SCAN_OFFSETS.sort((a, b) -> Integer.compare(a[0] * a[0] + a[1] * a[1], b[0] * b[0] + b[1] * b[1]));
    }

    private SurvivalPlanner() {
    }

    public static boolean zHeld() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getWindow() == null) {
            return false;
        }

        return com.mojang.blaze3d.platform.InputConstants.isKeyDown(
                minecraft.getWindow(), org.lwjgl.glfw.GLFW.GLFW_KEY_Z);
    }

    /** 当前要采集的方块（蓝箭头挖它们），空列表表示无。 */
    public static List<BlockPos> gatherTargets() {
        return gatherTargets;
    }

    /** 该方块是否是当前采集目标。 */
    public static boolean isGatherTarget(BlockPos pos) {
        for (BlockPos target : gatherTargets) {
            if (target.equals(pos)) {
                return true;
            }
        }

        return false;
    }

    /** 是否正在采集（有目标，或正在等掉落物回收）。绿箭头此时需要扩大回收半径。 */
    public static boolean isGathering() {
        return !gatherTargets.isEmpty() || waitingItem != null;
    }

    public static void tick(Minecraft minecraft) {
        if (!ArrowSettings.isSurvival()) {
            gatherTargets.clear();
            waitingItem = null;
            scanActive = false;
            SCAN_BUFFER.clear();
            return;
        }

        if (minecraft.player == null || minecraft.level == null) {
            return;
        }

        if (zHeld()) {
            return; // 手动破坏优先，不跑发育路线
        }

        long now = System.currentTimeMillis();
        if (now - lastTick < 500L) {
            return;
        }

        lastTick = now;

        // 渐进扫描进行中：推进一步，扫完前暂停规划
        if (scanActive) {
            stepScan(minecraft);
            return;
        }

        if (ArrowSettings.devProgress >= MILESTONES.length) {
            return; // 毕业
        }

        Item target = MILESTONES[ArrowSettings.devProgress];

        // 里程碑已达成 → 丢弃低级工具 → 推进
        if (count(minecraft, target) >= 1) {
            discardLowerTools(minecraft, target);
            ArrowSettings.devProgress++;
            ArrowSettings.save();
            gatherTargets.clear();
            waitingItem = null;
            notify(minecraft, "✔ 阶段" + ArrowSettings.devProgress + "：" + name(target) + " 已完成");
            return;
        }

        // 采集目标还在（蓝箭头还没挖完）
        if (!gatherTargets.isEmpty()) {
            boolean allMined = true;
            for (BlockPos gather : gatherTargets) {
                if (!minecraft.level.getBlockState(gather).isAir()) {
                    allMined = false;
                    break;
                }
            }

            if (!allMined) {
                return;
            }

            // 全挖完了，等掉落物进背包
            gatherTargets.clear();
            waitingItem = gatherItem;
            waitingStart = count(minecraft, waitingItem);
            waitingUntil = now + 8000L;
            gatherItem = null;
            return;
        }

        // 等待掉落物回收
        if (waitingItem != null) {
            if (count(minecraft, waitingItem) > waitingStart) {
                waitingItem = null; // 收到了，下一 tick 重新规划
            } else if (now > waitingUntil) {
                waitingItem = null; // 超时，重新找
            } else {
                return; // 继续等绿箭头
            }
        }

        // 合成/冶炼动画进行中：暂停规划，等动画交付后再说
        if (CraftAnimation.isActive() || SmeltAnimation.isActive()) {
            return;
        }

        // 规划下一步
        if (now < busyUntil) {
            return; // 刚下发过合成/冶炼，等背包同步
        }

        Action action = resolve(minecraft, target, 1);
        execute(minecraft, action);
    }

    // ------------------------------------------------------------------
    // 递归规划
    // ------------------------------------------------------------------

    private enum Kind { GATHER, CRAFT, SMELT, PLACE_FURNACE, NONE }

    private static final class Action {
        final Kind kind;
        final Item item;

        Action(Kind kind, Item item) {
            this.kind = kind;
            this.item = item;
        }

        static Action gather(Item item) { return new Action(Kind.GATHER, item); }
        static Action craft(Item item) { return new Action(Kind.CRAFT, item); }
        static Action smelt(Item item) { return new Action(Kind.SMELT, item); }
        static Action placeFurnace() { return new Action(Kind.PLACE_FURNACE, Items.FURNACE); }
        static Action none() { return new Action(Kind.NONE, Items.AIR); }
    }

    private static final class Req {
        final Item item;
        final int count;

        Req(Item item, int count) {
            this.item = item;
            this.count = count;
        }
    }

    private static Req req(Item item, int count) {
        return new Req(item, count);
    }

    /** 返回当前里程碑（或子需求）下一步该做什么；null = 已满足。 */
    private static Action resolve(Minecraft minecraft, Item item, int need) {
        if (count(minecraft, item) >= need) {
            return Action.none();
        }

        // 可直接采集的叶子
        if (isGatherLeaf(item)) {
            return Action.gather(item);
        }

        // 任意木板：有原木就合成对应木板，否则砍树
        if (item == ANY_PLANK) {
            Item log = anyLog(minecraft);
            if (log == null) {
                return resolve(minecraft, ANY_LOG, 1);
            }

            return Action.craft(planksOf(log));
        }

        // 木棍：需要 2 木板
        if (item == Items.STICK) {
            Action plank = resolve(minecraft, ANY_PLANK, 2);
            return plank.kind == Kind.NONE ? Action.craft(Items.STICK) : plank;
        }

        // 铁锭：熔炉 + 煤 + 粗铁
        if (item == Items.IRON_INGOT) {
            boolean placed = hasNearbyFurnace(minecraft);
            int furnaceItems = count(minecraft, Items.FURNACE);

            if (furnaceItems < 1 && !placed) {
                // 先合成熔炉（8 圆石）
                Action cobble = resolve(minecraft, Items.COBBLESTONE, 8);
                return cobble.kind == Kind.NONE ? Action.craft(Items.FURNACE) : cobble;
            }

            if (furnaceItems >= 1 && !placed) {
                return Action.placeFurnace();
            }

            Action coal = resolve(minecraft, Items.COAL, 1);
            if (coal.kind != Kind.NONE) {
                return coal;
            }

            Action raw = resolve(minecraft, Items.RAW_IRON, 1);
            if (raw.kind != Kind.NONE) {
                return raw;
            }

            return Action.smelt(Items.RAW_IRON);
        }

        // 工作台 / 工具 / 剑：按配方逐项满足
        for (Req requirement : recipe(item)) {
            Action sub = resolve(minecraft, requirement.item, requirement.count);
            if (sub.kind != Kind.NONE) {
                return sub;
            }
        }

        return Action.craft(item);
    }

    /** 这些物品可以直接采集，没有合成配方。 */
    private static boolean isGatherLeaf(Item item) {
        return item == ANY_LOG || item == Items.COBBLESTONE
                || item == Items.RAW_IRON || item == Items.COAL || item == Items.DIAMOND;
    }

    private static List<Req> recipe(Item item) {
        if (item == Items.CRAFTING_TABLE) return List.of(req(ANY_PLANK, 4));
        if (item == Items.WOODEN_PICKAXE) return List.of(req(ANY_PLANK, 3), req(Items.STICK, 2));
        if (item == Items.STONE_PICKAXE) return List.of(req(Items.COBBLESTONE, 3), req(Items.STICK, 2));
        if (item == Items.STONE_AXE) return List.of(req(Items.COBBLESTONE, 3), req(Items.STICK, 2));
        if (item == Items.IRON_PICKAXE) return List.of(req(Items.IRON_INGOT, 3), req(Items.STICK, 2));
        if (item == Items.IRON_AXE) return List.of(req(Items.IRON_INGOT, 3), req(Items.STICK, 2));
        if (item == Items.DIAMOND_PICKAXE) return List.of(req(Items.DIAMOND, 3), req(Items.STICK, 2));
        if (item == Items.DIAMOND_SWORD) return List.of(req(Items.DIAMOND, 2), req(Items.STICK, 1));
        if (item == Items.FURNACE) return List.of(req(Items.COBBLESTONE, 8));
        return List.of();
    }

    /** 合成动画的 9 格布局（含空位 EMPTY，按原版配方形状摆放）。 */
    private static List<ItemStack> materialsFor(Minecraft minecraft, Item target) {
        List<ItemStack> grid = new java.util.ArrayList<>(9);
        for (int i = 0; i < 9; i++) {
            grid.add(ItemStack.EMPTY);
        }

        Item plank = anyPlank(minecraft);

        if (target == Items.STICK) {
            set(grid, 0, plank);
            set(grid, 1, plank);
        } else if (isPlankItem(target)) {
            set(grid, 0, findLogForPlanks(minecraft, target));
        } else if (target == Items.CRAFTING_TABLE) {
            set(grid, 0, plank); set(grid, 1, plank);
            set(grid, 3, plank); set(grid, 4, plank);
        } else if (target == Items.WOODEN_PICKAXE) {
            set(grid, 0, plank); set(grid, 1, plank); set(grid, 2, plank);
            set(grid, 4, Items.STICK); set(grid, 7, Items.STICK);
        } else if (target == Items.STONE_PICKAXE) {
            set(grid, 0, Items.COBBLESTONE); set(grid, 1, Items.COBBLESTONE); set(grid, 2, Items.COBBLESTONE);
            set(grid, 4, Items.STICK); set(grid, 7, Items.STICK);
        } else if (target == Items.STONE_AXE) {
            set(grid, 0, Items.COBBLESTONE); set(grid, 1, Items.COBBLESTONE);
            set(grid, 3, Items.COBBLESTONE); set(grid, 4, Items.STICK); set(grid, 7, Items.STICK);
        } else if (target == Items.IRON_PICKAXE) {
            set(grid, 0, Items.IRON_INGOT); set(grid, 1, Items.IRON_INGOT); set(grid, 2, Items.IRON_INGOT);
            set(grid, 4, Items.STICK); set(grid, 7, Items.STICK);
        } else if (target == Items.IRON_AXE) {
            set(grid, 0, Items.IRON_INGOT); set(grid, 1, Items.IRON_INGOT);
            set(grid, 3, Items.IRON_INGOT); set(grid, 4, Items.STICK); set(grid, 7, Items.STICK);
        } else if (target == Items.DIAMOND_PICKAXE) {
            set(grid, 0, Items.DIAMOND); set(grid, 1, Items.DIAMOND); set(grid, 2, Items.DIAMOND);
            set(grid, 4, Items.STICK); set(grid, 7, Items.STICK);
        } else if (target == Items.DIAMOND_SWORD) {
            set(grid, 1, Items.DIAMOND); set(grid, 4, Items.DIAMOND); set(grid, 7, Items.STICK);
        } else if (target == Items.FURNACE) {
            for (int i : new int[]{0, 1, 2, 3, 5, 6, 7, 8}) {
                set(grid, i, Items.COBBLESTONE);
            }
        }

        return grid;
    }

    private static void set(List<ItemStack> grid, int index, Item item) {
        if (item != null) {
            grid.set(index, new ItemStack(item));
        }
    }

    /** 虚拟 ANY_LOG/ANY_PLANK → 背包里的具体物品。 */
    private static Item resolveConcrete(Minecraft minecraft, Item item) {
        if (item == ANY_LOG) return anyLog(minecraft);
        if (item == ANY_PLANK) return anyPlank(minecraft);
        return item;
    }

    private static boolean isPlankItem(Item item) {
        String path = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item).getPath();
        return path.endsWith("_planks");
    }

    /** 找到能合成出目标木板的那根原木。 */
    private static Item findLogForPlanks(Minecraft minecraft, Item planks) {
        var inventory = minecraft.player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.isEmpty() && stack.getItem() instanceof net.minecraft.world.item.BlockItem blockItem
                    && blockItem.getBlock().builtInRegistryHolder().is(BlockTags.LOGS)
                    && planksOf(stack.getItem()) == planks) {
                return stack.getItem();
            }
        }

        return null;
    }

    // ------------------------------------------------------------------
    // 执行动作
    // ------------------------------------------------------------------

    private static void execute(Minecraft minecraft, Action action) {
        switch (action.kind) {
            case GATHER -> startGather(minecraft, action.item);
            case CRAFT -> {
                List<ItemStack> mats = materialsFor(minecraft, action.item);
                CraftAnimation.start(minecraft, action.item, mats);
                notify(minecraft, "开始合成 " + name(action.item));
                busyUntil = System.currentTimeMillis() + 700L;
            }
            case SMELT -> {
                send("arrowsmelt " + id(action.item));
                SmeltAnimation.start(minecraft, action.item);
                notify(minecraft, "开始烧 " + name(action.item));
                busyUntil = System.currentTimeMillis() + 700L;
            }
            case PLACE_FURNACE -> {
                placeFurnace(minecraft);
                notify(minecraft, "放置熔炉");
                busyUntil = System.currentTimeMillis() + 700L;
            }
            default -> { }
        }
    }

    private static void startGather(Minecraft minecraft, Item item) {
        if (scanActive) {
            return; // 上一轮扫描还没扫完
        }

        if (System.currentTimeMillis() - lastScan < 400L) {
            return; // 每 0.4 秒才允许启动新扫描
        }

        lastScan = System.currentTimeMillis();
        startScan(minecraft, item);
    }

    /** 在玩家附近放一个熔炉。 */
    private static void placeFurnace(Minecraft minecraft) {
        if (count(minecraft, Items.FURNACE) < 1) {
            return; // 背包里没有熔炉，别发 arrowplace（否则服务端报「背包里没有这个物品」）
        }

        var player = minecraft.player;
        Vec3 look = player.getLookAngle();
        double h = Math.sqrt(look.x * look.x + look.z * look.z);
        int dx = h < 1.0E-4 ? 1 : (int)Math.round(look.x / h);
        int dz = h < 1.0E-4 ? 0 : (int)Math.round(look.z / h);

        for (int dist = 3; dist <= 5; dist++) {
            for (int dy = 1; dy >= -1; dy--) {
                BlockPos p = player.blockPosition().offset(dx * dist, dy, dz * dist);
                if (minecraft.level.getBlockState(p).isAir()
                        && minecraft.level.getBlockState(p.below()).isFaceSturdy(minecraft.level, p.below(), net.minecraft.core.Direction.UP)) {
                    send("arrowplace " + p.getX() + " " + p.getY() + " " + p.getZ() + " minecraft:furnace");
                    return;
                }
            }
        }
    }

    private static void send(String command) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null && minecraft.player.connection != null) {
            minecraft.player.connection.sendCommand(command);
        }
    }

    private static void notify(Minecraft minecraft, String text) {
        if (minecraft.player != null) {
            minecraft.player.displayClientMessage(net.minecraft.network.chat.Component.literal("§a" + text), true);
        }
    }

    /** 采集空提示的频率控制：前 3 次显示，第 4~10 次每分钟一次，第 11 次起每 5 分钟一次；找到目标即重置。 */
    private static void notifyScanEmpty(Minecraft minecraft, Item item) {
        long now = System.currentTimeMillis();
        if (item != emptyNotifyItem) {
            emptyNotifyItem = item;
            emptyNotifyCount = 0;
            emptyNotifyLastShow = 0L;
        }

        long interval;
        if (emptyNotifyCount < 3) {
            interval = 0L; // 前 3 次立即显示
        } else if (emptyNotifyCount < 10) {
            interval = 60_000L; // 第 4~10 次：每分钟
        } else {
            interval = 300_000L; // 第 11 次起：每 5 分钟
        }

        if (now - emptyNotifyLastShow >= interval) {
            emptyNotifyLastShow = now;
            emptyNotifyCount++;
            notify(minecraft, "附近没有「" + name(item) + "」喵，换个地方试试~");
        }
    }

    /** 找到目标：重置空提示频率。 */
    private static void resetEmptyNotify() {
        emptyNotifyItem = null;
        emptyNotifyCount = 0;
        emptyNotifyLastShow = 0L;
    }

    private static String name(Item item) {
        if (item == ANY_LOG) return "原木";
        if (item == ANY_PLANK) return "木板";
        return new ItemStack(item).getHoverName().getString();
    }

    // ------------------------------------------------------------------
    // 库存统计（ANY_LOG / ANY_PLANK 是"任意木种"）
    // ------------------------------------------------------------------

    private static int count(Minecraft minecraft, Item item) {
        if (item == ANY_LOG) return countTag(minecraft, BlockTags.LOGS);
        if (item == ANY_PLANK) return countTag(minecraft, BlockTags.PLANKS);

        int total = 0;
        var inventory = minecraft.player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                total += stack.getCount();
            }
        }

        return total;
    }

    private static int countTag(Minecraft minecraft, net.minecraft.tags.TagKey<Block> tag) {
        int total = 0;
        var inventory = minecraft.player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.isEmpty() && stack.getItem() instanceof net.minecraft.world.item.BlockItem blockItem
                    && blockItem.getBlock().builtInRegistryHolder().is(tag)) {
                total += stack.getCount();
            }
        }

        return total;
    }

    /** 背包里第一份原木。 */
    private static Item anyLog(Minecraft minecraft) {
        var inventory = minecraft.player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.isEmpty() && stack.getItem() instanceof net.minecraft.world.item.BlockItem blockItem
                    && blockItem.getBlock().builtInRegistryHolder().is(BlockTags.LOGS)) {
                return stack.getItem();
            }
        }

        return null;
    }

    /** 背包里第一份木板。 */
    private static Item anyPlank(Minecraft minecraft) {
        var inventory = minecraft.player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.isEmpty() && stack.getItem() instanceof net.minecraft.world.item.BlockItem blockItem
                    && blockItem.getBlock().builtInRegistryHolder().is(BlockTags.PLANKS)) {
                return stack.getItem();
            }
        }

        return null;
    }

    /** 原木 → 对应木板。 */
    private static Item planksOf(Item log) {
        String path = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(log).getPath();
        String planks = path
                .replace("_log", "_planks")
                .replace("_stem", "_planks")
                .replace("_wood", "_planks")
                .replace("_hyphae", "_planks");
        if ("bamboo_block".equals(path)) {
            planks = "bamboo_planks";
        }

        Item result = net.minecraft.core.registries.BuiltInRegistries.ITEM
                .getOptional(Identifier.fromNamespaceAndPath("minecraft", planks)).orElse(null);
        return result == null ? Items.OAK_PLANKS : result;
    }

    private static boolean hasNearbyFurnace(Minecraft minecraft) {
        BlockPos center = minecraft.player.blockPosition();
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-6, -3, -6), center.offset(6, 3, 6))) {
            if (minecraft.level.getBlockState(pos).is(Blocks.FURNACE)) {
                return true;
            }
        }

        return false;
    }

    // ------------------------------------------------------------------
    // 采集扫描：360°、半径 50、射线可见、就近
    // ------------------------------------------------------------------

    private static Predicate<BlockState> matcherFor(Item item) {
        if (item == ANY_LOG) return state -> state.is(BlockTags.LOGS);
        if (item == Items.COBBLESTONE) {
            return state -> state.is(Blocks.STONE) || state.is(Blocks.COBBLESTONE);
        }

        if (item == Items.RAW_IRON) {
            return state -> state.is(Blocks.IRON_ORE) || state.is(Blocks.DEEPSLATE_IRON_ORE);
        }

        if (item == Items.COAL) {
            return state -> state.is(Blocks.COAL_ORE) || state.is(Blocks.DEEPSLATE_COAL_ORE);
        }

        if (item == Items.DIAMOND) {
            return state -> state.is(Blocks.DIAMOND_ORE) || state.is(Blocks.DEEPSLATE_DIAMOND_ORE);
        }

        return state -> false;
    }

    /** 启动一轮渐进扫描（由近到远、全高度、穿透）。 */
    private static void startScan(Minecraft minecraft, Item item) {
        if (scanActive) {
            return;
        }

        gatherItem = item;
        scanOrigin = minecraft.player.blockPosition();
        scanOffsetIndex = 0;
        scanY = -SCAN_RADIUS;
        scanMatch = matcherFor(item);
        scanActive = true;
        SCAN_BUFFER.clear();
        gatherTargets.clear();
        stepScan(minecraft);
    }

    /** 推进渐进扫描一步（每 0.5s 被 tick 调用一次）。 */
    private static void stepScan(Minecraft minecraft) {
        if (!scanActive) {
            return;
        }

        BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos();
        int budget = SCAN_BUDGET;
        int total = SCAN_OFFSETS.size();

        while (budget-- > 0 && scanOffsetIndex < total) {
            int[] off = SCAN_OFFSETS.get(scanOffsetIndex);
            mutable.set(scanOrigin.getX() + off[0], scanOrigin.getY() + scanY, scanOrigin.getZ() + off[1]);
            if (scanMatch.test(minecraft.level.getBlockState(mutable)) && !underFeet(minecraft, mutable)) {
                SCAN_BUFFER.add(mutable.immutable());
            }

            scanY++;
            if (scanY > SCAN_RADIUS) {
                scanY = -SCAN_RADIUS;
                scanOffsetIndex++;
            }
        }

        if (scanOffsetIndex >= total) {
            // 扫描完成
            scanActive = false;
            BlockPos center = minecraft.player.blockPosition();
            SCAN_BUFFER.sort((a, b) -> Double.compare(a.distSqr(center), b.distSqr(center)));
            while (SCAN_BUFFER.size() > 24) {
                SCAN_BUFFER.remove(SCAN_BUFFER.size() - 1);
            }

            gatherTargets.addAll(SCAN_BUFFER);
            SCAN_BUFFER.clear();

            if (gatherTargets.isEmpty()) {
                // 没找到材料：拉长重扫间隔，避免频繁大扫描
                lastScan = System.currentTimeMillis() + 1600L;
                notifyScanEmpty(minecraft, gatherItem);
            } else {
                resetEmptyNotify(); // 找到了 → 重置提示频率
                notify(minecraft, "发现 " + gatherTargets.size() + " 处「" + name(gatherItem) + "」，马上采集");
            }
        }
    }

    /** 玩家脚下 3×3（含脚下两层）不采集，防止挖空自己掉下去。 */
    private static boolean underFeet(Minecraft minecraft, BlockPos pos) {
        BlockPos feet = minecraft.player.blockPosition();
        int dx = pos.getX() - feet.getX();
        int dz = pos.getZ() - feet.getZ();
        int dy = pos.getY() - (feet.getY() - 1);
        return Math.abs(dx) <= 1 && Math.abs(dz) <= 1 && dy >= -1 && dy <= 0;
    }

    // ------------------------------------------------------------------
    // 低级工具销毁 + 命令 id
    // ------------------------------------------------------------------

    private static void discardLowerTools(Minecraft minecraft, Item achieved) {
        List<Item> toDiscard = new ArrayList<>();

        if (achieved == Items.STONE_PICKAXE) toDiscard.add(Items.WOODEN_PICKAXE);
        if (achieved == Items.IRON_PICKAXE) { toDiscard.add(Items.WOODEN_PICKAXE); toDiscard.add(Items.STONE_PICKAXE); }
        if (achieved == Items.DIAMOND_PICKAXE) { toDiscard.add(Items.WOODEN_PICKAXE); toDiscard.add(Items.STONE_PICKAXE); toDiscard.add(Items.IRON_PICKAXE); }
        if (achieved == Items.IRON_AXE) { toDiscard.add(Items.WOODEN_AXE); toDiscard.add(Items.STONE_AXE); }

        for (Item item : toDiscard) {
            if (count(minecraft, item) > 0) {
                send("arrowdiscard " + id(item));
            }
        }
    }

    private static String id(Item item) {
        return net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item).toString();
    }
}
