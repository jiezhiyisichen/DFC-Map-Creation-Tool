package com.jiezhimod.client.gui;

import com.jiezhimod.block.TileDetonatorTerminal;
import com.jiezhimod.network.ModNetwork;
import com.jiezhimod.network.msg.MessageDetonatorTerminal;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;
import net.minecraft.util.text.TextFormatting;

import java.io.IOException;
import java.util.Locale;

/**
 * 引爆终端界面（v5.9.0）：左边看命，右边输码。
 *
 * <h3>版式为什么是左右分栏</h3>
 * 这台设备只有两个任务 ——「确认现在能不能爆」和「证明你有权爆」。所以左栏全给状态
 * （倒计时 / 充能 / 起爆按钮），右栏全给密码盘，中间一道竖直分隔线。玩家冲进来时
 * 眼睛先落在左边那个巨大的红色按钮上，输密码时手只在右半边动，视线不乱跳。
 *
 * <h3>v5.9.3 版面重排（修复元素重叠）</h3>
 * 旧版密码输入条 (y+38..54) 与键盘第一排 (从 y+44 开始) 直接叠在一起，
 * "密码至少 N 位" 的提示又压在起爆按钮/底部提示上。现在所有元素按行号排开：
 * <pre>
 *   顶栏 y+8 ｜ 分隔线 y+20
 *   右栏：标题 y+30 → 输入条 y+40..56 → 键盘 y+64..172 → 操作提示 y+178
 *   左栏：状态 y+30/42 → 充能 y+60 → 距起爆 y+78/90 → 起爆按钮 y+118..148 → 提示 y+154
 *   底部消息 y+H-14（H=204）
 * </pre>
 * 每块之间至少留 6px，长密码显示条会自动从左侧截断（前加省略号），不会溢出框外。
 *
 * <h3>红 / 琥珀 / 青三色的含义</h3>
 * <ul>
 *   <li><b>红</b> = 现在就能起爆 / 正在倒计时；</li>
 *   <li><b>琥珀</b> = 还没准备好（充能不足、未接入、待命）；</li>
 *   <li><b>青</b> = 中性信息 / 可操作项（键盘、解锁提示）。</li>
 * </ul>
 */
public class GuiDetonatorTerminal extends GuiScreen {

    public static final int W = 280;
    public static final int H = 204;

    /** 版面关键行（公开常量：离线自测按这些数字断言"互不重叠"） */
    public static final int TITLE_Y = 8;
    public static final int LINE_Y = 20;
    public static final int RIGHT_LABEL_Y = 30;
    public static final int INPUT_Y = 40;
    public static final int INPUT_H = 16;
    public static final int KEYPAD_TOP = 64;
    public static final int KEY_W = 36;
    public static final int KEY_H = 24;
    public static final int KEY_STEP_X = 40;
    public static final int KEY_STEP_Y = 28;
    public static final int RIGHT_HINT_Y = 178;
    public static final int BUTTON_Y = 118;
    public static final int BUTTON_W = 104;
    public static final int BUTTON_H = 30;
    public static final int LEFT_HINT_Y = 154;
    public static final int FOOTER_Y = H - 14;
    public static final int RIGHT_X = 140;

    private static final int BG = 0xF0080E14;
    private static final int PANEL = 0xFF0E1A24;
    private static final int LINE = 0xFF1E3B50;
    private static final int CYAN = 0xFF63C8E8;
    private static final int TXT = 0xFFDCE8F0;
    private static final int DIM = 0xFF6A7C8A;
    private static final int RED = 0xFFFF3A3A;
    private static final int AMBER = 0xFFFFB04A;
    private static final int GREEN = 0xFF49C46B;

    private static final String[] KEYS = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "C", "0", "OK"};

    private final TileDetonatorTerminal tile;
    private final int[][] keyBox = new int[KEYS.length][4];

    private String input = "";
    private String message = "";
    private int messageColor = DIM;
    private long messageAt;

    private boolean powered = true;
    private boolean codeSet;
    private boolean authorized;
    private boolean linked;
    private boolean armed;
    private boolean coreDetonating;
    private int chargePct;
    private int fuseSec = -1;

    private int guiLeft;
    private int guiTop;
    private int pollTimer;

    public GuiDetonatorTerminal(TileDetonatorTerminal tile) {
        this.tile = tile;
    }

    @Override
    public void initGui() {
        this.guiLeft = (this.width - W) / 2;
        this.guiTop = (this.height - H) / 2;
        int kx = this.guiLeft + RIGHT_X;
        int ky = this.guiTop + KEYPAD_TOP;
        for (int i = 0; i < KEYS.length; i++) {
            int col = i % 3;
            int row = i / 3;
            this.keyBox[i][0] = kx + col * KEY_STEP_X;
            this.keyBox[i][1] = ky + row * KEY_STEP_Y;
            this.keyBox[i][2] = KEY_W;
            this.keyBox[i][3] = KEY_H;
        }
        this.send(MessageDetonatorTerminal.REQUEST, "");
        this.pollTimer = 0;
    }

    private void send(byte action, String digits) {
        if (this.tile == null) {
            return;
        }
        ModNetwork.CHANNEL.sendToServer(
                new MessageDetonatorTerminal(action, this.tile.getPos(), digits));
    }

    /** 服务端回来的权威状态 */
    public void applyState(MessageDetonatorTerminal m) {
        this.powered = m.powered();
        this.codeSet = m.codeSet();
        this.authorized = m.authorized();
        this.linked = m.linked();
        this.armed = m.armed();
        this.coreDetonating = m.coreDetonating();
        this.chargePct = m.chargePct();
        this.fuseSec = m.fuseSec();
        if (this.authorized) {
            this.input = "";
        }
    }

    private void note(String text, int color) {
        this.message = text;
        this.messageColor = color;
        this.messageAt = System.currentTimeMillis();
    }

    // ==================== 交互 ====================

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int mouseButton) throws IOException {
        super.mouseClicked(mouseX, mouseY, mouseButton);
        if (mouseButton != 0) {
            return;
        }
        // 起爆 / 中止
        int bx = this.guiLeft + 12;
        int by = this.guiTop + BUTTON_Y;
        if (inside(mouseX, mouseY, bx, by, BUTTON_W, BUTTON_H)) {
            if (this.armed) {
                this.send(MessageDetonatorTerminal.DISARM, "");
            } else {
                this.send(MessageDetonatorTerminal.ARM, "");
            }
            return;
        }
        // 密码盘
        for (int i = 0; i < KEYS.length; i++) {
            int[] b = this.keyBox[i];
            if (!inside(mouseX, mouseY, b[0], b[1], b[2], b[3])) {
                continue;
            }
            String key = KEYS[i];
            if ("C".equals(key)) {
                this.input = "";
            } else if ("OK".equals(key)) {
                // 密码位数与引爆器一致：不限位数，非空即可提交
                if (this.input.length() < TileDetonatorTerminal.CODE_MIN) {
                    this.note(I18n.format("gui.jiezhimod.detonator.short"), AMBER);
                    return;
                }
                this.send(this.codeSet ? MessageDetonatorTerminal.AUTH
                        : MessageDetonatorTerminal.SET_CODE, this.input);
            } else {
                this.input += key;
            }
            return;
        }
    }

    private static boolean inside(int mx, int my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
        if (++this.pollTimer >= 10) {
            this.pollTimer = 0;
            this.send(MessageDetonatorTerminal.REQUEST, "");
        }
    }

    // ==================== 绘制 ====================

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        this.drawDefaultBackground();
        int x = this.guiLeft;
        int y = this.guiTop;
        drawRect(x, y, x + W, y + H, BG);
        // 外框 + 上装饰线 + 中间竖向分隔线（与两栏文字都留 6px 以上）
        drawRect(x, y, x + W, y + 1, CYAN);
        drawRect(x, y + H - 1, x + W, y + H, LINE);
        drawRect(x + 130, y + 26, x + 131, y + H - 28, LINE);

        // 顶栏
        this.fontRenderer.drawStringWithShadow("// JDFTS 引爆终端 //", x + 10, y + TITLE_Y, TXT);
        String tag = statusTag();
        int tw = this.fontRenderer.getStringWidth(tag);
        this.fontRenderer.drawStringWithShadow(tag, x + W - 10 - tw, y + TITLE_Y, statusColor());
        drawRect(x + 8, y + LINE_Y, x + W - 8, y + LINE_Y + 1, LINE);

        this.drawLeft(x, y, mouseX, mouseY);
        this.drawRight(x, y, mouseX, mouseY);

        // 底部消息（单独一行，位于左右两栏提示之下）
        if (!this.message.isEmpty() && System.currentTimeMillis() - this.messageAt < 4000L) {
            this.fontRenderer.drawString(this.message, x + 12, y + FOOTER_Y, this.messageColor);
        } else {
            this.fontRenderer.drawString(I18n.format("gui.jiezhimod.detonator.close"), x + 12,
                    y + FOOTER_Y, DIM);
        }
        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    private String statusTag() {
        if (!this.powered) {
            return I18n.format("gui.jiezhimod.detonator.off");
        }
        if (this.coreDetonating) {
            return "DETONATION";
        }
        if (this.armed) {
            return "ARMED";
        }
        return this.linked ? "STANDBY" : "NO LINK";
    }

    private int statusColor() {
        if (!this.powered) {
            return DIM;
        }
        if (this.coreDetonating || this.armed) {
            return RED;
        }
        return this.linked ? GREEN : AMBER;
    }

    private void drawLeft(int x, int y, int mouseX, int mouseY) {
        int lx = x + 12;
        this.fontRenderer.drawString(I18n.format("gui.jiezhimod.detonator.state"), lx, y + 30, DIM);
        String state;
        if (!this.powered) {
            state = TextFormatting.GRAY + I18n.format("gui.jiezhimod.detonator.off");
        } else if (this.coreDetonating) {
            state = TextFormatting.RED + I18n.format("gui.jiezhimod.detonator.counting");
        } else if (this.armed) {
            state = TextFormatting.RED + I18n.format("gui.jiezhimod.detonator.armed");
        } else if (!this.linked) {
            state = TextFormatting.GOLD + I18n.format("gui.jiezhimod.detonator.nolink");
        } else {
            state = TextFormatting.GREEN + I18n.format("gui.jiezhimod.detonator.standby");
        }
        this.fontRenderer.drawString(state, lx, y + 42, TXT);

        // 充能条
        this.fontRenderer.drawString(I18n.format("gui.jiezhimod.detonator.charge"), lx, y + 60, DIM);
        drawRect(lx + 34, y + 60, lx + 34 + 56, y + 67, PANEL);
        int fill = (int) (56 * (this.chargePct / 100.0D));
        int cc = this.chargePct >= 100 ? GREEN : (this.chargePct >= 50 ? AMBER : RED);
        if (fill > 0) {
            drawRect(lx + 34, y + 60, lx + 34 + fill, y + 67, cc);
        }
        drawRect(lx + 34, y + 60, lx + 90, y + 61, LINE);
        this.fontRenderer.drawString(this.chargePct + "%", lx + 94, y + 60, cc);

        // 倒计时
        this.fontRenderer.drawString(I18n.format("gui.jiezhimod.detonator.fuse"), lx, y + 78, DIM);
        boolean counting = this.coreDetonating && this.fuseSec >= 0;
        String clock = counting
                ? String.format(Locale.ROOT, "%02d:%02d", this.fuseSec / 60, this.fuseSec % 60)
                : "--:--";
        int clockColor = counting
                ? (((System.currentTimeMillis() / 260L) & 1L) == 0L ? 0xFFFFFFFF : RED)
                : 0xFF35505E;
        this.fontRenderer.drawString(clock, lx, y + 90, clockColor);

        // 起爆按钮
        int bx = lx;
        int by = y + BUTTON_Y;
        boolean hot = this.armed || (this.authorized && this.linked && !this.coreDetonating);
        int base = this.armed ? 0xFFFFB04A : (hot ? 0xFFC81E1E : 0xFF2A2024);
        boolean hover = inside(mouseX, mouseY, bx, by, BUTTON_W, BUTTON_H);
        drawRect(bx, by, bx + BUTTON_W, by + BUTTON_H, hover ? brighten(base) : base);
        drawRect(bx, by, bx + BUTTON_W, by + 1, this.armed ? AMBER : (hot ? 0xFFFF6A6A : LINE));
        drawRect(bx, by + BUTTON_H - 1, bx + BUTTON_W, by + BUTTON_H, 0xFF000000);
        String label = this.armed
                ? I18n.format("gui.jiezhimod.detonator.abort")
                : I18n.format("gui.jiezhimod.detonator.fire");
        int lw = this.fontRenderer.getStringWidth(label);
        this.fontRenderer.drawStringWithShadow(label, bx + (BUTTON_W - lw) / 2, by + 11,
                hot || this.armed ? 0xFFFFFFFF : 0xFF6A7C8A);

        if (!this.authorized) {
            this.fontRenderer.drawString(I18n.format("gui.jiezhimod.detonator.needcode"),
                    lx, y + LEFT_HINT_Y, 0xFF8A5A3A);
        } else if (this.chargePct < 100) {
            this.fontRenderer.drawString(I18n.format("gui.jiezhimod.detonator.lowcharge"),
                    lx, y + LEFT_HINT_Y, AMBER);
        }
    }

    private void drawRight(int x, int y, int mouseX, int mouseY) {
        int rx = x + RIGHT_X;
        this.fontRenderer.drawString(I18n.format("gui.jiezhimod.detonator.code"), rx, y + RIGHT_LABEL_Y, DIM);

        // 密码显示条（在标题之下、键盘之上，互不重叠）
        int fieldX0 = rx - 2;
        int fieldX1 = x + W - 10;
        int fieldTop = y + INPUT_Y;
        int fieldBottom = fieldTop + INPUT_H;
        drawRect(fieldX0, fieldTop, fieldX1, fieldBottom, PANEL);
        drawRect(fieldX0, fieldTop, fieldX1, fieldTop + 1, LINE);

        String shown;
        int color;
        if (!this.codeSet) {
            shown = this.input.isEmpty() ? "- - - -" : this.maskToFit(this.input, fieldX1 - rx - 4);
            color = AMBER;
        } else if (this.authorized) {
            shown = I18n.format("gui.jiezhimod.detonator.authorized");
            color = GREEN;
        } else {
            shown = this.input.isEmpty() ? "- - - -" : this.maskToFit(this.input, fieldX1 - rx - 4);
            color = CYAN;
        }
        this.fontRenderer.drawString(shown, rx, fieldTop + 4, color);

        for (int i = 0; i < KEYS.length; i++) {
            int[] b = this.keyBox[i];
            boolean hover = inside(mouseX, mouseY, b[0], b[1], b[2], b[3]);
            String key = KEYS[i];
            boolean ok = "OK".equals(key);
            int fill = hover ? 0xFF1D3646 : 0xFF101E28;
            if (ok) {
                fill = hover ? 0xFF1B4A5A : 0xFF12323F;
            }
            drawRect(b[0], b[1], b[0] + b[2], b[1] + b[3], fill);
            drawRect(b[0], b[1], b[0] + b[2], b[1] + 1, ok ? CYAN : LINE);
            String label = ok ? (this.codeSet ? I18n.format("gui.jiezhimod.detonator.auth")
                    : I18n.format("gui.jiezhimod.detonator.set")) : key;
            int lw = this.fontRenderer.getStringWidth(label);
            int fg = ok ? CYAN : (hover ? 0xFFFFFFFF : TXT);
            this.fontRenderer.drawString(label, b[0] + (b[2] - lw) / 2,
                    b[1] + (b[3] - 8) / 2, fg);
        }

        String hint = this.codeSet && !this.authorized
                ? I18n.format("gui.jiezhimod.detonator.hint.auth")
                : I18n.format("gui.jiezhimod.detonator.hint.set");
        if (!this.authorized) {
            this.fontRenderer.drawString(hint, rx, y + RIGHT_HINT_Y, 0xFF5A7182);
        }
    }

    /** 掩码显示：长密码自动从左侧截断并加省略号，保证不超出输入框 */
    private String maskToFit(String s, int maxPx) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            sb.append(i == 0 ? "" : " ").append('*');
        }
        String out = sb.toString();
        if (this.fontRenderer.getStringWidth(out) <= maxPx) {
            return out;
        }
        // 先丢掉最左边一位，再不断从左边继续丢，直到 "… + 剩余掩码" 放得下
        out = out.length() > 2 ? out.substring(2) : "*";
        while (out.length() > 1 && this.fontRenderer.getStringWidth("\u2026" + out) > maxPx) {
            out = out.substring(2);
        }
        return "\u2026" + out;
    }

    private static int brighten(int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = Math.min(255, ((argb >> 16) & 0xFF) + 30);
        int g = Math.min(255, ((argb >> 8) & 0xFF) + 30);
        int b = Math.min(255, (argb & 0xFF) + 30);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
