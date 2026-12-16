package net.minecraft.client;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * 从「自由」切到「协助生存」时的确认弹窗。
 */
public final class SurvivalConfirmScreen extends Screen {
    private static final Component TITLE = Component.literal("启用「协助生存」");
    private static final Component WARNING = Component.literal(
                    "这个「协助生存」功能是快速获取基础物资的，建议前期用用就行了，勿随意滥用。")
            .append(Component.literal("启用时请将背包的重要物资转移到其他地方")
                    .withStyle(ChatFormatting.RED, ChatFormatting.BOLD))
            .append(Component.literal("否则会直接销毁！不用您亲自动手，只需自由走动，采集到足够的资源记得关闭。"));

    private final Screen parent;

    public SurvivalConfirmScreen(Screen parent) {
        super(TITLE);
        this.parent = parent;
    }

    @Override
    protected void init() {
        int y = this.height - 46;
        this.addRenderableWidget(Button.builder(Component.literal("确认切换"), b -> {
            ArrowSettings.swarmMode = 1;
            ArrowSettings.devProgress = 0;
            ArrowSettings.save();
            if (this.minecraft != null) {
                this.minecraft.setScreen(new SwarmConsoleScreen());
            }
        }).bounds(this.width / 2 - 110, y, 100, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("取消切换"), b -> {
            if (this.minecraft != null) {
                this.minecraft.setScreen(this.parent);
            }
        }).bounds(this.width / 2 + 10, y, 100, 20).build());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // 注意：Screen.renderWithTooltipAndSubtitles 已经调用过一次 renderBackground，
        // 这里再调会触发 "Can only blur once per frame" 崩溃，所以只画文字。
        graphics.drawCenteredString(this.font, TITLE, this.width / 2, 40, 0xFFFFD166);

        int y = 72;
        for (FormattedCharSequence line : this.font.split(WARNING, Math.max(220, this.width - 80))) {
            graphics.drawCenteredString(this.font, line, this.width / 2, y, 0xFFFFFFFF);
            y += 12;
        }

        super.render(graphics, mouseX, mouseY, partialTick);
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
