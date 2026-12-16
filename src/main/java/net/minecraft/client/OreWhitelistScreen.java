package net.minecraft.client;

import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * 「矿石白名单」二级菜单。
 *
 * <p>每种矿石有一个优先级分数：
 * <ul>
 *   <li><b>0</b> = 绝对不挖</li>
 *   <li><b>1</b> = 和泥土同级：只有盯着才挖、随机挖、挖不到也没关系</li>
 *   <li><b>2 及以上</b> = 分数越高越优先，玩家周围范围内一旦可见就主动去挖</li>
 * </ul>
 *
 * <p>分两列排布，每行「- 名称: 分数 +」，点击即时生效并写入配置。
 */
public class OreWhitelistScreen extends Screen {
    private static final Component TITLE = Component.literal("矿石白名单");
    private static final String[] ORES = ArrowSettings.defaultOres();
    private static final int ROW_H = 22;

    private final Screen parent;

    public OreWhitelistScreen(Screen parent) {
        super(TITLE);
        this.parent = parent;
    }

    @Override
    protected void init() {
        int columns = 2;
        int rows = (ORES.length + columns - 1) / columns;
        int colW = 196;
        int gap = 10;
        int totalW = colW * columns + gap;
        int left = this.width / 2 - totalW / 2;
        int top = this.height / 2 - (rows * ROW_H) / 2;

        for (int i = 0; i < ORES.length; i++) {
            String id = ORES[i];
            int col = i / rows;
            int row = i % rows;
            int x = left + col * (colW + gap);
            int y = top + row * ROW_H;

            this.addRenderableWidget(Button.builder(Component.literal("-"), b -> adjust(id, -1))
                    .bounds(x, y, 18, 18).build());
            this.addRenderableWidget(Button.builder(Component.literal("+"), b -> adjust(id, 1))
                    .bounds(x + colW - 18, y, 18, 18).build());
        }

        this.addRenderableWidget(Button.builder(Component.literal("返回"), b -> this.onClose())
                .bounds(this.width / 2 - 60, top + rows * ROW_H + 12, 120, 20).build());
    }

    private void adjust(String id, int delta) {
        int current = ArrowSettings.oreScore(id);
        if (current < 0) {
            current = 2;
        }

        int next = Math.max(0, Math.min(9, current + delta));
        ArrowSettings.oreScores.put(id, next);
        ArrowSettings.save();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);

        graphics.drawCenteredString(this.font, TITLE.copy().withStyle(ChatFormatting.GOLD), this.width / 2, 28, 0xFFFFFFFF);
        graphics.drawCenteredString(this.font,
                Component.literal("0 = 不挖　　1 = 盯着才挖　　2+ = 越高越优先"),
                this.width / 2, 44, 0xFFA0A0A0);

        int columns = 2;
        int rows = (ORES.length + columns - 1) / columns;
        int colW = 196;
        int gap = 10;
        int totalW = colW * columns + gap;
        int left = this.width / 2 - totalW / 2;
        int top = this.height / 2 - (rows * ROW_H) / 2;

        for (int i = 0; i < ORES.length; i++) {
            String id = ORES[i];
            int col = i / rows;
            int row = i % rows;
            int x = left + col * (colW + gap);
            int y = top + row * ROW_H;

            int score = ArrowSettings.oreScore(id);
            String name = displayName(id);
            Component line = Component.literal(name + "：" + score);
            int color = score <= 0 ? 0xFFFF6B6B : (score == 1 ? 0xFFFFC46B : 0xFF8CE99A);
            graphics.drawCenteredString(this.font, line, x + colW / 2, y + 5, color);
        }
    }

    private static String displayName(String id) {
        Identifier identifier = Identifier.tryParse(id);
        if (identifier == null) {
            return id;
        }

        Block block = BuiltInRegistries.BLOCK.getOptional(identifier).orElse(Blocks.AIR);
        return block.getName().getString();
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.setScreen(this.parent);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
