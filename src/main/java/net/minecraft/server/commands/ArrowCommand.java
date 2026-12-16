package net.minecraft.server.commands;


import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.world.entity.player.Player;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.arguments.item.ItemArgument;
import net.minecraft.commands.arguments.item.ItemInput;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.server.TickTask;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.CraftingAccess;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;

/**
 * /arrow 指令：让光标箭头飞过去，在目标坐标做一次「左键破坏」或「右键放置」。
 *
 * 语法：
 *   /arrow none          <x> <y> <z> L     空手破坏
 *   /arrow <物品>        <x> <y> <z> L     带着物品去破坏（物品只作视觉携带，不消耗）
 *   /arrow <物品>        <x> <y> <z> R     带着物品去放置（必须背包里有，消耗一个）
 *   /arrow none          <x> <y> <z> R     空手放置 -> 无效
 *
 * 动作在箭头飞到之后才执行：飞行时间由服务端和客户端用同一个公式算出，
 * 这样客户端动画和方块变化能对得上（见 flightTicks）。
 */
public class ArrowCommand {
    /** 单向飞行时间：1 秒 = 20 tick。客户端动画复用同一个常量。 */
    public static final int FLIGHT_TICKS = 20;
    /** 一个完整动作占用的时间：1s 去 + 1s 回。 */
    public static final int BUSY_TICKS = FLIGHT_TICKS * 2;
    /** 8 支蓝色箭头同时挖一块：约 1 + 7*0.9 = 7.3 倍速，封顶 4 支的 3.7 倍。 */
    public static final float SWARM_BOOST = 1.0F + 3.0F * 0.9F;

    private static final SimpleCommandExceptionType ERROR_EMPTY_HAND = new SimpleCommandExceptionType(
            Component.literal("空手不能放置方块"));
    private static final SimpleCommandExceptionType ERROR_NOT_BLOCK = new SimpleCommandExceptionType(
            Component.literal("这个物品不是方块，无法放置"));
    private static final SimpleCommandExceptionType ERROR_NO_ITEM = new SimpleCommandExceptionType(
            Component.literal("背包里没有这个物品"));

    /** 控制台同步过来的设置：生存式挖掘 / 是否掉落。 */
    public static boolean survivalMining;
    public static boolean dropItems;

    /** 正在"慢慢挖"的目标。 */
    /**
     * 挖掘进度。breakerId 用「玩家 id 取负」：原版 destroyBlockProgress 会跳过 id 相同的玩家
     * （那个玩家的裂纹由客户端自己预测），所以必须换个 id，包才会发到本人。
     */
    private record Mining(ServerPlayer player, BlockPos pos, ItemStack tool, float progress, float boost) {
    }

    private static final List<ArrowCommand.Mining> MINING = new ArrayList<>();

    /** 等待执行的动作（MinecraftServer 的 TickTask 会因为"有空闲时间"提前跑，不能用）。 */
    private static final List<ArrowCommand.Pending> PENDING = new ArrayList<>();
    /** 姣忎釜鐜╁涓婃鎸ョ爫鐨?tick锛岀敤浜庤妭娴併€?*/
    private static final java.util.Map<java.util.UUID, Integer> ATTACK_LAST = new java.util.HashMap<>();

    /** 由 MinecraftServer.tickServer 每 tick 调用一次。 */
    public static void tick(MinecraftServer server) {
        tickMining(server);

        if (PENDING.isEmpty()) {
            return;
        }

        int now = server.getTickCount();
        PENDING.removeIf(pending -> {
            if (now < pending.tick()) {
                return false;
            }

            try {
                pending.action().run();
            } catch (Throwable throwable) {
                System.out.println("[ArrowCommand] 执行失败: " + throwable);
            }

            return true;
        });
    }

    private record Pending(int tick, Runnable action) {
    }

    /** 每个玩家上一次动作的占用截止 tick：期间新指令直接无效。 */
    private static final java.util.Map<UUID, Integer> BUSY_UNTIL = new java.util.HashMap<>();

    private static final SimpleCommandExceptionType ERROR_BUSY = new SimpleCommandExceptionType(
            Component.literal("箭头还没归位，等一下再下指令"));


    /** Fabric 用：一次注册全部功能指令（开发期的 /arrow 与 /arrow again 已删除）。 */
    public static void registerAll(CommandDispatcher<CommandSourceStack> dispatcher, CommandBuildContext context) {
        registerSettings(dispatcher);
        registerPick(dispatcher);
        registerAttack(dispatcher);
        registerMine(dispatcher);
        registerGather(dispatcher);
        registerPlace(dispatcher);
        registerCraft(dispatcher);
        registerSmelt(dispatcher);
        registerDiscard(dispatcher);
        registerTrim(dispatcher);
        registerDiscardAll(dispatcher);
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, CommandBuildContext context) {
        dispatcher.register(
                Commands.literal("arrow")
                        .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.literal("none")
                                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                        .then(Commands.literal("L").executes(ctx -> run(ctx.getSource(), ItemStack.EMPTY, BlockPosArgument.getLoadedBlockPos(ctx, "pos"), false)))
                                        .then(Commands.literal("R").executes(ctx -> {
                                            throw ERROR_EMPTY_HAND.create();
                                        }))))
                        .then(Commands.argument("item", ItemArgument.item(context))
                                .suggests(ArrowCommand::suggestItems)
                                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                        .then(Commands.literal("L").executes(ctx -> run(ctx.getSource(), ItemArgument.getItem(ctx, "item").createItemStack(1, false), BlockPosArgument.getLoadedBlockPos(ctx, "pos"), false)))
                                        .then(Commands.literal("R").executes(ctx -> run(ctx.getSource(), ItemArgument.getItem(ctx, "item").createItemStack(1, false), BlockPosArgument.getLoadedBlockPos(ctx, "pos"), true))))));
    }

    /**
     * 物品补全：既按 ID 前缀匹配，也按显示名匹配（"comparator"、"redstone comparator" 都能补到）。
     * 原版 ItemArgument 只认 ID 前缀，所以红石比较器这类名字里带红石、ID 不带红石的就搜不到。
     */
    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions> suggestItems(
            com.mojang.brigadier.context.CommandContext<CommandSourceStack> context,
            com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
        String remaining = builder.getRemaining().toLowerCase(java.util.Locale.ROOT);
        String cleaned = remaining.replace("\"", "").trim();
        String[] tokens = cleaned.isEmpty() ? new String[0] : cleaned.split("\\s+");

        for (Item item : net.minecraft.core.registries.BuiltInRegistries.ITEM) {
            net.minecraft.resources.Identifier id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
            String path = id.getPath();
            String full = id.toString();

            boolean match = tokens.length == 0 || full.startsWith(remaining) || path.startsWith(remaining);
            if (!match) {
                String name = new ItemStack(item).getHoverName().getString().toLowerCase(java.util.Locale.ROOT);
                match = true;
                for (String token : tokens) {
                    if (!name.contains(token) && !path.contains(token)) {
                        match = false;
                        break;
                    }
                }
            }

            if (match) {
                builder.suggest(full);
            }
        }

        return builder.buildFuture();
    }
    /** 工程5：蓝色箭头群的自动挖掘。客户端盯住方块若干 tick 后发来。 */
    /** 合成请求的标记前缀（客户端拦截后不出现在聊天栏）。 */
    public static void registerPlace(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
                Commands.literal("arrowplace")
                        .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .then(Commands.argument("item", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                        .executes(ctx -> place(ctx.getSource(),
                                                BlockPosArgument.getLoadedBlockPos(ctx, "pos"),
                                                com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "item"))))));
    }

    private static int place(CommandSourceStack source, BlockPos pos, String itemId) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        ServerLevel level = source.getLevel();

        net.minecraft.resources.Identifier id = net.minecraft.resources.Identifier.tryParse(itemId);
        if (id == null) {
            return 0;
        }

        Item item = net.minecraft.core.registries.BuiltInRegistries.ITEM.getOptional(id).orElse(null);
        if (!(item instanceof BlockItem blockItem)) {
            return 0;
        }

        // 允许覆盖水/岩浆（搭桥经常要铺在水面上）
        BlockState existing = level.getBlockState(pos);
        if (!existing.isAir() && existing.getFluidState().isEmpty()) {
            return 0;
        }

        if (!hasItem(player, new ItemStack(item))) {
            return 0;
        }

        // 从背包扣掉一个
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(item)) {
                stack.shrink(1);
                break;
            }
        }

        BlockState state = blockItem.getBlock().defaultBlockState();
        // 半砖统一放成「上半砖」（type=TOP），方便垫脚/搭桥
        if (state.getBlock() instanceof net.minecraft.world.level.block.SlabBlock) {
            state = state.setValue(net.minecraft.world.level.block.SlabBlock.TYPE,
                    net.minecraft.world.level.block.state.properties.SlabType.TOP);
        }
        level.setBlockAndUpdate(pos, state);
        level.playSound(null, pos, state.getSoundType().getPlaceSound(), net.minecraft.sounds.SoundSource.BLOCKS, 0.8F, 1.0F);
        return 1;
    }
    public static void registerMine(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
                Commands.literal("arrowmine")
                        .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .executes(ctx -> mine(ctx.getSource(), BlockPosArgument.getLoadedBlockPos(ctx, "pos"), 4))
                                .then(Commands.argument("cursors", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 10))
                                        .executes(ctx -> mine(ctx.getSource(), BlockPosArgument.getLoadedBlockPos(ctx, "pos"),
                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "cursors"))))));
    }

    /** /arrowgather <pos> [cursors]：生存模式采集专用——瞬间破坏，且**总是掉落**（不依赖「破坏掉落」开关）。 */
    public static void registerGather(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
                Commands.literal("arrowgather")
                        .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .executes(ctx -> gather(ctx.getSource(), BlockPosArgument.getLoadedBlockPos(ctx, "pos")))
                                .then(Commands.argument("cursors", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 10))
                                        .executes(ctx -> gather(ctx.getSource(), BlockPosArgument.getLoadedBlockPos(ctx, "pos"))))));
    }

    private static int gather(CommandSourceStack source, BlockPos pos) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        ServerLevel level = source.getLevel();
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return 0;
        }

        // 采集：总是掉落（让绿箭头回收）
        System.out.println("[GATHER] " + pos + " " + state.getBlock().getName().getString());
        level.destroyBlock(pos, true);
        return 1;
    }

    private static int mine(CommandSourceStack source, BlockPos pos, int cursors) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        ServerLevel level = source.getLevel();
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return 0;
        }

        // 同一坐标已经在挖就别重复排
        for (Mining existing : MINING) {
            if (existing.pos().equals(pos) && existing.player() == player) {
                return 0;
            }
        }

        ItemStack tool = ArrowAttack.bestSword(player);
        ItemStack pickaxe = findBestPickaxe(player);

        if (!survivalMining) {
            // 创造式：直接破坏
            level.destroyBlock(pos, dropItems);
            return 1;
        }

        float boost = 1.0F + (Math.max(1, cursors) - 1) * 0.9F;
        startMining(level, player, pos, pickaxe.isEmpty() ? ItemStack.EMPTY : pickaxe, boost);
        return 1;
    }

    /** 背包里最好的一把镐（供自动挖掘使用）。 */
    private static ItemStack findBestPickaxe(ServerPlayer player) {
        ItemStack[] order = {
                new ItemStack(Items.NETHERITE_PICKAXE),
                new ItemStack(Items.DIAMOND_PICKAXE),
                new ItemStack(Items.GOLDEN_PICKAXE),
                new ItemStack(Items.IRON_PICKAXE),
                new ItemStack(Items.STONE_PICKAXE),
                new ItemStack(Items.WOODEN_PICKAXE)
        };
        for (ItemStack candidate : order) {
            for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
                ItemStack stack = player.getInventory().getItem(slot);
                if (!stack.isEmpty() && stack.is(candidate.getItem())) {
                    return stack;
                }
            }
        }

        return ItemStack.EMPTY;
    }
    public static void registerAttack(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
                Commands.literal("arrowattack")
                        .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.argument("id", com.mojang.brigadier.arguments.IntegerArgumentType.integer(0))
                                .executes(ctx -> attack(ctx.getSource(),
                                        com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "id")))));
    }

    /** 客户端按住 O 时每次挥砍发一条，这里立刻结算（瞬发）。 */
    private static int attack(CommandSourceStack source, int entityId) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        ServerLevel level = source.getLevel();

        // 不再按 tick 去重：多支箭头可能在同一 tick 各砍一次，全都要结算
        net.minecraft.world.entity.Entity entity = level.getEntity(entityId);
        if (entity == null) {
            return 0;
        }

        ArrowAttack.strike(player, level, entity);
        return 1;
    }
    public static void registerPick(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
                Commands.literal("arrowpick")
                        .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.argument("id", com.mojang.brigadier.arguments.IntegerArgumentType.integer(0))
                                .executes(ctx -> pick(ctx.getSource(),
                                        com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "id")))));
    }

    /** 客户端按 I 后发来的拾取请求：飞过去的那一刻把这堆掉落物收进背包。 */
    private static int pick(CommandSourceStack source, int entityId) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        ServerLevel level = source.getLevel();
        net.minecraft.world.entity.Entity entity = level.getEntity(entityId);
        if (!(entity instanceof net.minecraft.world.entity.item.ItemEntity itemEntity) || !itemEntity.isAlive()) {
            throw ERROR_NO_ITEM.create();
        }

        int now = level.getServer().getTickCount();
        BUSY_UNTIL.put(player.getUUID(), now + FLIGHT_TICKS * 2);
        PENDING.add(new Pending(now + FLIGHT_TICKS, () -> {
            net.minecraft.world.entity.Entity target = level.getEntity(entityId);
            if (target instanceof net.minecraft.world.entity.item.ItemEntity item
                    && item.isAlive()
                    && !item.getItem().isEmpty()) {
                // 原版拾取逻辑：进背包、合并、播放音效
                item.playerTouch(player);
            }
        }));

        return 1;
    }
    private static int run(CommandSourceStack source, ItemStack stack, BlockPos pos, boolean place) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        ServerLevel level = source.getLevel();

        if (place) {
            if (stack.isEmpty()) {
                throw ERROR_EMPTY_HAND.create();
            }

            if (!(stack.getItem() instanceof BlockItem)) {
                throw ERROR_NOT_BLOCK.create();
            }

            if (!hasItem(player, stack)) {
                throw ERROR_NO_ITEM.create();
            }
        }

        MinecraftServer server = source.getServer();
        int now = server.getTickCount();
        Integer busyUntil = BUSY_UNTIL.get(player.getUUID());
        if (busyUntil != null && now < busyUntil) {
            throw ERROR_BUSY.create();
        }

        int ticks = FLIGHT_TICKS;
        int busy = BUSY_TICKS;
        if (!place && survivalMining) {
            busy = FLIGHT_TICKS + ticksFor(player, stack, level, pos) + 4;
        }

        BUSY_UNTIL.put(player.getUUID(), now + busy);

        System.out.println("[ArrowCommand] 排队 at tick " + now + "，将在 " + (now + ticks) + " 执行");
        PENDING.add(new Pending(now + ticks, () -> {
            System.out.println("[ArrowCommand] 执行 at tick " + server.getTickCount());
            try {
                if (place) {
                    if (!(stack.getItem() instanceof BlockItem blockItem)) {
                        return;
                    }

                    if (!consumeItem(player, stack)) {
                        return;
                    }

                    BlockState state = blockItem.getBlock().defaultBlockState();
                    if (!level.getBlockState(pos).isAir()) {
                        level.removeBlock(pos, false);
                    }

                    level.setBlock(pos, state, 3);
                } else if (survivalMining) {
                    startMining(level, player, pos, stack);
                } else {
                    level.destroyBlock(pos, dropItems);
                }
            } catch (Throwable throwable) {
                System.out.println("[ArrowCommand] 执行失败: " + throwable);
            }
        }));

        source.sendSuccess(() -> Component.literal(
                (place ? "箭头去放置 " : "箭头去破坏 ") + pos.getX() + " " + pos.getY() + " " + pos.getZ()
                        + "（" + ticks + " tick 后生效）"), false);
        return 1;
    }

    /** 敲碎这个方块需要多少 tick（客户端用它决定悬停多久）。 */
    /** 与服务端完全一致的空手/携带工具挖掘速度（含效率、急迫、疲劳、水下、离地惩罚）。 */
    public static float destroySpeed(Player player, ItemStack tool, BlockState state) {
        return destroySpeed(player, tool, state, false);
    }

    /**
     * @param stable true = 忽略玩家自身的姿态惩罚（悬空 ÷5、水下）。
     *               箭头是独立执行者，不该继承玩家飞在半空带来的减速。
     */
    public static float destroySpeed(Player player, ItemStack tool, BlockState state, boolean stable) {
        float speed = tool.isEmpty() ? 1.0F : tool.getDestroySpeed(state);
        if (speed > 1.0F) {
            speed += (float)player.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.MINING_EFFICIENCY);
        }

        if (net.minecraft.world.effect.MobEffectUtil.hasDigSpeed(player)) {
            speed *= 1.0F + (net.minecraft.world.effect.MobEffectUtil.getDigSpeedAmplification(player) + 1) * 0.2F;
        }

        if (player.hasEffect(net.minecraft.world.effect.MobEffects.MINING_FATIGUE)) {
            float factor = switch (player.getEffect(net.minecraft.world.effect.MobEffects.MINING_FATIGUE).getAmplifier()) {
                case 0 -> 0.3F;
                case 1 -> 0.09F;
                case 2 -> 0.0027F;
                default -> 8.1E-4F;
            };
            speed *= factor;
        }

        speed *= (float)player.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.BLOCK_BREAK_SPEED);
        if (!stable && player.isEyeInFluid(net.minecraft.tags.FluidTags.WATER)) {
            speed *= (float)player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.SUBMERGED_MINING_SPEED).getValue();
        }

        if (!stable && !player.onGround()) {
            speed /= 5.0F;
        }

        return speed;
    }

    /** 敲碎某个方块需要多少 tick（客户端悬停也用这个）。 */
    public static int ticksFor(Player player, ItemStack tool, net.minecraft.world.level.BlockGetter level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return 0;
        }

        float hardness = state.getDestroySpeed(level, pos);
        if (hardness < 0.0F) {
            return 0;
        }

        float speed = destroySpeed(player, tool, state, true);
        boolean correctTool = !state.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(state);
        int divisor = correctTool ? 30 : 100;
        return (int)Math.ceil(hardness * divisor / Math.max(speed, 0.1F));
    }

    private static void startMining(ServerLevel level, ServerPlayer player, BlockPos pos, ItemStack tool) {
        startMining(level, player, pos, tool, 1.0F);
    }

    /** @param boost 蜂群加速：n 支箭头同时挖时约 1+(n-1)*0.9 */
    private static void startMining(ServerLevel level, ServerPlayer player, BlockPos pos, ItemStack tool, float boost) {
        BlockState state = level.getBlockState(pos);
        float hardness = state.getDestroySpeed(level, pos);
        if (hardness < 0.0F) {
            return;
        }

        System.out.println("[MINE] start " + pos + " block=" + state.getBlock().getName().getString()
                + " hardness=" + hardness + " speed=" + destroySpeed(player, tool, state, true)
                + " correctTool=" + (!state.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(state))
                + " ticks=" + ticksFor(player, tool, level, pos) + " onGround=" + player.onGround()
                + " tool=" + (tool.isEmpty() ? "空手" : tool.getItem().toString()));
        MINING.add(new ArrowCommand.Mining(player, pos, tool, 0.0F, boost));
    }

    private static void tickMining(MinecraftServer server) {
        if (MINING.isEmpty()) {
            return;
        }

        for (int i = MINING.size() - 1; i >= 0; i--) {
            ArrowCommand.Mining mining = MINING.get(i);
            BlockPos pos = mining.pos();
            ServerLevel level = (ServerLevel)mining.player().level();
            BlockState state = level.getBlockState(pos);
            if (!level.isLoaded(pos) || state.isAir()) {
                MINING.remove(i);
                continue;
            }

            // 每 tick 累积一点进度，和"长按左键"完全一致：进度满 1 才破坏
            float hardness = state.getDestroySpeed(level, pos);
            if (hardness < 0.0F) {
                MINING.remove(i);
                continue;
            }

            ItemStack tool = mining.tool();
            float speed = destroySpeed(mining.player(), tool, state, true);
            boolean correctTool = !state.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(state);
            int divisor = correctTool ? 30 : 100;
            float progress = mining.progress() + speed * mining.boost() / hardness / (float)divisor;
            if (progress >= 1.0F) {
                level.destroyBlockProgress(-mining.player().getId(), pos, -1);
                level.destroyBlock(pos, dropItems);
                System.out.println("[MINE] done " + pos + " at tick " + level.getServer().getTickCount());
                MINING.remove(i);
                continue;
            }

            level.destroyBlockProgress(-mining.player().getId(), pos, (int)(progress * 10.0F));
            MINING.set(i, new ArrowCommand.Mining(mining.player(), pos, tool, progress, mining.boost()));
        }
    }
    /** /arrowset：控制台用来同步行为开关（不是给玩家手打的）。 */
    public static void registerSettings(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
                Commands.literal("arrowset")
                        .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.literal("mining")
                                .then(Commands.literal("creative").executes(ctx -> {
                                    survivalMining = false;
                                    return 1;
                                }))
                                .then(Commands.literal("survival").executes(ctx -> {
                                    survivalMining = true;
                                    return 1;
                                })))
                        .then(Commands.literal("drops")
                                .then(Commands.literal("on").executes(ctx -> {
                                    dropItems = true;
                                    return 1;
                                }))
                                .then(Commands.literal("off").executes(ctx -> {
                                    dropItems = false;
                                    return 1;
                                }))));
    }

    private static boolean hasItem(ServerPlayer player, ItemStack stack) {
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack slot = player.getInventory().getItem(i);
            if (!slot.isEmpty() && ItemStack.isSameItemSameComponents(slot, stack)) {
                return true;
            }
        }

        return false;
    }

    private static boolean consumeItem(ServerPlayer player, ItemStack stack) {
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack slot = player.getInventory().getItem(i);
            if (!slot.isEmpty() && ItemStack.isSameItemSameComponents(slot, stack)) {
                slot.shrink(1);
                player.getInventory().setChanged();
                return true;
            }
        }

        return false;
    }



    /** /arrowcraft <item>：按原版配方扣料并产出（背包满则丢地上）。 */
    public static void registerCraft(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("arrowcraft")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.argument("item", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                        .executes(ctx -> craft(ctx.getSource(),
                                com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "item")))));
    }

    private static int craft(CommandSourceStack source, String itemId) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        ServerLevel level = source.getLevel();

        Identifier id = Identifier.tryParse(itemId);
        if (id == null) {
            return 0;
        }

        Item target = net.minecraft.core.registries.BuiltInRegistries.ITEM.getOptional(id).orElse(null);
        if (target == null) {
            return 0;
        }

        for (RecipeHolder<?> holder : source.getServer().getRecipeManager().getRecipes()) {
            Recipe<?> recipe = holder.value();
            if (!(recipe instanceof CraftingRecipe)) {
                continue;
            }

            java.util.List<Ingredient> needed = ingredientsOf(recipe);
            if (needed.isEmpty()) {
                continue;
            }

            ItemStack result = assemblePreview(recipe, source.registryAccess());
            if (result.isEmpty() || !result.is(target)) {
                continue;
            }

            if (!canConsume(player, needed)) {
                continue; // 该配方材料不够，试下一个同名产物配方（如木棍的木板/竹子两条路线）
            }

            consume(player, needed);

            ItemStack out = result.copy();
            if (!player.getInventory().add(out)) {
                player.drop(out, false);
            }

            level.playSound(null, player.blockPosition(), net.minecraft.sounds.SoundEvents.PLAYER_LEVELUP,
                    net.minecraft.sounds.SoundSource.PLAYERS, 0.4F, 1.6F);
            System.out.println("[CRAFT] ok " + target);
            return 1;
        }

        System.out.println("[CRAFT] fail " + target);
        return 0;
    }

    /** /arrowsmelt <rawId>：消耗 1 个原矿/生肉 + 1 煤，2 秒后产出 1 个成品（一次只烧一个，配一次动画）。 */
    public static void registerSmelt(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("arrowsmelt")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.argument("item", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                        .executes(ctx -> smelt(ctx.getSource(),
                                com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "item"), 1))));
    }

    private static int smelt(CommandSourceStack source, String rawId, int want) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        ServerLevel level = source.getLevel();

        Identifier id = Identifier.tryParse(rawId);
        if (id == null) {
            return 0;
        }

        Item raw = net.minecraft.core.registries.BuiltInRegistries.ITEM.getOptional(id).orElse(null);
        if (raw == null) {
            return 0;
        }

        Item cooked = null;
        for (RecipeHolder<?> holder : source.getServer().getRecipeManager().getRecipes()) {
            Recipe<?> recipe = holder.value();
            if (recipe instanceof SmeltingRecipe smeltRecipe && smeltRecipe.input().test(new ItemStack(raw))) {
                cooked = net.minecraft.world.item.crafting.CraftingAccess.smeltResult(smeltRecipe).getItem();
                break;
            }
        }

        if (cooked == null) {
            return 0;
        }

        int haveRaw = countItem(player, raw);
        int count = Math.max(1, Math.min(6, Math.min(want, haveRaw)));
        if (countItem(player, net.minecraft.world.item.Items.COAL) < 1
                && countItem(player, net.minecraft.world.item.Items.CHARCOAL) < 1) {
            return 0; // 没燃料
        }

        // 扣材料
        consumeN(player, raw, count);
        if (!consumeN(player, net.minecraft.world.item.Items.COAL, 1)) {
            consumeN(player, net.minecraft.world.item.Items.CHARCOAL, 1);
        }

        Item finalCooked = cooked;
        int finalCount = count;
        // 2 秒后逐个产出，掉在玩家脚下，交给绿箭头逐个回收
        PENDING.add(new Pending(source.getServer().getTickCount() + 40, () -> {
            for (int i = 0; i < finalCount; i++) {
                net.minecraft.world.entity.item.ItemEntity entity = new net.minecraft.world.entity.item.ItemEntity(
                        level, player.getX(), player.getY() + 0.5, player.getZ(), new ItemStack(finalCooked, 1));
                entity.setPickUpDelay(10);
                level.addFreshEntity(entity);
            }
        }));

        level.playSound(null, player.blockPosition(), net.minecraft.sounds.SoundEvents.FURNACE_FIRE_CRACKLE,
                net.minecraft.sounds.SoundSource.BLOCKS, 0.6F, 1.0F);
        System.out.println("[SMELT] " + rawId + " -> " + net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(cooked) + " x" + count);
        return 1;
    }

    /** /arrowdiscard <item>：指令级销毁背包里该物品的所有堆叠（不掉落）。 */
    public static void registerDiscard(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("arrowdiscard")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.argument("item", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                        .executes(ctx -> discard(ctx.getSource(),
                                com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "item")))));
    }

    private static int discard(CommandSourceStack source, String itemId) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        Identifier id = Identifier.tryParse(itemId);
        if (id == null) {
            return 0;
        }

        Item item = net.minecraft.core.registries.BuiltInRegistries.ITEM.getOptional(id).orElse(null);
        if (item == null) {
            return 0;
        }

        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                stack.setCount(0);
            }
        }

        return 1;
    }

    /** /arrow again 的重置标记：客户端拦截后把发育进度归零。 */
    public static final String RESET_MARKER = "\u0001AGAIN\u0001";

    /** /arrowtrim <item> <keep>：把该物品削减到不超过 keep 个（收集清单超阈值时用）。
     *  用 greedyString 再手动解析，避免 word() 不认物品 ID 里的冒号。 */
    public static void registerTrim(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("arrowtrim")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.argument("args", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            String[] parts = StringArgumentType.getString(ctx, "args").trim().split("\\s+");
                            if (parts.length < 2) {
                                return 0;
                            }

                            int keep;
                            try {
                                keep = Integer.parseInt(parts[1]);
                            } catch (NumberFormatException e) {
                                return 0;
                            }

                            return trim(ctx.getSource(), parts[0], keep);
                        })));
    }

    private static int trim(CommandSourceStack source, String itemId, int keep) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        Identifier id = Identifier.tryParse(itemId);
        if (id == null) {
            return 0;
        }

        Item item = net.minecraft.core.registries.BuiltInRegistries.ITEM.getOptional(id).orElse(null);
        if (item == null) {
            return 0;
        }

        int total = countItem(player, item);
        int excess = total - keep;
        if (excess <= 0) {
            return 0;
        }

        for (int i = player.getInventory().getContainerSize() - 1; i >= 0 && excess > 0; i--) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                int take = Math.min(excess, stack.getCount());
                stack.shrink(take);
                excess -= take;
            }
        }

        return 1;
    }

    /** /arrowdiscardall：销毁背包里所有「不在白名单里」的物品（收集清单用）。 */
    public static void registerDiscardAll(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("arrowdiscardall")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.argument("whitelist", StringArgumentType.greedyString())
                        .executes(ctx -> discardAll(ctx.getSource(),
                                StringArgumentType.getString(ctx, "whitelist")))));
    }

    private static int discardAll(CommandSourceStack source, String whitelist) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        java.util.Set<String> allowed = new java.util.HashSet<>();
        for (String part : whitelist.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                allowed.add(trimmed);
            }
        }

        int removed = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (stack.isEmpty()) {
                continue;
            }

            String key = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            boolean keep = allowed.contains(key)
                    || stack.is(ItemTags.LOGS) || stack.is(ItemTags.PLANKS)
                    || stack.is(ItemTags.WOODEN_SLABS)
                    || stack.is(ItemTags.PICKAXES) || stack.is(ItemTags.AXES)
                    || stack.is(ItemTags.SWORDS) || stack.is(ItemTags.SHOVELS)
                    || stack.is(ItemTags.HOES);
            if (!keep) {
                stack.setCount(0);
                removed++;
            }
        }

        return removed;
    }

    /** /arrow again：销毁所有生存相关材料，并让客户端重置发育进度重新跑。 */
    public static void registerAgain(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("arrow")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.literal("again")
                        .executes(ctx -> again(ctx.getSource()))));
    }

    private static int again(CommandSourceStack source) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();

        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (stack.isEmpty()) {
                continue;
            }

            Item item = stack.getItem();
            if (stack.is(ItemTags.LOGS) || stack.is(ItemTags.PLANKS) || stack.is(ItemTags.PICKAXES)
                    || stack.is(ItemTags.AXES) || stack.is(ItemTags.SWORDS)
                    || item == Items.STICK || item == Items.COBBLESTONE || item == Items.COBBLED_DEEPSLATE
                    || item == Items.BLACKSTONE || item == Items.COAL || item == Items.CHARCOAL
                    || item == Items.RAW_IRON || item == Items.IRON_INGOT || item == Items.DIAMOND
                    || item == Items.CRAFTING_TABLE || item == Items.FURNACE
                    || item == Items.IRON_ORE || item == Items.DEEPSLATE_IRON_ORE
                    || item == Items.COAL_ORE || item == Items.DEEPSLATE_COAL_ORE
                    || item == Items.DIAMOND_ORE || item == Items.DEEPSLATE_DIAMOND_ORE
                    || item == Items.DIRT || item == Items.GRASS_BLOCK
                    || item == Items.BREAD || item == Items.WHEAT
                    || item == Items.COOKED_MUTTON || item == Items.MUTTON
                    || item == Items.COOKED_BEEF || item == Items.BEEF
                    || item == Items.GOLD_INGOT || item == Items.RAW_GOLD
                    || item == Items.GOLD_ORE || item == Items.DEEPSLATE_GOLD_ORE) {
                stack.setCount(0);
            }
        }

        player.sendSystemMessage(Component.literal(RESET_MARKER));
        return 1;
    }

    private static java.util.List<Ingredient> ingredientsOf(Recipe<?> recipe) {
        java.util.List<Ingredient> out = new java.util.ArrayList<>();
        if (recipe instanceof ShapedRecipe shaped) {
            for (java.util.Optional<Ingredient> optional : CraftingAccess.shapedGrid(shaped)) {
                optional.ifPresent(ingredient -> {
                    if (!ingredient.isEmpty()) {
                        out.add(ingredient);
                    }
                });
            }
        } else if (recipe instanceof ShapelessRecipe shapeless) {
            for (Ingredient ingredient : CraftingAccess.shapelessIngredients(shapeless)) {
                if (!ingredient.isEmpty()) {
                    out.add(ingredient);
                }
            }
        }

        return out;
    }

    private static ItemStack assemblePreview(Recipe<?> recipe, net.minecraft.core.HolderLookup.Provider registries) {
        java.util.List<ItemStack> slots = new java.util.ArrayList<>(9);
        if (recipe instanceof ShapedRecipe shaped) {
            for (java.util.Optional<Ingredient> optional : CraftingAccess.shapedGrid(shaped)) {
                slots.add(optional.isPresent()
                        ? optional.get().items().findFirst().map(h -> new ItemStack(h.value())).orElse(ItemStack.EMPTY)
                        : ItemStack.EMPTY);
            }
        } else if (recipe instanceof ShapelessRecipe shapeless) {
            for (Ingredient ingredient : CraftingAccess.shapelessIngredients(shapeless)) {
                slots.add(ingredient.items().findFirst().map(h -> new ItemStack(h.value())).orElse(ItemStack.EMPTY));
            }
        }

        while (slots.size() < 9) {
            slots.add(ItemStack.EMPTY);
        }

        return ((Recipe<CraftingInput>)recipe).assemble(CraftingInput.of(3, 3, slots), registries);
    }

    private static boolean canConsume(ServerPlayer player, java.util.List<Ingredient> needed) {
        int[] counts = new int[player.getInventory().getContainerSize()];
        for (int i = 0; i < counts.length; i++) {
            counts[i] = player.getInventory().getItem(i).getCount();
        }

        for (Ingredient ingredient : needed) {
            boolean ok = false;
            for (int i = 0; i < counts.length; i++) {
                if (counts[i] > 0 && ingredient.test(player.getInventory().getItem(i))) {
                    counts[i]--;
                    ok = true;
                    break;
                }
            }

            if (!ok) {
                return false;
            }
        }

        return true;
    }

    private static void consume(ServerPlayer player, java.util.List<Ingredient> needed) {
        for (Ingredient ingredient : needed) {
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                ItemStack stack = player.getInventory().getItem(i);
                if (!stack.isEmpty() && ingredient.test(stack)) {
                    stack.shrink(1);
                    break;
                }
            }
        }
    }

    private static int countItem(ServerPlayer player, Item item) {
        int total = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                total += stack.getCount();
            }
        }

        return total;
    }

    private static boolean consumeN(ServerPlayer player, Item item, int count) {
        int remaining = count;
        for (int i = 0; i < player.getInventory().getContainerSize() && remaining > 0; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                int take = Math.min(remaining, stack.getCount());
                stack.shrink(take);
                remaining -= take;
            }
        }

        return remaining == 0;
    }
}
