package net.minecraft.world.item.crafting;

import java.util.List;

/**
 * 访问包内可见的配方数据（蜂群协助生存模式合成用）。
 *
 * <p>{@link ShapelessRecipe} 的 ingredients 字段是包内可见的，
 * 放在同一个包里就能直接读，不用反射。
 */
public final class CraftingAccess {
    private CraftingAccess() {
    }

    /** 无序配方的材料列表（每个元素对应一个格子，允许重复）。 */
    public static List<Ingredient> shapelessIngredients(ShapelessRecipe recipe) {
        return recipe.ingredients;
    }

    /** 有序配方的 3×3 布局（空位为 Optional.empty()）。 */
    public static List<java.util.Optional<Ingredient>> shapedGrid(ShapedRecipe recipe) {
        return recipe.getIngredients();
    }

    /** 冶炼（熔炉/高炉/烟熏炉）配方的成品。 */
    public static net.minecraft.world.item.ItemStack smeltResult(AbstractCookingRecipe recipe) {
        return recipe.result();
    }
}
