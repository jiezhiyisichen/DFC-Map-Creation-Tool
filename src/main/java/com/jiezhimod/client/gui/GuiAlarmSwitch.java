package com.jiezhimod.client.gui;

import com.jiezhimod.block.ContainerAlarmSwitch;
import com.jiezhimod.block.TileAlarmControl;
import com.jiezhimod.block.TileAlarmSwitch;
import com.jiezhimod.client.util.GuiDraw;
import com.jiezhimod.network.ModNetwork;
import com.jiezhimod.network.msg.MessageAlarmSwitch;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.resources.I18n;
import net.minecraft.util.text.TextFormatting;

import java.io.IOException;

/**
 * 警报灯开关控制器的界面（v5.8.5）：只调**转速**。
 *
 * <h3>为什么现在需要一个界面</h3>
 * 5.8.1 的开关控制器"只管亮灭、不管转速"，于是通电后灯用的是什么转速完全看上一手
 * —— 从没被颜色控制器碰过的灯就"亮着不转"，玩家会以为灯坏了。
 * 现在转速归开关控制器管，就得有个地方设它。
 *
 * <h3>为什么只有 6 个档位而不是输入框</h3>
 * 转速是"看起来多急"的观感量，没有精确值的需求；6 档（0 / 10 / 30 / 60 / 90 / 120 rpm）
 * 一眼就能挑，和颜色控制器里那排预设色是同一个思路。
 *
 * <p>状态一律读方块实体的客户端镜像（服务端广播回来的），点按钮才发包 ——
 * 服务端拒绝时界面不会显示假选中。</p>
 */
public class GuiAlarmSwitch extends GuiContainer {

    private static final int W = 200;
    private static final int H = 172;
    private static final int BTN_W = 56;
    private static final int BTN_H = 18;
    private static final int ID_RPM_BASE = 0;
    private static final int ID_CLOSE = 50;
    /** 自定义转速：输入框 + 应用（预设不够用时用，比如 40 / 45 这种） */
    private static final int ID_RPM_APPLY = 51;

    private final TileAlarmSwitch tile;
    /** 自定义转速输入框（0~120，留空 = 不发送） */
    private net.minecraft.client.gui.GuiTextField rpmField;

    public GuiAlarmSwitch(TileAlarmSwitch tile) {
        super(new ContainerAlarmSwitch(
                net.minecraft.client.Minecraft.getMinecraft().player.inventory, tile));
        this.tile = tile;
        this.xSize = W;
        this.ySize = H;
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    @Override
    public void initGui() {
        super.initGui();
        int px = this.guiLeft;
        int py = this.guiTop;
        int[] choices = TileAlarmSwitch.RPM_CHOICES;
        for (int i = 0; i < choices.length; i++) {
            int col = i % 3;
            int row = i / 3;
            this.buttonList.add(new GuiButton(ID_RPM_BASE + i,
                    px + 12 + col * (BTN_W + 6), py + 56 + row * 20, BTN_W, BTN_H, ""));
        }
        // 自定义转速：预设只有 6 档，玩家会有"我就要 40"这种需求
        this.rpmField = new net.minecraft.client.gui.GuiTextField(0, this.fontRenderer,
                px + 78, py + 116, 44, 16);
        this.rpmField.setMaxStringLength(3);
        this.rpmField.setEnableBackgroundDrawing(true);
        this.rpmField.setTextColor(0xFFFFFF);
        this.rpmField.setDisabledTextColour(0x777777);
        this.buttonList.add(new GuiButton(ID_RPM_APPLY, px + 128, py + 114, 60, 18,
                I18n.format("gui.jiezhimod.alarm_switch.apply")));
        this.buttonList.add(new GuiButton(ID_CLOSE, px + W / 2 - 32, py + 148, 64, BTN_H,
                I18n.format("gui.jiezhimod.debug.close")));
        refreshButtons();
    }

    private void refreshButtons() {
        int cur = this.tile == null ? -1 : this.tile.rpm();
        int[] choices = TileAlarmSwitch.RPM_CHOICES;
        for (int i = 0; i < choices.length; i++) {
            GuiButton b = findButton(ID_RPM_BASE + i);
            if (b != null) {
                b.displayString = (choices[i] == cur ? "▶ " : "· ") + choices[i] + " rpm";
            }
        }
    }

    private GuiButton findButton(int id) {
        for (Object o : this.buttonList) {
            GuiButton b = (GuiButton) o;
            if (b.id == id) {
                return b;
            }
        }
        return null;
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
        filterDigits(this.rpmField);
        refreshButtons();
    }

    /** 只收数字：粘贴进来的 "40 rpm" 就地剔成 "40" */
    private static void filterDigits(net.minecraft.client.gui.GuiTextField f) {
        if (f == null) {
            return;
        }
        String t = f.getText();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < t.length() && sb.length() < 3; i++) {
            char c = t.charAt(i);
            if (c >= '0' && c <= '9') {
                sb.append(c);
            }
        }
        if (!sb.toString().equals(t)) {
            f.setText(sb.toString());
        }
    }

    @Override
    protected void actionPerformed(GuiButton button) throws IOException {
        if (button.id == ID_CLOSE) {
            this.mc.displayGuiScreen(null);
            return;
        }
        if (button.id == ID_RPM_APPLY) {
            int v;
            try {
                v = Integer.parseInt(this.rpmField.getText().trim());
            } catch (RuntimeException e) {
                return;   // 空 / 非数字：什么都不做，别把转速清零
            }
            ModNetwork.CHANNEL.sendToServer(new MessageAlarmSwitch(this.tile.getPos(), v));
            return;
        }
        int idx = button.id - ID_RPM_BASE;
        if (idx >= 0 && idx < TileAlarmSwitch.RPM_CHOICES.length) {
            // 不本地改：等服务端回包，服务端 clamp 之后界面才是真值
            ModNetwork.CHANNEL.sendToServer(
                    new MessageAlarmSwitch(this.tile.getPos(), TileAlarmSwitch.RPM_CHOICES[idx]));
            return;
        }
        super.actionPerformed(button);
    }

    @Override
    protected void drawGuiContainerBackgroundLayer(float partialTicks, int mouseX, int mouseY) {
        int px = this.guiLeft;
        int py = this.guiTop;
        GuiDraw.drawRoundedRect(px, py, W, H, 8.0F, 0xFF0B0B10);

        String title = I18n.format("gui.jiezhimod.alarm_switch.title");
        this.fontRenderer.drawString(title,
                px + (W - this.fontRenderer.getStringWidth(title)) / 2, py + 8, 0xFFFFFFFF);

        int bound = this.tile == null ? 0 : this.tile.memberCount();
        String state = this.tile != null && this.tile.isPowered()
                ? TextFormatting.GREEN + I18n.format("gui.jiezhimod.alarm_switch.on")
                : TextFormatting.GRAY + I18n.format("gui.jiezhimod.alarm_switch.off");
        this.fontRenderer.drawString(state + TextFormatting.GRAY + "  ·  "
                        + I18n.format("gui.jiezhimod.alarm.bound") + " " + bound
                        + " / " + TileAlarmControl.MAX_MEMBERS,
                px + 12, py + 26, 0x9AA7B4);

        this.fontRenderer.drawString(I18n.format("gui.jiezhimod.alarm_switch.rpm"),
                px + 12, py + 44, 0xFF8FA0B0);

        String hint = I18n.format("gui.jiezhimod.alarm_switch.hint");
        this.fontRenderer.drawString(this.fontRenderer.trimStringToWidth(hint, W - 24),
                px + 12, py + 102, 0xFF57697A);

        // 自定义转速行
        this.fontRenderer.drawString(I18n.format("gui.jiezhimod.alarm_switch.custom"),
                px + 12, py + 120, 0xFF8FA0B0);
        this.fontRenderer.drawString("rpm", px + 78 + 46, py + 120, 0xFF57697A);
        // 输入框不能在这里画（会被后面的 super.drawScreen 盖掉），见 drawScreen
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int mouseButton) throws IOException {
        super.mouseClicked(mouseX, mouseY, mouseButton);
        if (this.rpmField != null) {
            this.rpmField.mouseClicked(mouseX, mouseY, mouseButton);
        }
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) throws IOException {
        if (this.rpmField != null && this.rpmField.textboxKeyTyped(typedChar, keyCode)) {
            return;
        }
        super.keyTyped(typedChar, keyCode);
    }

    /** 输入框必须在 super.drawScreen 之后单独画一次（背景层画完就被盖过去了） */
    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        super.drawScreen(mouseX, mouseY, partialTicks);
        if (this.rpmField != null) {
            this.rpmField.drawTextBox();
        }
    }

    @Override
    protected void drawGuiContainerForegroundLayer(int mouseX, int mouseY) {
        // 全部画在背景层（绝对坐标）
    }
}
