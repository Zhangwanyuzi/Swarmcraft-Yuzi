package net.minecraft.client;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * 「蜂群创造控制台」：按 U 打开。
 *
 * <p>严格两列网格：<b>所有按钮和滑动条宽度完全一样</b>，每行两个。
 * 控件较多时可以用<b>鼠标滚轮</b>上下滚动。
 */
public class SwarmConsoleScreen extends Screen {
    private static final Component TITLE = Component.literal("蜂群创造控制台");
    private static final int COL_W = 150;
    private static final int GAP = 12;
    private static final int ROW_H = 24;
    private static final int WIDGET_H = 20;
    private static final int CONTENT_TOP = 76;

    private final List<AbstractWidget> content = new ArrayList<>();
    private final List<Integer> baseY = new ArrayList<>();
    private int layoutRow;
    private int layoutCol;
    private int scrollOffset;
    private Button doneButton;

    private Button modEnabledButton;
    private Button miningButton;
    private Button dropsButton;
    private Button targetButton;
    private Button minerModeButton;
    private Button oreWhitelistButton;
    private Button blacklistButton;
    private Button bridgeButton;
    private GreenCountSlider greenCountSlider;
    private Button swarmModeButton;
    private RadiusSlider radiusSlider;
    private AttackSlider attackSlider;
    private MinerCountSlider minerCountSlider;
    private AttackCountSlider attackCountSlider;
    private Button trailEnabledButton;

    public SwarmConsoleScreen() {
        super(TITLE);
    }

    @Override
    protected void init() {
        this.content.clear();
        this.baseY.clear();
        this.layoutRow = 0;
        this.layoutCol = 0;
        this.scrollOffset = 0;

        int leftX = this.width / 2 - COL_W - GAP / 2;
        int rightX = this.width / 2 + GAP / 2;

        // 最上面：蜂群创造 MOD 总开关（通栏）
        this.modEnabledButton = put(0,
                Button.builder(modEnabledLabel(), b -> {
                    ArrowSettings.modEnabled = !ArrowSettings.modEnabled;
                    ArrowSettings.save();
                    this.refreshLabels();
                }).bounds(leftX, CONTENT_TOP, COL_W * 2 + GAP, WIDGET_H).build());
        this.breakRow();

        this.miningButton = put(1,
                Button.builder(miningLabel(), b -> {
                    ArrowSettings.survivalMining = !ArrowSettings.survivalMining;
                    ArrowSettings.save();
                    ArrowSettings.syncToServer(this.minecraft == null ? null : this.minecraft.player);
                    this.refreshLabels();
                }).bounds(leftX, CONTENT_TOP, COL_W, WIDGET_H).build());

        this.dropsButton = put(1,
                Button.builder(dropsLabel(), b -> {
                    ArrowSettings.dropItems = !ArrowSettings.dropItems;
                    ArrowSettings.save();
                    ArrowSettings.syncToServer(this.minecraft == null ? null : this.minecraft.player);
                    this.refreshLabels();
                }).bounds(rightX, CONTENT_TOP, COL_W, WIDGET_H).build());

        this.targetButton = put(2,
                Button.builder(targetLabel(), b -> {
                    ArrowSettings.targetMode = (ArrowSettings.targetMode + 1) % 3;
                    ArrowSettings.save();
                    this.refreshLabels();
                }).bounds(leftX, CONTENT_TOP, COL_W, WIDGET_H).build());

        this.minerModeButton = put(5,
                Button.builder(minerModeLabel(), b -> {
                    ArrowSettings.minerMode = (ArrowSettings.minerMode + 1) % 3;
                    ArrowSettings.save();
                    this.refreshLabels();
                }).bounds(rightX, CONTENT_TOP, COL_W, WIDGET_H).build());

        this.oreWhitelistButton = put(6,
                Button.builder(Component.literal("矿石白名单"), b -> {
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(new OreWhitelistScreen(this));
                    }
                }).bounds(rightX, CONTENT_TOP, COL_W, WIDGET_H).build());
        this.oreWhitelistButton.active = !ArrowSettings.isSurvival();

        this.blacklistButton = put(7,
                Button.builder(Component.literal("禁止挖掘黑名单"), b -> {
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(new MinerBlacklistScreen(this));
                    }
                }).bounds(leftX, CONTENT_TOP, COL_W, WIDGET_H).build());
        this.blacklistButton.active = !ArrowSettings.isSurvival();

        this.radiusSlider = put(8, new RadiusSlider(leftX, CONTENT_TOP, COL_W, WIDGET_H));
        this.attackSlider = put(9, new AttackSlider(rightX, CONTENT_TOP, COL_W, WIDGET_H));
        this.minerCountSlider = put(10, new MinerCountSlider(leftX, CONTENT_TOP, COL_W, WIDGET_H));
        this.attackCountSlider = put(11, new AttackCountSlider(rightX, CONTENT_TOP, COL_W, WIDGET_H));

        this.bridgeButton = put(12,
                Button.builder(bridgeLabel(), b -> {
                    ArrowSettings.autoBridge = !ArrowSettings.autoBridge;
                    ArrowSettings.save();
                    this.refreshLabels();
                }).bounds(leftX, CONTENT_TOP, COL_W, WIDGET_H).build());

        this.greenCountSlider = put(13, new GreenCountSlider(rightX, CONTENT_TOP, COL_W, WIDGET_H));

        this.swarmModeButton = put(14,
                Button.builder(swarmModeLabel(), b -> {
                    if (ArrowSettings.isSurvival()) {
                        // 协助生存 → 自由：直接切
                        ArrowSettings.swarmMode = 0;
                        ArrowSettings.save();
                        this.refreshLabels();
                    } else if (this.minecraft != null) {
                        // 自由 → 协助生存：先弹确认（确认时会把发育进度归零）
                        this.minecraft.setScreen(new SurvivalConfirmScreen(this));
                    }
                }).bounds(leftX, CONTENT_TOP, COL_W, WIDGET_H).build());

        // ---- 拖尾：只保留开关，参数已定死在 TrailSettings ----
        this.trailEnabledButton = put(20,
                Button.builder(trailEnabledLabel(), b -> {
                    ArrowSettings.trailEnabled = !ArrowSettings.trailEnabled;
                    ArrowSettings.save();
                    this.refreshLabels();
                }).bounds(leftX, CONTENT_TOP, COL_W, WIDGET_H).build());

        this.doneButton = Button.builder(Component.literal("完成"), b -> this.onClose())
                .bounds(this.width / 2 - COL_W / 2, this.height - 32, COL_W, WIDGET_H).build();


        this.applyScroll();
    }

    /** index 为两列网格里的位置：偶数在左列，奇数在右列。 */
    private <T extends AbstractWidget> T put(int index, T widget) {
        this.addRenderableWidget(widget);
        this.content.add(widget);
        // 按插入顺序排两列；满宽控件用 breakRow() 把游标推到下一行
        this.baseY.add(CONTENT_TOP + this.layoutRow * ROW_H);
        this.layoutCol++;
        if (this.layoutCol >= 2) {
            this.layoutCol = 0;
            this.layoutRow++;
        }
        return widget;
    }

    /** 占满整行的控件之后调用：把布局游标推到下一行开头。 */
    private void breakRow() {
        this.layoutCol = 0;
        this.layoutRow++;
    }

    private int contentHeight() {
        return ((this.content.size() + 1) / 2) * ROW_H;
    }

    private int maxScroll() {
        return Math.max(0, this.contentHeight() - (this.height - CONTENT_TOP - 48));
    }

    private void applyScroll() {
        this.scrollOffset = Math.max(0, Math.min(this.maxScroll(), this.scrollOffset));
        for (int i = 0; i < this.content.size(); i++) {
            this.content.get(i).setY(this.baseY.get(i) - this.scrollOffset);
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        this.scrollOffset -= (int)Math.round(scrollY * ROW_H);
        this.applyScroll();
        return true;
    }

    private void refreshLabels() {
        this.modEnabledButton.setMessage(modEnabledLabel());
        this.miningButton.setMessage(miningLabel());
        this.dropsButton.setMessage(dropsLabel());
        this.targetButton.setMessage(targetLabel());
        this.minerModeButton.setMessage(minerModeLabel());
        this.radiusSlider.updateMessage();
        this.attackSlider.updateMessage();
        this.minerCountSlider.updateMessage();
        this.attackCountSlider.updateMessage();
        this.bridgeButton.setMessage(bridgeLabel());
        this.greenCountSlider.updateMessage();
        this.swarmModeButton.setMessage(swarmModeLabel());
        // 协助生存模式下，白名单/黑名单暂时没用 → 置灰不可点
        this.oreWhitelistButton.active = !ArrowSettings.isSurvival();
        this.blacklistButton.active = !ArrowSettings.isSurvival();
        this.trailEnabledButton.setMessage(trailEnabledLabel());
    }

    private static Component modEnabledLabel() {
        return Component.literal("蜂群创造 MOD：" + (ArrowSettings.modEnabled ? "§a开启" : "§c关闭"));
    }

    private static Component miningLabel() {
        return Component.literal("挖掘：" + (ArrowSettings.survivalMining ? "生存式" : "创造式"));
    }

    private static Component dropsLabel() {
        return Component.literal("破坏掉落：" + (ArrowSettings.dropItems ? "开" : "关"));
    }

    private static Component bridgeLabel() {
        return Component.literal("铺路+垫脚：" + (ArrowSettings.autoBridge ? "启用" : "禁用"));
    }

    private static Component swarmModeLabel() {
        return Component.literal("蜂群模式：" + (ArrowSettings.isSurvival() ? "协助生存" : "自由"));
    }

    private static Component targetLabel() {
        String name = switch (ArrowSettings.targetMode) {
            case 0 -> "全部生物";
            case 1 -> "NPC（除玩家）";
            default -> "敌对生物";
        };
        return Component.literal("攻击目标：" + name);
    }

    private static Component minerModeLabel() {
        String name = switch (ArrowSettings.minerMode) {
            case 0 -> "关闭";
            case 2 -> "暴力开启";
            default -> "开启";
        };
        return Component.literal("蜂群破坏：" + name);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // 只有这一块滚动：标题下方 → 底栏上方，用裁剪区隔离
        graphics.enableScissor(0, CONTENT_TOP - 10, this.width, this.height - 46);
        for (AbstractWidget widget : this.content) {
            widget.render(graphics, mouseX, mouseY, partialTick);
        }
        graphics.disableScissor();

        graphics.drawCenteredString(this.font, TITLE.copy().withStyle(ChatFormatting.GOLD), this.width / 2, 30, 0xFFFFFFFF);
        graphics.drawCenteredString(this.font, Component.literal("滚轮上下滑动　　U 关闭"), this.width / 2, 48, 0xFFA0A0A0);
        this.doneButton.render(graphics, mouseX, mouseY, partialTick);

        if (this.maxScroll() > 0) {
            String hint = this.scrollOffset <= 0
                    ? "▼ 下面还有内容，滚轮向下"
                    : (this.scrollOffset >= this.maxScroll() ? "▲ 已经到底" : "▲▼ 继续滚动");
            graphics.drawCenteredString(this.font, Component.literal(hint), this.width / 2, this.height - 58, 0xFF808080);
        }

        // 作者署名（左下角）
        graphics.drawString(this.font, Component.literal("作者：bilibili 章丸鱼子QQQQ"), 8, this.height - 14, 0xFF8A94A3);
    }

    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        if (this.doneButton != null && this.doneButton.isMouseOver(event.x(), event.y())) {
            return this.doneButton.mouseClicked(event, doubleClick);
        }

        if (event.y() < CONTENT_TOP - 10 || event.y() > this.height - 46) {
            return false;
        }

        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /** 0~100 的绿色收集箭头数量。 */
    private static class GreenCountSlider extends AbstractSliderButton {
        GreenCountSlider(int x, int y, int width, int height) {
            super(x, y, width, height, Component.empty(), ArrowSettings.greenCount / 100.0);
            this.setTooltip(Tooltip.create(Component.literal("绿色箭头：收集掉落物，0 表示不生成")));
            this.updateMessage();
        }

        @Override
        protected void updateMessage() {
            int count = ArrowSettings.greenCount;
            this.setMessage(Component.literal("绿箭头数量：" + (count <= 0 ? "关闭" : count + " 个")));
        }

        @Override
        protected void applyValue() {
            ArrowSettings.greenCount = Math.max(0, Math.min(100, (int)Math.round(this.value * 100.0)));
            ArrowSettings.save();
        }
    }

    /** 0~50 的攻击蜂群数量。 */
    private static class AttackCountSlider extends AbstractSliderButton {
        AttackCountSlider(int x, int y, int width, int height) {
            super(x, y, width, height, Component.empty(),
                    ArrowSettings.attackCount / (double)ArrowSettings.maxMinerCount());
            this.setTooltip(Tooltip.create(Component.literal("红色攻击箭头数量：0 表示不生成")));
            this.updateMessage();
        }

        @Override
        protected void updateMessage() {
            this.setMessage(Component.literal("红箭头数量：" + (ArrowSettings.attackCount <= 0 ? "关闭" : ArrowSettings.attackCount + " 个")));
        }

        @Override
        protected void applyValue() {
            ArrowSettings.attackCount = Math.max(0, Math.min(ArrowSettings.maxMinerCount(),
                    (int)Math.round(this.value * ArrowSettings.maxMinerCount())));
            ArrowSettings.save();
        }
    }
    /** 0~50 的蓝箭头数量。 */
    private static class MinerCountSlider extends AbstractSliderButton {
        MinerCountSlider(int x, int y, int width, int height) {
            super(x, y, width, height, Component.empty(),
                    ArrowSettings.minerCount / (double)ArrowSettings.maxMinerCount());
            this.setTooltip(Tooltip.create(Component.literal("蓝色挖掘箭头数量：0 表示不生成")));
            this.updateMessage();
        }

        @Override
        protected void updateMessage() {
            this.setMessage(Component.literal("蓝箭头数量：" + (ArrowSettings.minerCount <= 0 ? "关闭" : ArrowSettings.minerCount + " 个")));
        }

        @Override
        protected void applyValue() {
            ArrowSettings.minerCount = Math.max(0, Math.min(ArrowSettings.maxMinerCount(),
                    (int)Math.round(this.value * ArrowSettings.maxMinerCount())));
            ArrowSettings.save();
        }
    }

    /** 0~50 的防御半径。 */
    private static class AttackSlider extends AbstractSliderButton {
        AttackSlider(int x, int y, int width, int height) {
            super(x, y, width, height, Component.empty(),
                    ArrowSettings.defenseRadius / (double)ArrowSettings.maxDefenseRadius());
            this.setTooltip(Tooltip.create(Component.literal("防御半径：0 为关闭，最大 50 格")));
            this.updateMessage();
        }

        @Override
        protected void updateMessage() {
            this.setMessage(Component.literal("防御半径：" + (ArrowSettings.defenseRadius <= 0 ? "关闭" : ArrowSettings.defenseRadius + " 格")));
        }

        @Override
        protected void applyValue() {
            ArrowSettings.defenseRadius = ArrowSettings.clampDefenseRadius((int)Math.round(this.value * ArrowSettings.maxDefenseRadius()));
            ArrowSettings.save();
        }
    }

    /** 0~120 的拾取半径。 */
    private static class RadiusSlider extends AbstractSliderButton {
        RadiusSlider(int x, int y, int width, int height) {
            super(x, y, width, height, Component.empty(),
                    ArrowSettings.pickRadius / (double)ArrowSettings.maxPickRadius());
            this.setTooltip(Tooltip.create(Component.literal("拾取半径：0 为关闭，最大 120 格")));
            this.updateMessage();
        }

        @Override
        protected void updateMessage() {
            this.setMessage(Component.literal("拾取半径：" + (ArrowSettings.pickRadius <= 0 ? "关闭" : ArrowSettings.pickRadius + " 格")));
        }

        @Override
        protected void applyValue() {
            ArrowSettings.pickRadius = ArrowSettings.clampRadius((int)Math.round(this.value * ArrowSettings.maxPickRadius()));
            ArrowSettings.save();
        }
    }

    // ------------------------------------------------------------------
    // 拖尾开关（参数已定死在 TrailSettings）
    // ------------------------------------------------------------------

    private static Component trailEnabledLabel() {
        return Component.literal("拖尾：" + (ArrowSettings.trailEnabled ? "开" : "关"));
    }
}
