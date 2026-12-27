package com.jiezhimod.client.render;

import com.jiezhimod.client.dfc.ScreenFonts;
import com.jiezhimod.dfc.OverlayBanner;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Locale;

/**
 * 引爆终端方屏的动态画布（v5.9.2）。
 *
 * <p>旧版终端屏幕是一张 16×16 静态贴图（后来 256×256），读数永远不变 ——
 * "液晶显示器不应该画面静止，所有数据均变动"。现在改成和 4×3 显示器同样的
 * 「AWT 画布 → GL 纹理」动态屏：</p>
 * <ul>
 *   <li>逻辑分辨率 256×256、SS=2 → <b>512×512</b> 纹理（比旧静态贴图翻倍）；</li>
 *   <li>开机先滚一段 **Linux 风格启动日志**（内核时间戳、systemd 的 [  OK  ]），
 *       然后才切进终端主界面；</li>
 *   <li>主界面所有读数都来自实时状态：倒计时（0.1s 精度，本地插值）、引信条、
 *       充能值（xx.xx / 5.00 TSPK）、密码状态、链接状态、运行时长、闪烁指示灯 ——
 *       没有任何写死的假数据。</li>
 * </ul>
 *
 * <p>上传仍然走自管缓冲直传（不碰 DynamicTexture.updateDynamicTexture 的全局共享缓冲，
 * 坑见 ScreenCanvas.uploadIfDirty 的说明）。</p>
 */
@SideOnly(Side.CLIENT)
public final class TerminalCanvas {

    /** 逻辑边长 */
    public static final int L = 256;
    /** 超采样倍数：逻辑 256 → 纹理 512 */
    private static final int SS = 2;
    public static final int TEX_W = L * SS;
    public static final int TEX_H = L * SS;

    // ==================== 开机命令行（Linux 风格） ====================
    public static final long BOOT_LINE_MS = 50L;
    public static final long BOOT_TAIL_MS = 280L;
    public static final String[] BOOT_LOG = {
            "[    0.000000] Linux version 5.10.0-jdfts #1 PREEMPT",
            "[    0.004120] Command line: root=/dev/dfc0 ro quiet",
            "[    0.012880] BIOS-provided physical RAM map:",
            "[    0.021304] Memory: 32768K/65536K available",
            "[    0.034550] Mounting proc on /proc ... done",
            "[    0.041220] Mounting sysfs on /sys ... done",
            "[    0.053910] devtmpfs: initialized",
            "[    0.068004] Disabling lock debugging due to taint",
            "[    0.084220] Serial: 16550A ttyS0 at I/O 0x3f8",
            "[    0.097640] dfc-link: probing DFCLINK bus ...",
            "[  OK  ] Started udev Kernel Device Manager.",
            "[  OK  ] Reached target Local File Systems.",
            "[    0.148900] loading /user/lib/main.exe ..... OK",
            "[    0.162300] loading /user/lib/terminal.dll . OK",
            "[    0.177800] loading /user/lib/dfclink.sys .. OK",
            "[    0.193400] loading /user/lib/crypto.mod ... OK",
            "[  OK  ] Started Detonator Telemetry Service.",
            "[  OK  ] Started Detonator Auth Service.",
            "[    0.233100] starting compositor ......... OK",
            "[    0.246500] handing over to graphical target",
            "[  OK  ] Reached target Graphical Interface.",
            "[  OK  ] Started JDFTS Detonation Terminal.",
    };

    public static long bootTotalMs() {
        return BOOT_LOG.length * BOOT_LINE_MS + BOOT_TAIL_MS;
    }

    // ==================== 配色 ====================
    private static final int C_BG = 0xFF050B12;
    private static final int C_GRID = 0xFF0A1826;
    private static final int C_GRID2 = 0xFF102A3E;
    private static final int C_LINE = 0xFF1C3B52;
    private static final int C_TXT = 0xFF9FC4DA;
    private static final int C_DIM = 0xFF4E7D9A;
    private static final int C_FAINT = 0xFF2E4A5E;
    private static final int C_GREEN = 0xFF56C7A0;
    private static final int C_CYAN = 0xFF5CE1FF;
    private static final int C_RED = 0xFFFF4D4D;
    private static final int C_AMBER = 0xFFFFB340;
    private static final int C_WHITE = 0xFFE8F4FB;

    private final BufferedImage image;
    private final int[] pixels;
    private final boolean directPixels;
    private final Graphics2D g;

    private DynamicTexture texture;
    private int texId;
    private ByteBuffer uploadBuf;
    private IntBuffer uploadIntBuf;
    private ResourceLocation location = new ResourceLocation("jiezhimod", "detterm_default");
    private boolean pixelDirty = true;
    private long lastUploadMs;

    /** 上次画的关键帧：key 相同且状态指纹相同就整帧跳过 AWT 重绘 */
    private long lastKey = Long.MIN_VALUE;
    private long lastFp = Long.MIN_VALUE;

    public TerminalCanvas() {
        this.image = new BufferedImage(TEX_W, TEX_H, BufferedImage.TYPE_INT_ARGB);
        int[] direct = null;
        DataBuffer db = this.image.getRaster().getDataBuffer();
        if (db instanceof DataBufferInt) {
            int[] arr = ((DataBufferInt) db).getData();
            if (arr != null && arr.length >= TEX_W * TEX_H) {
                direct = arr;
            }
        }
        this.directPixels = direct != null;
        this.pixels = direct != null ? direct : new int[TEX_W * TEX_H];
        this.g = this.image.createGraphics();
        this.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        this.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON);
        this.g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL,
                RenderingHints.VALUE_STROKE_PURE);
        this.g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS,
                RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
        this.g.setRenderingHint(RenderingHints.KEY_RENDERING,
                RenderingHints.VALUE_RENDER_SPEED);
    }

    // ==================== 渲染入口 ====================

    /**
     * 画一帧（内部按关键帧节流）。由 TESR 每帧调用。
     *
     * @param bootElapsed 开机后经过的毫秒（Long.MAX_VALUE = 直接显示主界面）
     * @param nowMs       当前挂钟（用于闪烁 / 动画相位）
     */
    public void render(long bootElapsed, boolean powered, boolean linked, boolean codeSet,
                       boolean armed, boolean pulserOn, boolean coreDet, long charge,
                       double fuseSeconds, long nowMs) {
        boolean booting = powered && bootElapsed < bootTotalMs();
        long key;
        if (!powered) {
            key = -1L;
        } else if (booting) {
            int lines = (int) Math.min(BOOT_LOG.length, bootElapsed / BOOT_LINE_MS + 1L);
            long blink = (bootElapsed / 260L) & 1L;
            key = 100000L + lines * 10L + blink;
        } else {
            // 主界面 10Hz：倒计时显示到 0.1s，所有读数都跟着这个节拍走
            key = 200000L + (nowMs / 100L);
        }
        long fp = (powered ? 1L : 0L)
                | (linked ? 2L : 0L)
                | (codeSet ? 4L : 0L)
                | (armed ? 8L : 0L)
                | (coreDet ? 16L : 0L)
                | (pulserOn ? 32L : 0L)
                | (charge << 6);
        if (key == this.lastKey && fp == this.lastFp && !this.pixelDirty) {
            return;
        }
        this.lastKey = key;
        this.lastFp = fp;

        this.g.setTransform(AffineTransform.getScaleInstance(SS, SS));
        if (!powered) {
            this.g.setColor(new Color(0, 0, 0, 255));
            this.g.fillRect(0, 0, L, L);
        } else if (booting) {
            drawBoot(bootElapsed);
        } else {
            drawUi(linked, codeSet, armed, pulserOn, coreDet, charge, fuseSeconds,
                    bootElapsed == Long.MAX_VALUE ? 0L : bootElapsed, nowMs);
        }
        this.g.setTransform(new AffineTransform());
        snapshotPixels();
        this.pixelDirty = true;
    }

    /** 主界面是否已经从开机日志切进来了（给自测 / 日志用） */
    public static boolean inMainUi(long bootElapsed) {
        return bootElapsed >= bootTotalMs();
    }

    // ==================== 开机日志 ====================

    private void drawBoot(long elapsed) {
        this.g.setColor(new Color(C_BG, true));
        this.g.fillRect(0, 0, L, L);
        int lines = (int) Math.min(BOOT_LOG.length, elapsed / BOOT_LINE_MS + 1L);
        Font f = ScreenFonts.mono(8);
        this.g.setFont(f);
        FontMetrics fm = this.g.getFontMetrics();
        int lineH = 10;
        int y = 14;
        for (int i = 0; i < lines; i++) {
            String s = BOOT_LOG[i];
            if (s.startsWith("[  OK  ]")) {
                String head = s.substring(0, 8);
                this.g.setColor(new Color(C_GREEN, true));
                this.g.drawString(head, 8, y);
                this.g.setColor(new Color(C_TXT, true));
                this.g.drawString(s.substring(8), 8 + fm.stringWidth(head), y);
            } else if (s.startsWith("[") && s.indexOf(']') > 0) {
                int close = s.indexOf(']') + 1;
                String head = s.substring(0, close);
                this.g.setColor(new Color(C_DIM, true));
                this.g.drawString(head, 8, y);
                this.g.setColor(new Color(C_TXT, true));
                this.g.drawString(s.substring(close), 8 + fm.stringWidth(head), y);
            } else {
                this.g.setColor(new Color(C_TXT, true));
                this.g.drawString(s, 8, y);
            }
            y += lineH;
        }
        // 光标
        if (((elapsed / 260L) & 1L) == 0L) {
            int cy = 14 + (lines - 1) * lineH;
            String last = lines > 0 ? BOOT_LOG[lines - 1] : "";
            int cw = fm.stringWidth(last) + 4;
            this.g.setColor(new Color(C_CYAN, true));
            this.g.fillRect(Math.min(L - 10, 8 + cw), cy - 7, 5, 8);
        }
        // 右下角提示
        drawRight("booting...", L - 8, L - 8, C_FAINT, ScreenFonts.mono(7));
    }

    // ==================== 主界面 ====================

    private void drawUi(boolean linked, boolean codeSet, boolean armed, boolean pulserOn,
                        boolean coreDet, long charge, double fuse, long bootElapsed, long nowMs) {
        // 底 + 网格
        this.g.setColor(new Color(C_BG, true));
        this.g.fillRect(0, 0, L, L);
        this.g.setColor(new Color(C_GRID, true));
        for (int i = 16; i < L; i += 16) {
            this.g.fillRect(i, 0, 1, L);
            this.g.fillRect(0, i, L, 1);
        }
        this.g.setColor(new Color(C_GRID2, true));
        for (int i = 64; i < L; i += 64) {
            this.g.fillRect(i, 0, 1, L);
            this.g.fillRect(0, i, L, 1);
        }
        // 外框
        frame(3, 3, L - 7, L - 7, C_LINE);

        // ---- 顶栏 ----
        this.g.setColor(new Color(0x0A, 0x1A, 0x28, 255));
        this.g.fillRect(4, 4, L - 8, 18);
        this.g.setColor(new Color(C_LINE, true));
        this.g.fillRect(4, 22, L - 8, 1);
        boolean blink = ((nowMs / 400L) & 1L) == 0L;
        int dotColor;
        String tag;
        int tagColor;
        if (!linked) {
            dotColor = C_AMBER;
            tag = "NO LINK";
            tagColor = C_AMBER;
        } else if (coreDet) {
            dotColor = blink ? C_RED : 0xFF5A1414;
            tag = "DETONATION";
            tagColor = blink ? C_RED : 0xFFB03030;
        } else if (armed) {
            dotColor = C_RED;
            tag = "ARMED";
            tagColor = C_RED;
        } else {
            dotColor = C_GREEN;
            tag = "STANDBY";
            tagColor = C_GREEN;
        }
        this.g.setColor(new Color(dotColor, true));
        this.g.fillRect(9, 10, 6, 6);
        this.g.setFont(ScreenFonts.cjk(11));
        this.g.setColor(new Color(C_TXT, true));
        this.g.drawString("JDFTS-OS // 引爆终端", 19, 16);
        drawRight(tag, L - 9, 16, tagColor, ScreenFonts.monoBold(9));

        // ---- 状态行（全部实时值）----
        String up = String.format(Locale.ROOT, "%02d:%02d", (int) (bootElapsed / 60000L),
                (int) ((bootElapsed / 1000L) % 60L));
        drawText("LINK:" + (linked ? "OK" : "--"), 9, 32, linked ? C_GREEN : C_DIM, ScreenFonts.mono(8));
        drawText("CODE:" + (codeSet ? "SET" : "OPEN"), 50, 32, codeSet ? C_CYAN : C_DIM,
                ScreenFonts.mono(8));
        drawText("UP:" + up, 104, 32, C_DIM, ScreenFonts.mono(8));
        drawRight(pulserOn ? "PULSER:ON" : "PULSER:OFF", L - 9, 32, pulserOn ? C_AMBER : C_DIM,
                ScreenFonts.mono(8));

        // ---- 中央倒计时面板 ----
        int px = 24, py = 38, pw = L - 48, ph = 82;
        this.g.setColor(new Color(0x07, 0x15, 0x21, 235));
        this.g.fillRect(px, py, pw, ph);
        frame(px, py, pw - 1, ph - 1, C_LINE);
        cornerTicks(px, py, pw, ph, C_AMBER, 8);

        drawCenter("距 起 爆 倒 计 时", L / 2, py + 16, C_TXT, ScreenFonts.cjk(9));
        boolean counting = coreDet && fuse >= 0.0D;
        if (counting) {
            double clamped = Math.max(0.0D, fuse);
            int whole = (int) Math.floor(clamped);
            int min = whole / 60;
            double secs = clamped - min * 60.0D;
            String clock = String.format(Locale.ROOT, "%02d:%04.1f", min, secs);
            boolean last10 = clamped <= 10.0D;
            int col = last10 ? (blink ? C_RED : 0xFFFF9A9A) : C_RED;
            drawCenter(clock, L / 2, py + 56, col, ScreenFonts.monoBold(36));
            drawCenter("T-MINUS / SECONDS", L / 2, py + 72, C_DIM, ScreenFonts.mono(7));
        } else {
            drawCenter(linked ? "待  命" : "未 接 入", L / 2, py + 50,
                    linked ? C_AMBER : C_DIM, ScreenFonts.cjkBold(22));
            drawCenter(linked ? "STANDBY" : "NO DETONATOR LINK", L / 2, py + 68, C_FAINT,
                    ScreenFonts.mono(8));
        }

        // ---- 引信条 ----
        int bx = 28, bw = L - 56;
        double full = OverlayBanner.DETONATE_FUSE_SECONDS;
        float fuseRatio = counting ? (float) Math.max(0.0D, Math.min(1.0D, fuse / full)) : 0.0F;
        bar(bx, 130, bw, 6, fuseRatio, counting ? C_AMBER : C_FAINT, true);
        drawText("FUSE", bx, 150, C_DIM, ScreenFonts.mono(7));
        drawRight(counting ? String.format(Locale.ROOT, "%04.1f / %04.1f s", fuse, full) : "-- / 30.0 s",
                bx + bw, 150, counting ? C_AMBER : C_DIM, ScreenFonts.mono(7));

        // ---- 充能条 ----
        double req = 5000000000000.0D;
        float chargeRatio = (float) Math.max(0.0D, Math.min(1.0D, charge / req));
        int chargeColor = chargeRatio >= 1.0F ? C_GREEN : (chargeRatio >= 0.5F ? C_AMBER : C_RED);
        bar(bx, 160, bw, 6, chargeRatio, chargeColor, true);
        drawText("CHARGE", bx, 180, C_DIM, ScreenFonts.mono(7));
        drawRight(String.format(Locale.ROOT, "%.2f / 5.00 TSPK", charge / 1e12D),
                bx + bw, 180, chargeColor, ScreenFonts.mono(8));

        // ---- 日志区（实时状态，每行都会随数据变）----
        int ly = 188;
        this.g.setColor(new Color(0x0A, 0x1A, 0x28, 255));
        this.g.fillRect(bx, ly, bw, 48);
        frame(bx, ly, bw - 1, 47, C_LINE);
        int lineY = ly + 11;
        drawLogLine(bx + 5, lineY, "link", linked ? "CoreDetector" : "not connected",
                linked ? "OK" : "FAIL", linked ? C_GREEN : C_RED);
        lineY += 11;
        drawLogLine(bx + 5, lineY, "code", codeSet ? "detonator code" : "no code set",
                codeSet ? "SET" : "OPEN", codeSet ? C_CYAN : C_AMBER);
        lineY += 11;
        drawLogLine(bx + 5, lineY, "charge", String.format(Locale.ROOT, "%.2f TSPK", charge / 1e12D),
                chargeRatio >= 1.0F ? "OK" : "LOW", chargeColor);
        lineY += 11;
        String st = coreDet ? String.format(Locale.ROOT, "DETONATING %.1fs", Math.max(0.0D, fuse))
                : (armed ? "ARMED - await core" : (linked ? "await command" : "await link"));
        drawLogLine(bx + 5, lineY, "state", st, coreDet ? "!!" : "..", coreDet ? C_RED :
                (armed ? C_AMBER : C_DIM));

        // ---- 底边警戒细条（很细，像机器铭牌）----
        int hy = L - 9;
        this.g.setColor(new Color(0x10, 0x10, 0x10, 255));
        this.g.fillRect(4, hy, L - 8, 5);
        this.g.setColor(new Color(0xD9, 0xA0, 0x2B, 160));
        for (int x = -8; x < L; x += 14) {
            java.awt.Polygon p = new java.awt.Polygon();
            p.addPoint(x, hy);
            p.addPoint(x + 7, hy);
            p.addPoint(x + 12, hy + 5);
            p.addPoint(x + 5, hy + 5);
            this.g.fillPolygon(p);
        }
    }

    private void drawLogLine(int x, int baseline, String key, String value, String tag, int tagColor) {
        drawText(key, x, baseline, C_DIM, ScreenFonts.mono(7));
        drawText(value, x + 34, baseline, C_TXT, ScreenFonts.mono(7));
        drawRight(tag, L - 34, baseline, tagColor, ScreenFonts.monoBold(7));
    }

    // ==================== 绘图原语 ====================

    private void text(String s, int x, int baseline, int argb, Font f) {
        this.g.setFont(f);
        this.g.setColor(new Color(argb, true));
        this.g.drawString(s, x, baseline);
    }

    private void drawText(String s, int x, int baseline, int argb, Font f) {
        text(s, x, baseline, argb, f);
    }

    private void drawCenter(String s, int cx, int baseline, int argb, Font f) {
        this.g.setFont(f);
        this.g.setColor(new Color(argb, true));
        int w = this.g.getFontMetrics().stringWidth(s);
        this.g.drawString(s, cx - w / 2, baseline);
    }

    private void drawRight(String s, int right, int baseline, int argb, Font f) {
        this.g.setFont(f);
        this.g.setColor(new Color(argb, true));
        int w = this.g.getFontMetrics().stringWidth(s);
        this.g.drawString(s, right - w, baseline);
    }

    private void frame(int x, int y, int w, int h, int argb) {
        this.g.setColor(new Color(argb, true));
        this.g.fillRect(x, y, w, 1);
        this.g.fillRect(x, y + h - 1, w, 1);
        this.g.fillRect(x, y, 1, h);
        this.g.fillRect(x + w - 1, y, 1, h);
    }

    private void cornerTicks(int x, int y, int w, int h, int argb, int c) {
        this.g.setColor(new Color(argb, true));
        this.g.fillRect(x, y, c, 1);
        this.g.fillRect(x, y, 1, c);
        this.g.fillRect(x + w - 1 - c, y, c, 1);
        this.g.fillRect(x + w - 1, y, 1, c);
        this.g.fillRect(x, y + h - 1, c, 1);
        this.g.fillRect(x, y + h - 1 - c, 1, c);
        this.g.fillRect(x + w - 1 - c, y + h - 1, c, 1);
        this.g.fillRect(x + w - 1, y + h - 1 - c, 1, c);
    }

    private void bar(int x, int y, int w, int h, float ratio, int color, boolean segments) {
        this.g.setColor(new Color(0x10, 0x20, 0x2C, 255));
        this.g.fillRect(x, y, w, h);
        int fill = Math.round(w * Math.max(0.0F, Math.min(1.0F, ratio)));
        if (fill > 0) {
            this.g.setColor(new Color(color, true));
            this.g.fillRect(x, y, fill, h);
        }
        if (segments) {
            this.g.setColor(new Color(C_BG, true));
            int n = 12;
            for (int i = 1; i < n; i++) {
                this.g.fillRect(x + w * i / n, y, 1, h);
            }
        }
    }

    /** 给透明底画细线用（保留：边框之外可能用到） */
    private void line(int x0, int y0, int x1, int y1, int argb, float width) {
        this.g.setColor(new Color(argb, true));
        this.g.setStroke(new BasicStroke(width));
        this.g.drawLine(x0, y0, x1, y1);
    }

    // ==================== 像素 / GL ====================

    private void snapshotPixels() {
        if (!this.directPixels) {
            this.image.getRGB(0, 0, TEX_W, TEX_H, this.pixels, 0, TEX_W);
        }
    }

    public void uploadIfDirty(long nowMs) {
        boolean forced = nowMs - this.lastUploadMs > 4000L;
        if (!this.pixelDirty && !forced) {
            return;
        }
        ensureTexture();
        if (this.uploadBuf != null) {
            IntBuffer ib = this.uploadIntBuf;
            if (ib == null) {
                this.uploadBuf.clear();
                ib = this.uploadBuf.asIntBuffer();
                this.uploadIntBuf = ib;
            }
            ib.clear();
            ib.put(this.pixels, 0, TEX_W * TEX_H);
            this.uploadBuf.clear();
            this.uploadBuf.limit(TEX_W * TEX_H * 4);

            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GlStateManager.bindTexture(this.texId);
            GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, TEX_W, TEX_H,
                    GL12.GL_BGRA, GL11.GL_UNSIGNED_BYTE, this.uploadBuf);
            this.uploadBuf.clear();
            applyTextureParams();
        }
        this.pixelDirty = false;
        this.lastUploadMs = nowMs;
    }

    private void ensureTexture() {
        if (this.texId > 0) {
            return;
        }
        this.texture = new DynamicTexture(TEX_W, TEX_H);
        this.texId = this.texture.getGlTextureId();
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GlStateManager.bindTexture(this.texId);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, TEX_W, TEX_H, 0,
                GL12.GL_BGRA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        applyTextureParams();
        this.uploadBuf = ByteBuffer.allocateDirect(TEX_W * TEX_H * 4)
                .order(ByteOrder.nativeOrder());
        this.uploadIntBuf = this.uploadBuf.asIntBuffer();
        Minecraft.getMinecraft().getTextureManager().loadTexture(this.location, this.texture);
        this.pixelDirty = true;
        this.lastUploadMs = 0L;
    }

    private void applyTextureParams() {
        if (this.texture == null) {
            return;
        }
        GlStateManager.bindTexture(this.texture.getGlTextureId());
        GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
    }

    public DynamicTexture texture() {
        ensureTexture();
        return this.texture;
    }

    public void setLocation(ResourceLocation loc) {
        if (loc != null) {
            this.location = loc;
        }
    }

    public void dispose() {
        if (this.texId > 0) {
            try {
                Minecraft.getMinecraft().getTextureManager().deleteTexture(this.location);
            } catch (Throwable ignored) {
                // 资源包重载期间可能已被清掉
            }
            if (this.texId > 0) {
                GL11.glDeleteTextures(this.texId);
            }
        }
        this.texture = null;
        this.texId = 0;
        this.uploadBuf = null;
        this.uploadIntBuf = null;
        this.pixelDirty = true;
    }
}
