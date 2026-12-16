package net.minecraft.client;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * 按下 Y 键时统计玩家前方 180° 扇形、半径 10 格内「真正可见」的方块与生物，
 * 并按「名称x数量」逐行打印到聊天栏。
 *
 * 可见性判定：
 *   1. 方块中心落在以眼睛为球心、半径 10 的球内；
 *   2. 方块中心的水平方向与玩家朝向夹角在 ±90° 之内（前方 180° 扇形）；
 *   3. 排除空气与不可渲染方块；
 *   4. 六个面都被不透明方块包住的方块直接跳过（不可能被看到）；
 *   5. 从眼睛向方块中心做体素射线步进，途中撞到任何「会遮挡」的方块即判为不可见。
 *      玻璃、树叶、花草、水这类 canOcclude() == false 的方块不算遮挡，符合直觉。
 *
 *   生物同理：球内 + 前方 180° + 到其碰撞箱中心无遮挡。玩家自身不计入。
 *
 * 名称固定读取 vanilla 的 zh_cn 语言表，因此即使客户端界面语言是英文，
 * 输出依然是「草方块x97 / 猪x11」这样的中文名。
 */
public final class VisibleSectorScan {
    public static final double RADIUS = 10.0;
    private static final double RAY_STEP = 0.2;
    private static final int MAX_LINES = 40;
    private static @Nullable Map<String, String> chineseNames;

    private VisibleSectorScan() {
    }

    public static void scan(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        Level level = minecraft.level;
        if (player == null || level == null) {
            return;
        }

        long startedAt = System.nanoTime();
        Vec3 eye = player.getEyePosition();
        double yaw = Math.toRadians(player.getYRot());
        Vec3 forward = new Vec3(-Math.sin(yaw), 0.0, Math.cos(yaw));
        double radiusSq = RADIUS * RADIUS;

        Map<String, Integer> blockCounts = new HashMap<>();
        Map<String, Integer> entityCounts = new HashMap<>();

        scanBlocks(level, eye, forward, radiusSq, player.blockPosition(), blockCounts);
        scanEntities(level, player, eye, forward, radiusSq, entityCounts);

        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L;
        List<Map.Entry<String, Integer>> blocks = sorted(blockCounts);
        List<Map.Entry<String, Integer>> entities = sorted(entityCounts);

        player.displayClientMessage(
                Component.literal("[可见扫描] 前方180° · 半径" + (int)RADIUS + "格 · " + elapsedMillis + "ms")
                        .withStyle(ChatFormatting.GOLD),
                false);

        if (blocks.isEmpty() && entities.isEmpty()) {
            player.displayClientMessage(Component.literal("（范围内没有可见的方块或生物）").withStyle(ChatFormatting.GRAY), false);
            return;
        }

        int printed = 0;
        for (Map.Entry<String, Integer> entry : blocks) {
            if (printed++ >= MAX_LINES) {
                break;
            }

            report(player, entry, ChatFormatting.WHITE);
        }

        for (Map.Entry<String, Integer> entry : entities) {
            if (printed++ >= MAX_LINES) {
                break;
            }

            report(player, entry, ChatFormatting.YELLOW);
        }

        int total = blocks.size() + entities.size();
        if (total > MAX_LINES) {
            player.displayClientMessage(
                    Component.literal("… 共 " + total + " 种，仅显示前 " + MAX_LINES + " 种").withStyle(ChatFormatting.GRAY), false);
        }
    }

    private static void scanBlocks(Level level, Vec3 eye, Vec3 forward, double radiusSq, BlockPos origin, Map<String, Integer> counts) {
        int range = (int)Math.ceil(RADIUS);
        for (int dx = -range; dx <= range; dx++) {
            for (int dz = -range; dz <= range; dz++) {
                if (dx * dx + dz * dz > radiusSq) {
                    continue;
                }

                for (int dy = -range; dy <= range; dy++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    Vec3 delta = Vec3.atCenterOf(pos).subtract(eye);
                    if (delta.lengthSqr() > radiusSq || !inFront(delta, forward)) {
                        continue;
                    }

                    if (!level.isLoaded(pos)) {
                        continue;
                    }

                    BlockState state = level.getBlockState(pos);
                    if (state.isAir() || state.getRenderShape() == RenderShape.INVISIBLE) {
                        continue;
                    }

                    if (state.canOcclude() && isEnclosed(level, pos)) {
                        continue;
                    }

                    if (!isBlockVisible(level, eye, pos)) {
                        continue;
                    }

                    counts.merge(blockName(state), 1, Integer::sum);
                }
            }
        }
    }

    private static void scanEntities(Level level, LocalPlayer player, Vec3 eye, Vec3 forward, double radiusSq, Map<String, Integer> counts) {
        AABB area = player.getBoundingBox().inflate(RADIUS + 1.0);
        for (Entity entity : level.getEntities(player, area)) {
            if (!(entity instanceof LivingEntity) || entity.isSpectator()) {
                continue;
            }

            AABB box = entity.getBoundingBox();
            Vec3 delta = box.getCenter().subtract(eye);
            double distanceSq = delta.lengthSqr();
            if (distanceSq > radiusSq || !inFront(delta, forward)) {
                continue;
            }

            if (!hasLineOfSight(level, eye, box, Math.sqrt(distanceSq))) {
                continue;
            }

            counts.merge(entityName(entity), 1, Integer::sum);
        }
    }

    /** 方块中心落在前方半平面内；正上/正下方夹角无定义，按“在范围内”处理。 */
    private static boolean inFront(Vec3 delta, Vec3 forward) {
        double horizontal = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
        if (horizontal < 1.0E-4) {
            return true;
        }

        return (delta.x * forward.x + delta.z * forward.z) / horizontal > 0.0;
    }

    /** 六面都被不透明方块包住 -> 不可能被看到。 */
    private static boolean isEnclosed(Level level, BlockPos pos) {
        for (Direction direction : Direction.values()) {
            if (!level.getBlockState(pos.relative(direction)).canOcclude()) {
                return false;
            }
        }

        return true;
    }

    /** 从眼睛朝方块中心步进，途中撞到会遮挡的方块即判定被挡住。 */
    private static boolean isBlockVisible(Level level, Vec3 eye, BlockPos target) {
        Vec3 delta = Vec3.atCenterOf(target).subtract(eye);
        double distance = delta.length();
        if (distance < RAY_STEP) {
            return true;
        }

        Vec3 direction = delta.scale(1.0 / distance);
        for (double travelled = RAY_STEP; travelled < distance; travelled += RAY_STEP) {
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

    /** 生物：射线在进入碰撞箱前不得穿过不透明方块。 */
    private static boolean hasLineOfSight(Level level, Vec3 eye, AABB box, double distance) {
        if (distance < RAY_STEP) {
            return true;
        }

        Vec3 direction = box.getCenter().subtract(eye).scale(1.0 / distance);
        for (double travelled = RAY_STEP; travelled < distance; travelled += RAY_STEP) {
            Vec3 point = eye.add(direction.scale(travelled));
            if (box.contains(point)) {
                return true;
            }

            if (level.getBlockState(BlockPos.containing(point)).canOcclude()) {
                return false;
            }
        }

        return true;
    }

    private static List<Map.Entry<String, Integer>> sorted(Map<String, Integer> counts) {
        List<Map.Entry<String, Integer>> list = new ArrayList<>(counts.entrySet());
        list.sort((a, b) -> {
            int byCount = Integer.compare(b.getValue(), a.getValue());
            return byCount != 0 ? byCount : a.getKey().compareTo(b.getKey());
        });
        return list;
    }

    private static void report(LocalPlayer player, Map.Entry<String, Integer> entry, ChatFormatting color) {
        String line = entry.getKey() + "x" + entry.getValue();
        player.displayClientMessage(Component.literal(line).withStyle(color), false);
        System.out.println("[VisibleSectorScan] " + line);
    }

    private static String blockName(BlockState state) {
        String descriptionId = state.getBlock().getDescriptionId();
        String chinese = chineseNames().get(descriptionId);
        return chinese != null ? chinese : state.getBlock().getName().getString();
    }

    private static String entityName(Entity entity) {
        String descriptionId = entity.getType().getDescriptionId();
        String chinese = chineseNames().get(descriptionId);
        return chinese != null ? chinese : entity.getType().getDescription().getString();
    }

    /** 读取 vanilla 的 zh_cn 语言表（只读一次并缓存），与客户端当前语言无关。 */
    private static Map<String, String> chineseNames() {
        if (chineseNames != null) {
            return chineseNames;
        }

        Map<String, String> loaded = new HashMap<>();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null) {
            Optional<Resource> resource = minecraft.getResourceManager()
                    .getResource(Identifier.fromNamespaceAndPath("minecraft", "lang/zh_cn.json"));
            if (resource.isPresent()) {
                try (InputStream stream = resource.get().open()) {
                    Map<String, String> parsed = new Gson()
                            .fromJson(new InputStreamReader(stream, StandardCharsets.UTF_8), new TypeToken<Map<String, String>>() {
                            }.getType());
                    if (parsed != null) {
                        loaded.putAll(parsed);
                    }
                } catch (Exception exception) {
                    System.out.println("[VisibleSectorScan] zh_cn 语言表加载失败，回退到当前语言: " + exception);
                }
            } else {
                System.out.println("[VisibleSectorScan] 找不到 lang/zh_cn.json，回退到当前语言");
            }
        }

        System.out.println("[VisibleSectorScan] zh_cn 词条数: " + loaded.size());
        chineseNames = loaded;
        return loaded;
    }
}
