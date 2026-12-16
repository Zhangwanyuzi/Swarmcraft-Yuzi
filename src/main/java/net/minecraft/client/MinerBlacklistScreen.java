package net.minecraft.client;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * 「禁止挖掘的黑名单」二级菜单。
 *
 * <p>名单里的方块，除了开启「蜂群破坏：暴力开启」之外，蓝箭头永远不去挖。
 *
 * <p>界面：4 列小按钮，从左往右、从上往下排；点一下选中，底部「删除选中」移除。
 * 列表用裁剪区隔开，滚动时不会盖住标题和底部按钮。
 */
public class MinerBlacklistScreen extends Screen {
    private static final Component TITLE = Component.literal("禁止挖掘的黑名单");
    private static final int COLS = 4;
    private static final int BTN_W = 92;
    private static final int BTN_H = 20;
    private static final int GAP_X = 6;
    private static final int ROW_H = 22;
    private static final int GRID_TOP = 72;
    private static final int TOTAL_W = COLS * BTN_W + (COLS - 1) * GAP_X;

    private final Screen parent;
    private final List<String> items = new ArrayList<>();
    private final List<AbstractWidget> tiles = new ArrayList<>();
    private final List<Integer> baseY = new ArrayList<>();

    private String selectedId;
    private int scrollOffset;
    private Button importButton;
    private Button deleteButton;
    private Button backButton;

    public MinerBlacklistScreen(Screen parent) {
        super(TITLE);
        this.parent = parent;
    }

    @Override
    protected void init() {
        this.refreshItems();
        this.rebuildTiles();

        int barY = this.height - 30;
        int third = (TOTAL_W - 2 * GAP_X) / 3;
        int left = this.width / 2 - TOTAL_W / 2;

        this.importButton = Button.builder(Component.literal("导入物品栏"), b -> this.importInventory())
                .bounds(left, barY, third, BTN_H).build();
        this.deleteButton = Button.builder(Component.literal("删除选中"), b -> this.deleteSelected())
                .bounds(left + third + GAP_X, barY, third, BTN_H).build();
        this.backButton = Button.builder(Component.literal("返回"), b -> this.onClose())
                .bounds(left + (third + GAP_X) * 2, barY, third, BTN_H).build();
    }

    private void refreshItems() {
        this.items.clear();
        this.items.addAll(ArrowSettings.blacklist);
        this.items.sort(String::compareTo);
        if (this.selectedId != null && !this.items.contains(this.selectedId)) {
            this.selectedId = null;
        }
    }

    private void rebuildTiles() {
        for (AbstractWidget tile : this.tiles) {
            this.removeWidget(tile);
        }

        this.tiles.clear();
        this.baseY.clear();

        int left = this.width / 2 - TOTAL_W / 2;
        for (int i = 0; i < this.items.size(); i++) {
            String id = this.items.get(i);
            int col = i % COLS;
            int row = i / COLS;
            int x = left + col * (BTN_W + GAP_X);
            int y = GRID_TOP + row * ROW_H;

            Button tile = Button.builder(tileLabel(id), b -> {
                this.selectedId = id;
                this.refreshTileLabels();
            }).bounds(x, y, BTN_W, BTN_H).build();

            this.addRenderableWidget(tile);
            this.tiles.add(tile);
            this.baseY.add(y);
        }

        this.applyScroll();
        this.refreshTileLabels();
    }

    private Component tileLabel(String id) {
        boolean selectedRow = id.equals(this.selectedId);
        String name = shortName(id);
        return Component.literal(selectedRow ? "▶ " + name : name)
                .withStyle(selectedRow ? ChatFormatting.YELLOW : ChatFormatting.WHITE);
    }

    private void refreshTileLabels() {
        for (int i = 0; i < this.tiles.size(); i++) {
            ((Button)this.tiles.get(i)).setMessage(tileLabel(this.items.get(i)));
        }
    }

    private void importInventory() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null) {
            return;
        }

        boolean changed = false;
        var inventory = minecraft.player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem blockItem)) {
                continue;
            }

            String id = BuiltInRegistries.BLOCK.getKey(blockItem.getBlock()).toString();
            if (ArrowSettings.blacklist.add(id)) {
                changed = true;
            }
        }

        if (changed) {
            ArrowSettings.save();
            this.refreshItems();
            this.rebuildTiles();
        }
    }

    private void deleteSelected() {
        if (this.selectedId == null) {
            return;
        }

        ArrowSettings.blacklist.remove(this.selectedId);
        ArrowSettings.save();
        this.selectedId = null;
        this.refreshItems();
        this.rebuildTiles();
    }

    private int rows() {
        return (this.items.size() + COLS - 1) / COLS;
    }

    private int maxScroll() {
        return Math.max(0, GRID_TOP + this.rows() * ROW_H - (this.height - 44));
    }

    private void applyScroll() {
        this.scrollOffset = Math.max(0, Math.min(this.maxScroll(), this.scrollOffset));
        for (int i = 0; i < this.tiles.size(); i++) {
            this.tiles.get(i).setY(this.baseY.get(i) - this.scrollOffset);
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        this.scrollOffset -= (int)Math.round(scrollY * ROW_H);
        this.applyScroll();
        return true;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        for (Button button : new Button[]{this.importButton, this.deleteButton, this.backButton}) {
            if (button != null && button.isMouseOver(event.x(), event.y())) {
                return button.mouseClicked(event, doubleClick);
            }
        }

        // 静态区域内不响应网格
        if (event.y() < GRID_TOP - 8 || event.y() > this.height - 40) {
            return false;
        }

        return super.mouseClicked(event, doubleClick);
    }

    /** 只显示中文名；过长时截断，避免小按钮溢出。 */
    private static String shortName(String id) {
        Identifier identifier = Identifier.tryParse(id);
        if (identifier == null) {
            return id;
        }

        Block block = BuiltInRegistries.BLOCK.getOptional(identifier).orElse(Blocks.AIR);
        String name = block.getName().getString();
        return name.length() > 6 ? name.substring(0, 6) : name;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {


        // 只有网格是滚动的，用裁剪区把它和标题/底栏隔开
        graphics.enableScissor(0, GRID_TOP - 8, this.width, this.height - 40);
        for (AbstractWidget tile : this.tiles) {
            tile.render(graphics, mouseX, mouseY, partialTick);
        }
        graphics.disableScissor();

        graphics.drawCenteredString(this.font, TITLE.copy().withStyle(ChatFormatting.GOLD), this.width / 2, 28, 0xFFFFFFFF);
        graphics.drawCenteredString(this.font,
                Component.literal("点击选中　滚轮滚动　暴力模式时本名单失效　共 " + this.items.size() + " 项"),
                this.width / 2, 46, 0xFFA0A0A0);

        if (this.items.isEmpty()) {
            graphics.drawCenteredString(this.font, Component.literal("名单为空，点「导入物品栏」可快速添加"),
                    this.width / 2, GRID_TOP + 10, 0xFF808080);
        }

        String selected = this.selectedId == null ? "未选中" : "已选：" + shortName(this.selectedId);
        graphics.drawString(this.font, Component.literal(selected).withStyle(ChatFormatting.GRAY),
                this.width / 2 - TOTAL_W / 2, this.height - 44, 0xFFA0A0A0);

        if (this.maxScroll() > 0) {
            String hint = this.scrollOffset <= 0
                    ? "▼ 下面还有"
                    : (this.scrollOffset >= this.maxScroll() ? "▲ 已经到底" : "▲▼ 继续滚动");
            graphics.drawCenteredString(this.font, Component.literal(hint), this.width / 2, this.height - 56, 0xFF808080);
        }

        this.importButton.render(graphics, mouseX, mouseY, partialTick);
        this.deleteButton.render(graphics, mouseX, mouseY, partialTick);
        this.backButton.render(graphics, mouseX, mouseY, partialTick);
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
