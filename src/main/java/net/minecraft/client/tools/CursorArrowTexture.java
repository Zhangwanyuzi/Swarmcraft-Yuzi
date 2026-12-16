package net.minecraft.client.tools;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;

/**
 * 把「光标箭头掩膜」和「物品图标」烘成同一张 96x96 贴图。
 *
 * 物品图标按 MC 物品栏那种等距立体画法（顶面 100%、左面 72%、右面 55%）从 16x16 贴图重建，
 * 所以箭头和图标是同一张位图、同一个面片，飞行时不会分离。
 */
public final class CursorArrowTexture {
    public static final int SIZE = 96;
    private static final int MASK_SCALE = 3;
    private static final int ICON_SIZE = 40;
    private static final int ICON_X = 6;
    private static final int ICON_Y = 54;
    private static final int RGB_RED = 0xF24822;
    private static final int RGB_BLACK = 0x141414;
    private static final Map<Item, Identifier> CACHE = new HashMap<>();
    private static final Map<Integer, Identifier> SOLID_CACHE = new HashMap<>();
    /** 纯色矩形贴图（合成台/熔炉 UI 的底板和格子用），按颜色缓存。 */
    private static final Map<Integer, Identifier> FLAT_CACHE = new HashMap<>();
    /** 箭头底色 + 携带物 组合缓存（工程6 绿箭头用）。 */
    private static final Map<String, Identifier> TINTED_CACHE = new HashMap<>();
    private static final Map<Item, Identifier> ICON_CACHE = new HashMap<>();

    /** 纯色矩形贴图（2×2 纯色，用于画 UI 底板/格子，不是箭头形状）。 */
    public static Identifier getFlatSolid(Minecraft minecraft, int rgb) {
        Identifier cached = FLAT_CACHE.get(rgb);
        if (cached != null) {
            return cached;
        }

        NativeImage image = new NativeImage(NativeImage.Format.RGBA, 2, 2, true);
        int argb = 0xFF000000 | rgb;
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 2; x++) {
                image.setPixel(x, y, argb);
            }
        }

        Identifier id = Identifier.fromNamespaceAndPath("mcp", "flat_" + Integer.toHexString(rgb));
        minecraft.getTextureManager().register(id, new DynamicTexture(() -> "mcp flat", image));
        FLAT_CACHE.put(rgb, id);
        return id;
    }

    private static final Map<String, Identifier> EXTERNAL_CACHE = new HashMap<>();
    private static final Map<String, Float> EXTERNAL_ASPECT = new HashMap<>();

    /** 从磁盘 PNG 加载一张 UI 图片为贴图（按路径缓存），返回 null 表示加载失败。 */
    public static Identifier loadExternal(Minecraft minecraft, String path) {
        Identifier cached = EXTERNAL_CACHE.get(path);
        if (cached != null) {
            return cached;
        }

        try (InputStream in = openUiStream(path)) {
            NativeImage image = NativeImage.read(in);
            EXTERNAL_ASPECT.put(path, image.getWidth() / (float)image.getHeight());
            Identifier id = Identifier.fromNamespaceAndPath("mcp", "ui_" + EXTERNAL_CACHE.size());
            minecraft.getTextureManager().register(id, new DynamicTexture(() -> "mcp ui", image));
            EXTERNAL_CACHE.put(path, id);
            return id;
        } catch (Exception e) {
            System.out.println("[UI] 加载失败 " + path + ": " + e);
            return null;
        }
    }

    /** 外部 UI 图片的宽高比（宽/高）。 */
    public static float externalAspect(String path) {
        return EXTERNAL_ASPECT.getOrDefault(path, 1.0F);
    }

    /** 优先从模组 jar 里的 assets/mcp-ui/<文件名> 读取，其次退回磁盘路径。 */
    private static InputStream openUiStream(String path) throws java.io.IOException {
        String file = path.substring(path.lastIndexOf('/') + 1);
        InputStream in = CursorArrowTexture.class.getResourceAsStream("/assets/mcp-ui/" + file);
        return in != null ? in : new FileInputStream(path);
    }

    private CursorArrowTexture() {
    }

    /** 纯色箭头贴图（工程5 的漫游光标用），按颜色缓存。 */
    public static Identifier getSolid(Minecraft minecraft, String[] mask, int maskSize, int rgb) {
        Identifier cached = SOLID_CACHE.get(rgb);
        if (cached != null) {
            return cached;
        }

        Identifier id = Identifier.fromNamespaceAndPath("mcp", "cursor_solid_" + Integer.toHexString(rgb));
        NativeImage image = new NativeImage(NativeImage.Format.RGBA, SIZE, SIZE, true);
        for (int y = 0; y < maskSize; y++) {
            String row = mask[y];
            for (int x = 0; x < maskSize; x++) {
                char c = row.charAt(x);
                int argb = c == 'R' ? (0xFF000000 | rgb) : c == 'B' ? (0xFF000000 | RGB_BLACK) : 0;
                if (argb == 0) {
                    continue;
                }

                for (int dy = 0; dy < MASK_SCALE; dy++) {
                    for (int dx = 0; dx < MASK_SCALE; dx++) {
                        image.setPixel(x * MASK_SCALE + dx, y * MASK_SCALE + dy, argb);
                    }
                }
            }
        }

        minecraft.getTextureManager().register(id, new DynamicTexture(() -> "mcp cursor solid", image));
        SOLID_CACHE.put(rgb, id);
        return id;
    }
    /** 取（必要时生成）某个物品对应的合成贴图。item 传 AIR 表示不带物品。 */
    public static Identifier get(Minecraft minecraft, String[] mask, int maskSize, Item item) {
        Identifier cached = CACHE.get(item);
        if (cached != null) {
            return cached;
        }

        Identifier id = Identifier.fromNamespaceAndPath("mcp", "cursor_arrow_" + CACHE.size());
        NativeImage image = build(minecraft, mask, maskSize, item);
        minecraft.getTextureManager().register(id, new DynamicTexture(() -> "mcp cursor arrow", image));
        CACHE.put(item, id);
        return id;
    }

    /** 指定箭头底色的"带物品图标"贴图（工程6 的绿色箭头用）。 */
    public static Identifier getTinted(Minecraft minecraft, String[] mask, int maskSize, Item item, int arrowRgb) {
        String key = arrowRgb + "|" + net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
        Identifier cached = TINTED_CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        Identifier id = Identifier.fromNamespaceAndPath("mcp", "cursor_tinted_" + TINTED_CACHE.size());
        NativeImage image = build(minecraft, mask, maskSize, item, arrowRgb);
        minecraft.getTextureManager().register(id, new DynamicTexture(() -> "mcp cursor tinted", image));
        TINTED_CACHE.put(key, id);
        return id;
    }

    /** 只画物品图标（合成台/熔炉 UI 的格子里用），40×40，按物品缓存。直接平铺 16×16 贴图，不做等距立体。 */
    public static Identifier getItemIcon(Minecraft minecraft, Item item) {
        Identifier cached = ICON_CACHE.get(item);
        if (cached != null) {
            return cached;
        }

        NativeImage image = new NativeImage(NativeImage.Format.RGBA, ICON_SIZE, ICON_SIZE, true);
        int[] texture = readItemTexture(minecraft, item);
        if (texture != null) {
            double scale = ICON_SIZE / 16.0;
            for (int y = 0; y < ICON_SIZE; y++) {
                for (int x = 0; x < ICON_SIZE; x++) {
                    int srcX = (int)(x / scale);
                    int srcY = (int)(y / scale);
                    image.setPixel(x, y, texture[srcY * 16 + srcX]);
                }
            }
        }

        Identifier id = Identifier.fromNamespaceAndPath("mcp", "item_icon_" + ICON_CACHE.size());
        minecraft.getTextureManager().register(id, new DynamicTexture(() -> "mcp item icon", image));
        ICON_CACHE.put(item, id);
        return id;
    }
    private static NativeImage build(Minecraft minecraft, String[] mask, int maskSize, Item item) {
        return build(minecraft, mask, maskSize, item, RGB_RED);
    }

    private static NativeImage build(Minecraft minecraft, String[] mask, int maskSize, Item item, int arrowRgb) {
        NativeImage image = new NativeImage(NativeImage.Format.RGBA, SIZE, SIZE, true); // calloc：未写到的像素必须是透明的
        for (int y = 0; y < maskSize; y++) {
            String row = mask[y];
            for (int x = 0; x < maskSize; x++) {
                char c = row.charAt(x);
                int argb = c == 'R' ? (0xFF000000 | arrowRgb) : c == 'B' ? (0xFF000000 | RGB_BLACK) : 0;

                for (int dy = 0; dy < MASK_SCALE; dy++) {
                    for (int dx = 0; dx < MASK_SCALE; dx++) {
                        image.setPixel(x * MASK_SCALE + dx, y * MASK_SCALE + dy, argb);
                    }
                }
            }
        }

        if (item != Items.AIR) {
            drawItemIcon(minecraft, item, image);
        }

        return image;
    }

    private static void drawItemIcon(Minecraft minecraft, Item item, NativeImage target) {
        int[] texture = readItemTexture(minecraft, item);
        if (texture == null) {
            return;
        }

        int[] icon = renderIsoCube(texture);
        // 先画一圈黑描边，再画本体
        for (int y = 0; y < ICON_SIZE; y++) {
            for (int x = 0; x < ICON_SIZE; x++) {
                if (icon[y * ICON_SIZE + x] == 0) {
                    continue;
                }

                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int tx = ICON_X + x + dx;
                        int ty = ICON_Y + y + dy;
                        if (tx >= 0 && ty >= 0 && tx < SIZE && ty < SIZE) {
                            int existing = target.getPixel(tx, ty);
                            if ((existing >>> 24) == 0) {
                                target.setPixel(tx, ty, 0xFF000000 | RGB_BLACK);
                            }
                        }
                    }
                }
            }
        }

        for (int y = 0; y < ICON_SIZE; y++) {
            for (int x = 0; x < ICON_SIZE; x++) {
                int argb = icon[y * ICON_SIZE + x];
                int tx = ICON_X + x;
                int ty = ICON_Y + y;
                if (argb != 0 && tx >= 0 && ty >= 0 && tx < SIZE && ty < SIZE) {
                    target.setPixel(tx, ty, argb);
                }
            }
        }
    }

    /** 按物品栏的等距画法，把 16x16 贴图重建成 40x40 的立方体图标。 */
    private static int[] renderIsoCube(int[] texture) {
        int[] out = new int[ICON_SIZE * ICON_SIZE];
        double scale = ICON_SIZE / 16.0;
        double[][][] faces = {
                {{8, 0}, {16, 4}, {8, 8}, {0, 4}},
                {{0, 4}, {8, 8}, {8, 16}, {0, 12}},
                {{16, 4}, {8, 8}, {8, 16}, {16, 12}}
        };
        double[] shades = {1.0, 0.72, 0.55};

        for (int oy = 0; oy < ICON_SIZE; oy++) {
            for (int ox = 0; ox < ICON_SIZE; ox++) {
                double px = (ox + 0.5) / scale;
                double py = (oy + 0.5) / scale;

                for (int f = 0; f < faces.length; f++) {
                    double[][] quad = faces[f];
                    if (!inQuad(px, py, quad)) {
                        continue;
                    }

                    double[] uv = uvInQuad(px, py, quad);
                    if (uv == null) {
                        continue;
                    }

                    int tx = (int)Math.min(15, Math.max(0, uv[0] * 16.0));
                    int ty = (int)Math.min(15, Math.max(0, uv[1] * 16.0));
                    int argb = texture[ty * 16 + tx];
                    int alpha = (argb >>> 24) & 0xFF;
                    if (alpha == 0) {
                        break;
                    }

                    double shade = shades[f];
                    int r = (int)(((argb >> 16) & 0xFF) * shade);
                    int g = (int)(((argb >> 8) & 0xFF) * shade);
                    int b = (int)((argb & 0xFF) * shade);
                    out[oy * ICON_SIZE + ox] = (alpha << 24) | (r << 16) | (g << 8) | b;
                    break;
                }
            }
        }

        return out;
    }

    private static boolean inQuad(double px, double py, double[][] quad) {
        int sign = 0;
        for (int i = 0; i < 4; i++) {
            double x1 = quad[i][0];
            double y1 = quad[i][1];
            double x2 = quad[(i + 1) % 4][0];
            double y2 = quad[(i + 1) % 4][1];
            double cross = (x2 - x1) * (py - y1) - (y2 - y1) * (px - x1);
            if (cross != 0.0) {
                if (sign == 0) {
                    sign = cross > 0.0 ? 1 : -1;
                } else if ((cross > 0.0) != (sign > 0)) {
                    return false;
                }
            }
        }

        return true;
    }

    private static double @Nullable [] uvInQuad(double px, double py, double[][] quad) {
        double x0 = quad[0][0];
        double y0 = quad[0][1];
        double ax = quad[1][0] - x0;
        double ay = quad[1][1] - y0;
        double bx = quad[3][0] - x0;
        double by = quad[3][1] - y0;
        double dx = px - x0;
        double dy = py - y0;
        double det = ax * by - ay * bx;
        if (Math.abs(det) < 1.0E-9) {
            return null;
        }

        return new double[]{(dx * by - dy * bx) / det, (ax * dy - ay * dx) / det};
    }

    /** 读取物品的 16x16 基础贴图（取它模型用的粒子图标对应的那张 PNG）。 */
    private static int @Nullable [] readItemTexture(Minecraft minecraft, Item item) {
        try {
            ItemStack stack = new ItemStack(item);
            ItemStackRenderState state = new ItemStackRenderState();
            minecraft.getItemModelResolver()
                    .updateForTopItem(state, stack, net.minecraft.world.item.ItemDisplayContext.GUI, minecraft.level, minecraft.player, 0);
            if (state.isEmpty()) {
                return null;
            }

            TextureAtlasSprite sprite = state.pickParticleIcon(RandomSource.create(0L));
            if (sprite == null) {
                return null;
            }

            Identifier textureId = sprite.contents().name().withPath(path -> "textures/" + path + ".png");
            Optional<Resource> resource = minecraft.getResourceManager().getResource(textureId);
            if (resource.isEmpty()) {
                return null;
            }

            int[] pixels = new int[256];
            try (InputStream stream = resource.get().open()) {
                NativeImage image = NativeImage.read(stream);
                int width = image.getWidth();
                int height = image.getHeight();
                for (int y = 0; y < 16; y++) {
                    for (int x = 0; x < 16; x++) {
                        pixels[y * 16 + x] = image.getPixel(x * width / 16, y * height / 16);
                    }
                }

                image.close();
            }

            return pixels;
        } catch (Throwable throwable) {
            System.out.println("[CursorArrow] 读取物品贴图失败(" + BuiltInRegistries.ITEM.getKey(item) + "): " + throwable);
            return null;
        }
    }
}
