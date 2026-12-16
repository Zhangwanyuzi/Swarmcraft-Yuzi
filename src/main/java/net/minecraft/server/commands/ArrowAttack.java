package net.minecraft.server.commands;

import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * 指针攻击：虚拟持剑。
 *
 * <p>箭头用的剑是「虚拟」的——剑仍留在玩家背包、玩家照常能拿能用，
 * 但箭头每次挥砍都会从背包里那把手感最好的剑上扣 1 点耐久。
 *
 * <p>没有剑时用空手攻击（伤害 1）。
 */
public final class ArrowAttack {
    /** 剑的等级，越大越好。顺序按需求：合金 > 钻石 > 金 > 铁 > 石 > 木。 */
    private static final List<Item> SWORD_ORDER = List.of(
            Items.NETHERITE_SWORD,
            Items.DIAMOND_SWORD,
            Items.GOLDEN_SWORD,
            Items.IRON_SWORD,
            Items.STONE_SWORD,
            Items.WOODEN_SWORD);

    /** 各把剑的伤害（与原版一致：合金 8、钻石 7、金 4、铁 6、石 5、木 4）。 */
    private static final float[] SWORD_DAMAGE = {8.0F, 7.0F, 4.0F, 6.0F, 5.0F, 4.0F};

    private static final float FIST_DAMAGE = 1.0F;

    private ArrowAttack() {
    }

    /** 背包里最好的一把剑，没有就返回 EMPTY。 */
    public static ItemStack bestSword(ServerPlayer player) {
        for (Item sword : SWORD_ORDER) {
            for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
                ItemStack stack = player.getInventory().getItem(slot);
                if (!stack.isEmpty() && stack.is(sword)) {
                    return stack;
                }
            }
        }

        return ItemStack.EMPTY;
    }

    /** 最好那把剑的伤害；没剑就是空手伤害。 */
    public static float damage(ServerPlayer player) {
        ItemStack sword = bestSword(player);
        for (int i = 0; i < SWORD_ORDER.size(); i++) {
            if (!sword.isEmpty() && sword.is(SWORD_ORDER.get(i))) {
                return SWORD_DAMAGE[i];
            }
        }

        return FIST_DAMAGE;
    }

    /** 攻击间隔（tick）：有剑 1.2 秒，空手 1.0 秒。 */
    public static int intervalTicks(ServerPlayer player) {
        return bestSword(player).isEmpty() ? 6 : 13;
    }

    /**
     * 对单个目标挥一次。
     *
     * <ul>
     *   <li>有剑：横扫攻击，白色横扫光效 + 横扫音效</li>
     *   <li>空手：跳劈暴击（伤害 ×1.5），暴击粒子 + 暴击音效</li>
     * </ul>
     */
    public static void strike(ServerPlayer player, ServerLevel level, Entity target) {
        if (!(target instanceof LivingEntity living) || !living.isAlive()) {
            return;
        }

        ItemStack sword = bestSword(player);
        boolean critical = sword.isEmpty();
        float amount = critical ? FIST_DAMAGE * 1.5F : damage(player);

        DamageSource source = level.damageSources().playerAttack(player);
        living.hurt(source, amount);

        double dx = living.getX() - player.getX();
        double dz = living.getZ() - player.getZ();
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length > 1.0E-4) {
            living.knockback(0.4, -dx / length, -dz / length);
        }

        double cx = living.getX();
        double cy = living.getY() + living.getBbHeight() * 0.5;
        double cz = living.getZ();

        if (critical) {
            // 跳劈暴击：围绕目标炸开一圈暴击星
            level.sendParticles(net.minecraft.core.particles.ParticleTypes.CRIT, cx, cy, cz, 14, 0.35, 0.35, 0.35, 0.12);
            level.sendParticles(net.minecraft.core.particles.ParticleTypes.ENCHANTED_HIT, cx, cy, cz, 6, 0.25, 0.25, 0.25, 0.05);
            level.playSound(null, cx, cy, cz, net.minecraft.sounds.SoundEvents.PLAYER_ATTACK_CRIT,
                    net.minecraft.sounds.SoundSource.PLAYERS, 1.0F, 1.0F);
        } else {
            // 横扫：白色弧形光效
            level.sendParticles(net.minecraft.core.particles.ParticleTypes.SWEEP_ATTACK, cx, cy, cz, 2, 0.25, 0.15, 0.25, 0.0);
            level.playSound(null, cx, cy, cz, net.minecraft.sounds.SoundEvents.PLAYER_ATTACK_SWEEP,
                    net.minecraft.sounds.SoundSource.PLAYERS, 1.0F, 1.0F);
        }

        consumeDurability(player, level);
    }
    /** 从虚拟剑上扣 1 点耐久（剑本体留在背包里，只是变旧）。 */
    private static void consumeDurability(ServerPlayer player, ServerLevel level) {
        ItemStack sword = bestSword(player);
        if (sword.isEmpty()) {
            return;
        }

        sword.hurtAndBreak(1, level, player, item -> {
        });
    }

    /** 便于日志/调试：剑的注册名，没有剑返回 "空手"。 */
    public static String describe(ServerPlayer player) {
        ItemStack sword = bestSword(player);
        return sword.isEmpty() ? "空手" : BuiltInRegistries.ITEM.getKey(sword.getItem()).getPath();
    }

    /** 给外部遍历用（例如统计攻击次数）。 */
    public static void forEachSword(Consumer<Item> consumer) {
        SWORD_ORDER.forEach(consumer);
    }
}
