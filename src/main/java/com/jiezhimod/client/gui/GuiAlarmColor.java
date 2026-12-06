package com.jiezhimod.client.gui;

import com.jiezhimod.block.TileAlarmColor;
import com.jiezhimod.block.TileAlarmControl;
import com.jiezhimod.network.ModNetwork;
import com.jiezhimod.network.msg.MessageAlarmColor;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.resources.I18n;
import net.minecraft.item.EnumDyeColor;
import net.minecraft.util.text.TextFormatting;

import java.io.IOException;

/**
 * 警报灯颜色控制器的配置界面（v5.8.1）。
 *
 * <h3>为什么没有「应用」按钮</h3>
 * 和灯圈 / 中继器那些界面保持一致：改一下就存（输入停 {@link #AUTOSAVE_TICKS} 刻后发包，
 * 关界面时再兜一次）。玩家明确说过"无需应用，输入即保存"。
 *
 * <h3>三套选色入口，各自的用途</h3>
 * <ul>
 *   <li>R / G / B 三个框：要精确色号时用；</li>
 *   <li><b>报警预设</b>（红橙黄绿青蓝紫白）：工控场景 99% 的用法，一下点到；</li>
 *   <li>16 个染料色块：手上有什么染料就点哪个，和"拿染料右键灯"是同一套颜色。</li>
 * </ul>
 *
 * <p>改色**不需要通电**：控制器只是记住设定色，等下一次红石通电再压到灯上。
 * 如果这台控制器此刻正通电，服务端会把已压上去的那层立刻改掉 ——
 * 所以灯灭着改、灯亮着改，看到的都是同一个结果。</p>
 */
public class GuiAlarmColor extends GuiScreen {

    private static final int W = 248;
    private static final int H = 172;
    private static final int AUTOSAVE_TICKS = 4;

    private static final int ID_CLOSE = 900;

    /** 报警常用色：红 / 橙 / 黄 / 绿 / 青 / 蓝 / 紫 / 白 */
    private static final int[] PRESET = {
            0xFF2B2B, 0xFF8A1E, 0xFFC400, 0x36D65C,
            0x30D9D9, 0x3A8BFF, 0xA855F7, 0xFFFFFF
    };

    private final TileAlarmColor tile;
    private int color;

    private GuiTextField rf;
    private GuiTextField gf;
    private GuiTextField bf;

    /** 16 个染料色块的命中框 {x, y, w, h} */
    private final int[][] swatch = new int[16][4];
    /** 8 个预设色块的命中框 */
    private final int[][] presetBox = new int[8][4];

    private int guiLeft;
    private int guiTop;
    private boolean dirty;
    private int idle;
    private int savedFlash;

    public GuiAlarmColor(TileAlarmColor tile) {
        this.tile = tile;
        this.color = tile == null ? TileAlarmColor.DEFAULT_COLOR : tile.color();
    }

    @Override
    public void initGui() {
        this.buttonList.clear();
        this.guiLeft = (this.width - W) / 2;
        this.guiTop = (this.height - H) / 2;

        int x = this.guiLeft;
        int y = this.guiTop;

        this.rf = field(x + 12, y + 30, 34);
        this.gf = field(x + 52, y + 30, 34);
        this.bf = field(x + 92, y + 30, 34);
        this.syncFields();

        // 染料色板：2 行 x 8 列
        for (int i = 0; i < 16; i++) {
            int col = i % 8;
            int row = i / 8;
            this.swatch[i][0] = x + 12 + col * 16;
            this.swatch[i][1] = y + 58 + row * 16;
            this.swatch[i][2] = 14;
            this.swatch[i][3] = 14;
        }

        // 报警预设：一行 8 个
        for (int i = 0; i < PRESET.length; i++) {
            this.presetBox[i][0] = x + 12 + i * 16;
            this.presetBox[i][1] = y + 108;
            this.presetBox[i][2] = 14;
            this.presetBox[i][3] = 14;
        }

        this.buttonList.add(new GuiButton(ID_CLOSE, x + W - 76, y + H - 26, 64, 18,
                I18n.format("gui.jiezhimod.ring.close")));
    }

    private GuiTextField field(int x, int y, int w) {
        GuiTextField f = new GuiTextField(0, this.fontRenderer, x, y, w, 16);
        f.setMaxStringLength(3);
        f.setEnableBackgroundDrawing(true);
        f.setTextColor(0xFFFFFF);
        f.setDisabledTextColour(0x777777);
        return f;
    }

    private void syncFields() {
        this.rf.setText(String.valueOf((this.color >> 16) & 0xFF));
        this.gf.setText(String.valueOf((this.color >> 8) & 0xFF));
        this.bf.setText(String.valueOf(this.color & 0xFF));
    }

    // ==================== 绘制 ====================

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        this.drawDefaultBackground();
        int x = this.guiLeft;
        int y = this.guiTop;

        // 面板
        drawRect(x - 1, y - 1, x + W + 1, y + H + 1, 0xFF2A3138);
        drawRect(x, y, x + W, y + H, 0xF012171C);
        drawRect(x, y, x + W, y + 1, 0xFF3E4A55);

        this.fontRenderer.drawString(I18n.format("gui.jiezhimod.alarm_color.title"),
                x + 10, y + 8, 0x9FE8FF);

        // ---- 颜色 ----
        this.fontRenderer.drawString(I18n.format("gui.jiezhimod.alarm.rgb"), x + 12, y + 20, 0xC8D4DE);
        this.fontRenderer.drawString("R", x + 12, y + 34, 0xFF6B6B);
        this.fontRenderer.drawString("G", x + 52, y + 34, 0x6BFF8E);
        this.fontRenderer.drawString("B", x + 92, y + 34, 0x6BB8FF);
        // 预览色块（带一圈白边，暗色也看得见边界）
        drawRect(x + 132, y + 28, x + 164, y + 46, 0xFF000000 | this.color);
        drawRect(x + 132, y + 28, x + 164, y + 29, 0x88FFFFFF);

        // 十六进制读数：玩家抄色号 / 对色时有用
        this.fontRenderer.drawString(String.format(java.util.Locale.ROOT, "#%06X", this.color),
                x + 172, y + 34, 0xC8D4DE);

        this.rf.drawTextBox();
        this.gf.drawTextBox();
        this.bf.drawTextBox();

        // ---- 染料色板 ----
        for (int i = 0; i < 16; i++) {
            int[] s = this.swatch[i];
            int c = EnumDyeColor.byDyeDamage(i).getColorValue();
            drawRect(s[0], s[1], s[0] + s[2], s[1] + s[3], 0xFF000000 | c);
            if ((c & 0xFFFFFF) == (this.color & 0xFFFFFF)) {
                outline(s);
            }
        }

        // ---- 报警预设 ----
        this.fontRenderer.drawString(I18n.format("gui.jiezhimod.alarm_color.preset"),
                x + 12, y + 96, 0xC8D4DE);
        for (int i = 0; i < PRESET.length; i++) {
            int[] s = this.presetBox[i];
            drawRect(s[0], s[1], s[0] + s[2], s[1] + s[3], 0xFF000000 | PRESET[i]);
            if ((PRESET[i] & 0xFFFFFF) == (this.color & 0xFFFFFF)) {
                outline(s);
            }
        }

        super.drawScreen(mouseX, mouseY, partialTicks);

        // ---- 底部状态 ----
        int bound = this.tile == null ? 0 : this.tile.memberCount();
        this.fontRenderer.drawString(I18n.format("gui.jiezhimod.alarm.bound") + " " + bound
                        + " / " + TileAlarmControl.MAX_MEMBERS,
                x + 12, y + 132, 0x8A97A3);
        if (this.tile != null) {
            this.fontRenderer.drawString(this.tile.isPowered()
                            ? TextFormatting.GREEN + I18n.format("gui.jiezhimod.alarm_color.on")
                            : TextFormatting.DARK_GRAY + I18n.format("gui.jiezhimod.alarm_color.off"),
                    x + 100, y + 132, 0x8A97A3);
        }

        if (this.savedFlash > 0) {
            this.fontRenderer.drawString(TextFormatting.GREEN + I18n.format("gui.jiezhimod.ring.saved"),
                    x + 12, y + 146, 0x55FF88);
        }
    }

    private static void outline(int[] s) {
        drawRect(s[0] - 1, s[1] - 1, s[0] + s[2] + 1, s[1], 0xFFFFFFFF);
        drawRect(s[0] - 1, s[1] + s[3], s[0] + s[2] + 1, s[1] + s[3] + 1, 0xFFFFFFFF);
        drawRect(s[0] - 1, s[1], s[0], s[1] + s[3], 0xFFFFFFFF);
        drawRect(s[0] + s[2], s[1], s[0] + s[2] + 1, s[1] + s[3], 0xFFFFFFFF);
    }

    // ==================== 交互 ====================

    @Override
    protected void actionPerformed(GuiButton button) throws IOException {
        if (button.id == ID_CLOSE) {
            this.mc.displayGuiScreen(null);
            return;
        }
        super.actionPerformed(button);
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int mouseButton) throws IOException {
        super.mouseClicked(mouseX, mouseY, mouseButton);
        this.rf.mouseClicked(mouseX, mouseY, mouseButton);
        this.gf.mouseClicked(mouseX, mouseY, mouseButton);
        this.bf.mouseClicked(mouseX, mouseY, mouseButton);

        for (int i = 0; i < 16; i++) {
            if (hit(this.swatch[i], mouseX, mouseY)) {
                this.pick(EnumDyeColor.byDyeDamage(i).getColorValue());
                return;
            }
        }
        for (int i = 0; i < PRESET.length; i++) {
            if (hit(this.presetBox[i], mouseX, mouseY)) {
                this.pick(PRESET[i]);
                return;
            }
        }
    }

    private static boolean hit(int[] box, int mx, int my) {
        return mx >= box[0] && mx < box[0] + box[2] && my >= box[1] && my < box[1] + box[3];
    }

    /** 点色块 = 立刻换成这个颜色，三个输入框跟着同步 */
    private void pick(int rgb) {
        this.color = rgb & 0xFFFFFF;
        this.syncFields();
        this.touch();
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) throws IOException {
        boolean typing = false;
        if (this.rf.isFocused()) {
            typing = this.rf.textboxKeyTyped(typedChar, keyCode);
        } else if (this.gf.isFocused()) {
            typing = this.gf.textboxKeyTyped(typedChar, keyCode);
        } else if (this.bf.isFocused()) {
            typing = this.bf.textboxKeyTyped(typedChar, keyCode);
        }
        if (typing) {
            this.readFields();
            this.touch();
            return;
        }
        super.keyTyped(typedChar, keyCode);
    }

    /** 从三个输入框读回颜色（非法输入保持原值，别把颜色跳成 0） */
    private void readFields() {
        int r = clampByte(parse(this.rf, (this.color >> 16) & 0xFF));
        int g = clampByte(parse(this.gf, (this.color >> 8) & 0xFF));
        int b = clampByte(parse(this.bf, this.color & 0xFF));
        this.color = (r << 16) | (g << 8) | b;
    }

    private static int parse(GuiTextField f, int fallback) {
        try {
            return Integer.parseInt(f.getText().trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int clampByte(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    // ==================== 自动保存 ====================

    private void touch() {
        this.dirty = true;
        this.idle = 0;
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
        this.rf.updateCursorCounter();
        this.gf.updateCursorCounter();
        this.bf.updateCursorCounter();
        if (this.savedFlash > 0) {
            this.savedFlash--;
        }
        if (this.dirty && ++this.idle >= AUTOSAVE_TICKS) {
            this.send();
        }
    }

    private void send() {
        this.dirty = false;
        this.idle = 0;
        if (this.tile == null) {
            return;
        }
        // 本地也套一份，免得"改了又改回来"时界面和实际不一致
        this.tile.setClientColor(this.color);
        ModNetwork.CHANNEL.sendToServer(
                new MessageAlarmColor(this.tile.getPos(), this.color, true));
        this.savedFlash = 24;
    }

    @Override
    public void onGuiClosed() {
        if (this.dirty) {
            this.send();
        }
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
