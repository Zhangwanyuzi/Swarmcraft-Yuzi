package net.minecraft.client;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * 收集清单（第三条线路）：并行于发育路线，按阈值囤积固定物品、超阈值销毁、白名单外全部销毁。
 */
public final class CollectList {
    private static final int SLOT_MS = 500;
    // 扫描
    private static final int SCAN_RADIUS = 50;
    private static final int SCAN_BUDGET = 100000;
    private static final List<int[]> SCAN_OFFSETS = new ArrayList<>();
    private static boolean scanActive;
    private static int scanOffsetIndex;
    private static int scanY;
    private static BlockPos scanOrigin;
    private static final java.util.LinkedHashMap<Item, List<BlockPos>> SCAN_FOUND = new java.util.LinkedHashMap<>();
    private static final List<BlockPos> gatherTargets = new ArrayList<>();

    private static long lastTick;
    private static long lastTrimMs;
    private static long lastSmeltMs;
    private static long lastKillMs;
    private static long lastDiscardMs;

    /** 白名单：这些物品不会被「白名单外销毁」清掉（工具/原木/木板由服务端 tag 兜底）。 */
    private static final String WHITELIST = String.join(",",
            "minecraft:crafting_table", "minecraft:stick", "minecraft:cobblestone",
            "minecraft:coal", "minecraft:charcoal", "minecraft:raw_iron", "minecraft:iron_ingot",
            "minecraft:diamond", "minecraft:furnace", "minecraft:dirt", "minecraft:bread",
            "minecraft:cooked_mutton", "minecraft:cooked_beef", "minecraft:gold_ingot",
            "minecraft:raw_gold", "minecraft:mutton", "minecraft:beef", "minecraft:wheat",
            "minecraft:cobblestone_slab", "minecraft:cobbled_deepslate_slab",
            "minecraft:oak_slab", "minecraft:spruce_slab", "minecraft:birch_slab",
            "minecraft:jungle_slab", "minecraft:acacia_slab", "minecraft:dark_oak_slab",
            "minecraft:mangrove_slab", "minecraft:cherry_slab", "minecraft:bamboo_slab",
            "minecraft:crimson_slab", "minecraft:warped_slab");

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

    private CollectList() {
    }

    public static List<BlockPos> gatherTargets() {
        return gatherTargets;
    }

    /** 收集清单是否正在采集（有目标或扫描中）。绿箭头此时需要扩大回收半径。 */
    public static boolean isGathering() {
        return !gatherTargets.isEmpty() || scanActive;
    }

    public static boolean isGatherTarget(BlockPos pos) {
        for (BlockPos target : gatherTargets) {
            if (target.equals(pos)) {
                return true;
            }
        }

        return false;
    }

    public static void reset() {
        gatherTargets.clear();
        SCAN_FOUND.clear();
        scanActive = false;
        lastTick = 0L;
        lastTrimMs = 0L;
        lastSmeltMs = 0L;
        lastKillMs = 0L;
        lastDiscardMs = 0L;
    }

    public static void tick(Minecraft minecraft) {
        if (!ArrowSettings.isSurvival()) {
            reset();
            return;
        }

        if (minecraft.player == null || minecraft.level == null) {
            return;
        }

        if (SurvivalPlanner.zHeld()) {
            return;
        }

        long now = System.currentTimeMillis();
        if (now - lastTick < SLOT_MS) {
            return;
        }

        lastTick = now;

        // 扫描推进
        if (scanActive) {
            stepScan(minecraft);
            return;
        }

        // 1. 白名单外物品：立刻销毁
        if (now - lastDiscardMs > 1000L) {
            lastDiscardMs = now;
            send(minecraft, "arrowdiscardall " + WHITELIST);
        }

        // 2. 超阈值：销毁多余
        if (now - lastTrimMs > 1000L) {
            lastTrimMs = now;
            trimExcess(minecraft);
        }

        // 3. 冶炼
        if (now - lastSmeltMs > 2500L) {
            lastSmeltMs = now;
            smeltIfReady(minecraft);
        }

        // 4. 杀羊/牛
        if (now - lastKillMs > 1000L) {
            lastKillMs = now;
            killAnimals(minecraft);
        }

        // 5. 面包
        craftBread(minecraft);

        // 5.5 垫脚用半砖：圆石台阶 32 / 木制台阶 32，常驻
        craftSlabs(minecraft);

        // 6. 采集扫描（有缺口就扫）
        if (anyNeeded(minecraft)) {
            startScan(minecraft);
        } else {
            gatherTargets.clear();
        }
    }

    // ------------------------------------------------------------------
    // 扫描
    // ------------------------------------------------------------------

    private static void startScan(Minecraft minecraft) {
        if (scanActive) {
            return;
        }

        scanOrigin = minecraft.player.blockPosition();
        scanOffsetIndex = 0;
        scanY = -SCAN_RADIUS;
        scanActive = true;
        SCAN_FOUND.clear();
        stepScan(minecraft);
    }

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
            BlockState state = minecraft.level.getBlockState(mutable);
            Item cls = classify(state);
            if (cls != null && neededForRaw(minecraft, cls) && !underFeet(minecraft, mutable)) {
                List<BlockPos> list = SCAN_FOUND.computeIfAbsent(cls, k -> new ArrayList<>());
                if (list.size() < 3) {
                    list.add(mutable.immutable());
                }
            }

            scanY++;
            if (scanY > SCAN_RADIUS) {
                scanY = -SCAN_RADIUS;
                scanOffsetIndex++;
            }
        }

        if (scanOffsetIndex >= total) {
            scanActive = false;
            gatherTargets.clear();
            for (List<BlockPos> list : SCAN_FOUND.values()) {
                gatherTargets.addAll(list);
            }
            SCAN_FOUND.clear();
        }
    }

    private static Item classify(BlockState state) {
        if (state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK)) {
            return Items.DIRT;
        }
        if (state.is(Blocks.COAL_ORE) || state.is(Blocks.DEEPSLATE_COAL_ORE)) {
            return Items.COAL;
        }
        if (state.is(Blocks.IRON_ORE) || state.is(Blocks.DEEPSLATE_IRON_ORE)) {
            return Items.RAW_IRON;
        }
        if (state.is(Blocks.GOLD_ORE) || state.is(Blocks.DEEPSLATE_GOLD_ORE)) {
            return Items.RAW_GOLD;
        }
        if (state.is(Blocks.DIAMOND_ORE) || state.is(Blocks.DEEPSLATE_DIAMOND_ORE)) {
            return Items.DIAMOND;
        }
        if (state.is(Blocks.STONE) || state.is(Blocks.COBBLESTONE)) {
            return Items.COBBLESTONE;
        }
        if (state.is(Blocks.WHEAT) && state.getValue(CropBlock.AGE) == CropBlock.MAX_AGE) {
            return Items.WHEAT;
        }
        return null;
    }

    private static boolean neededForRaw(Minecraft minecraft, Item raw) {
        if (raw == Items.DIRT) return count(minecraft, Items.DIRT) < 64;
        if (raw == Items.COAL) return count(minecraft, Items.COAL) < 64;
        if (raw == Items.RAW_IRON) {
            return count(minecraft, Items.IRON_INGOT) < 64 && count(minecraft, Items.RAW_IRON) < 64;
        }
        if (raw == Items.RAW_GOLD) return count(minecraft, Items.RAW_GOLD) < 32;
        if (raw == Items.DIAMOND) return true;
        if (raw == Items.COBBLESTONE) return count(minecraft, Items.COBBLESTONE) < 64;
        if (raw == Items.WHEAT) return count(minecraft, Items.BREAD) < 64;
        return false;
    }

    private static boolean anyNeeded(Minecraft minecraft) {
        for (Item raw : new Item[]{Items.DIRT, Items.COAL, Items.RAW_IRON, Items.RAW_GOLD,
                Items.DIAMOND, Items.COBBLESTONE, Items.WHEAT}) {
            if (neededForRaw(minecraft, raw)) {
                return true;
            }
        }
        return false;
    }

    private static boolean underFeet(Minecraft minecraft, BlockPos pos) {
        BlockPos feet = minecraft.player.blockPosition();
        int dx = pos.getX() - feet.getX();
        int dz = pos.getZ() - feet.getZ();
        int dy = pos.getY() - (feet.getY() - 1);
        return Math.abs(dx) <= 1 && Math.abs(dz) <= 1 && dy >= -1 && dy <= 0;
    }

    // ------------------------------------------------------------------
    // 销毁 / 冶炼 / 合成 / 杀动物
    // ------------------------------------------------------------------

    private static void trimExcess(Minecraft minecraft) {
        trim(minecraft, Items.DIRT, 64);
        trim(minecraft, Items.COAL, 64);
        trim(minecraft, Items.IRON_INGOT, 64);
        trim(minecraft, Items.BREAD, 64);
        trim(minecraft, Items.COOKED_MUTTON, 64);
        trim(minecraft, Items.COOKED_BEEF, 64);
        trim(minecraft, Items.COBBLESTONE, 64);
        // 铁锭/熟肉达标后销毁多余原料
        if (count(minecraft, Items.IRON_INGOT) >= 64) {
            trim(minecraft, Items.RAW_IRON, 0);
        }
        if (count(minecraft, Items.COOKED_MUTTON) >= 64) {
            trim(minecraft, Items.MUTTON, 0);
        }
        if (count(minecraft, Items.COOKED_BEEF) >= 64) {
            trim(minecraft, Items.BEEF, 0);
        }
        if (count(minecraft, Items.BREAD) >= 64) {
            trim(minecraft, Items.WHEAT, 0);
        }
        // 垫脚半砖：各 32 常驻
        trim(minecraft, Items.COBBLESTONE_SLAB, 32);
        trim(minecraft, Items.COBBLED_DEEPSLATE_SLAB, 32);
        trim(minecraft, Items.OAK_SLAB, 32);
        trim(minecraft, Items.SPRUCE_SLAB, 32);
        trim(minecraft, Items.BIRCH_SLAB, 32);
        trim(minecraft, Items.JUNGLE_SLAB, 32);
        trim(minecraft, Items.ACACIA_SLAB, 32);
        trim(minecraft, Items.DARK_OAK_SLAB, 32);
        trim(minecraft, Items.MANGROVE_SLAB, 32);
        trim(minecraft, Items.CHERRY_SLAB, 32);
        trim(minecraft, Items.BAMBOO_SLAB, 32);
        trim(minecraft, Items.CRIMSON_SLAB, 32);
        trim(minecraft, Items.WARPED_SLAB, 32);
    }

    private static void trim(Minecraft minecraft, Item item, int keep) {
        if (count(minecraft, item) > keep) {
            send(minecraft, "arrowtrim " + id(item) + " " + keep);
        }
    }

    private static void smeltIfReady(Minecraft minecraft) {
        // 动画进行中：等这一轮烧完再烧下一轮
        if (CraftAnimation.isActive() || SmeltAnimation.isActive()) {
            return;
        }

        // 先确定要烧什么
        Item raw = null;
        if (count(minecraft, Items.RAW_GOLD) >= 32
                && count(minecraft, Items.COAL) + count(minecraft, Items.CHARCOAL) > 0) {
            raw = Items.RAW_GOLD;
        } else if (count(minecraft, Items.IRON_INGOT) < 64 && count(minecraft, Items.RAW_IRON) > 0
                && count(minecraft, Items.COAL) + count(minecraft, Items.CHARCOAL) > 0) {
            raw = Items.RAW_IRON;
        } else if (count(minecraft, Items.COOKED_MUTTON) < 64 && count(minecraft, Items.MUTTON) > 0
                && count(minecraft, Items.COAL) + count(minecraft, Items.CHARCOAL) > 0) {
            raw = Items.MUTTON;
        } else if (count(minecraft, Items.COOKED_BEEF) < 64 && count(minecraft, Items.BEEF) > 0
                && count(minecraft, Items.COAL) + count(minecraft, Items.CHARCOAL) > 0) {
            raw = Items.BEEF;
        }

        if (raw == null) {
            return;
        }

        // 要烧的东西 > 16 → 一次用 4 个熔炉（4 个产物）；否则 1 个
        int want = totalSmeltable(minecraft) > 16 ? 4 : 1;
        int nearby = SmeltAnimation.nearbyFurnaceCount(minecraft);

        // 熔炉不够：先造/放
        if (nearby < want) {
            int have = count(minecraft, Items.FURNACE);
            if (have < 1) {
                if (count(minecraft, Items.COBBLESTONE) >= 8 * want) {
                    // 一次造够（8 圆石/个）
                    for (int i = 0; i < want; i++) {
                        send(minecraft, "arrowcraft minecraft:furnace");
                    }
                } else if (count(minecraft, Items.COBBLESTONE) >= 8) {
                    send(minecraft, "arrowcraft minecraft:furnace");
                }
                return;
            }

            // 有熔炉物品：一次补放 want 个
            int toPlace = Math.min(want - nearby, have);
            placeFurnaces(minecraft, toPlace);
            return;
        }

        // 一次烧 min(want, 熔炉数, 原料数) 个
        int n = Math.min(want, Math.min(nearby, count(minecraft, raw)));
        n = Math.max(1, n);
        for (int i = 0; i < n; i++) {
            send(minecraft, "arrowsmelt " + id(raw));
        }
        SmeltAnimation.start(minecraft, raw);
    }

    /** 背包里待烧物品总数（铁矿/金矿/生羊肉/生牛肉）。 */
    private static int totalSmeltable(Minecraft minecraft) {
        return count(minecraft, Items.RAW_IRON) + count(minecraft, Items.RAW_GOLD)
                + count(minecraft, Items.MUTTON) + count(minecraft, Items.BEEF);
    }

    /** 在玩家周围找 n 个空位，一次放下 n 个熔炉。 */
    private static void placeFurnaces(Minecraft minecraft, int n) {
        int placed = 0;
        for (int dist = 3; dist <= 5 && placed < n; dist++) {
            for (int a = 0; a < 8 && placed < n; a++) {
                double rad = a * Math.PI / 4.0;
                int dx = (int)Math.round(Math.cos(rad) * dist);
                int dz = (int)Math.round(Math.sin(rad) * dist);
                if (dx == 0 && dz == 0) {
                    continue;
                }

                for (int dy = 1; dy >= -1; dy--) {
                    BlockPos p = minecraft.player.blockPosition().offset(dx, dy, dz);
                    if (minecraft.level.getBlockState(p).isAir()
                            && minecraft.level.getBlockState(p.below()).isFaceSturdy(
                                    minecraft.level, p.below(), net.minecraft.core.Direction.UP)) {
                        send(minecraft, "arrowplace " + p.getX() + " " + p.getY() + " " + p.getZ() + " minecraft:furnace");
                        placed++;
                        break;
                    }
                }
            }
        }
    }

    private static boolean hasItem(Minecraft minecraft, Item item) {
        var inventory = minecraft.player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (!inventory.getItem(i).isEmpty() && inventory.getItem(i).is(item)) {
                return true;
            }
        }
        return false;
    }

    private static void craftBread(Minecraft minecraft) {
        if (count(minecraft, Items.BREAD) < 64 && count(minecraft, Items.WHEAT) >= 3) {
            send(minecraft, "arrowcraft minecraft:bread");
        }
    }

    /** 垫脚半砖：圆石台阶 32、木制台阶 32，常驻。 */
    private static void craftSlabs(Minecraft minecraft) {
        if (count(minecraft, Items.COBBLESTONE_SLAB) < 32
                && count(minecraft, Items.COBBLESTONE) >= 3) {
            send(minecraft, "arrowcraft minecraft:cobblestone_slab");
            return;
        }

        if (countWoodenSlabs(minecraft) < 32 && countAnyPlanks(minecraft) >= 3) {
            send(minecraft, "arrowcraft minecraft:oak_slab");
        }
    }

    private static int countWoodenSlabs(Minecraft minecraft) {
        int total = 0;
        var inventory = minecraft.player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.isEmpty() && stack.is(net.minecraft.tags.ItemTags.WOODEN_SLABS)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static int countAnyPlanks(Minecraft minecraft) {
        int total = 0;
        var inventory = minecraft.player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.isEmpty() && stack.is(net.minecraft.tags.ItemTags.PLANKS)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static void killAnimals(Minecraft minecraft) {
        AABB box = minecraft.player.getBoundingBox().inflate(40.0);

        if (count(minecraft, Items.COOKED_MUTTON) < 64 && count(minecraft, Items.MUTTON) < 64) {
            Sheep sheep = nearest(minecraft.level.getEntitiesOfClass(Sheep.class, box));
            if (sheep != null) {
                send(minecraft, "arrowattack " + sheep.getId());
            }
        }

        if (count(minecraft, Items.COOKED_BEEF) < 64 && count(minecraft, Items.BEEF) < 64) {
            Cow cow = nearest(minecraft.level.getEntitiesOfClass(Cow.class, box));
            if (cow != null) {
                send(minecraft, "arrowattack " + cow.getId());
            }
        }
    }

    private static <T extends Entity> T nearest(List<T> list) {
        T best = null;
        double bestDist = Double.MAX_VALUE;
        for (T e : list) {
            if (!e.isAlive()) {
                continue;
            }
            double d = e.distanceToSqr(Minecraft.getInstance().player);
            if (d < bestDist) {
                bestDist = d;
                best = e;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private static int count(Minecraft minecraft, Item item) {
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

    private static String id(Item item) {
        return net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item).toString();
    }

    private static void send(Minecraft minecraft, String command) {
        if (minecraft.player != null && minecraft.player.connection != null) {
            minecraft.player.connection.sendCommand(command);
        }
    }
}
