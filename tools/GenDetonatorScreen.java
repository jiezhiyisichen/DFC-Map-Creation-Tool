import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.File;

/**
 * 生成引爆终端（detonator_terminal / detonator_terminal_screen.png）的屏幕贴图。
 *
 * v5.9.1：旧贴图是 16x16 的巨型色块（"00:08" 占满半屏），放大到 1.5x1.5 的屏上
 * 又糊又笨。现在按 OC 电脑显示屏的口径重画成 256x256：黑蓝终端底 + 细网格 +
 * 小号等宽字 + 细进度条 + 小号倒计时，信息密度高、比例协调。
 *
 * 用法：java tools/GenDetonatorScreen.java [输出路径]
 */
public class GenDetonatorScreen {

    private static final int S = 256;

    public static void main(String[] args) throws Exception {
        String out = args.length > 0 ? args[0]
                : "src/main/resources/assets/jiezhimod/textures/blocks/detonator_terminal_screen.png";
        BufferedImage img = new BufferedImage(S, S, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

        Font mono = load("C:/Windows/Fonts/consola.ttf", Font.PLAIN);
        Font monoB = load("C:/Windows/Fonts/consolab.ttf", Font.BOLD);
        Font cjk = load("C:/Windows/Fonts/msyh.ttc", Font.PLAIN);
        Font cjkB = load("C:/Windows/Fonts/msyhbd.ttc", Font.BOLD);

        // ---------- 底：黑蓝 + 细网格 ----------
        g.setColor(new Color(0x05, 0x0B, 0x12));
        g.fillRect(0, 0, S, S);
        g.setColor(new Color(0x09, 0x18, 0x26));
        for (int i = 16; i < S; i += 16) {
            g.drawLine(i, 0, i, S);
            g.drawLine(0, i, S, i);
        }
        g.setColor(new Color(0x10, 0x2A, 0x3E));
        for (int i = 64; i < S; i += 64) {
            g.drawLine(i, 0, i, S);
            g.drawLine(0, i, S, i);
        }

        // 外框细线
        g.setColor(new Color(0x1C, 0x3B, 0x52));
        g.drawRect(3, 3, S - 7, S - 7);

        // ---------- 顶栏 ----------
        g.setColor(new Color(0x0A, 0x1A, 0x28));
        g.fillRect(4, 4, S - 8, 21);
        g.setColor(new Color(0x2A, 0x6E, 0x96));
        g.fillRect(4, 25, S - 8, 1);
        // 左侧小方块指示灯
        g.setColor(new Color(0xFF, 0x52, 0x52));
        g.fillRect(10, 11, 7, 7);
        g.setColor(new Color(0x9F, 0xC4, 0xDA));
        g.setFont(cjk.deriveFont(12.5f));
        g.drawString("JDFTS-OS // 引爆终端", 22, 19);
        g.setColor(new Color(0xFF, 0x6B, 0x6B));
        g.setFont(monoB.deriveFont(12f));
        drawRight(g, "ARMED", S - 10, 19);

        // ---------- 状态行 ----------
        g.setFont(mono.deriveFont(8.5f));
        g.setColor(new Color(0x4E, 0x7D, 0x9A));
        g.drawString("SYS:ONLINE  LINK:DFC-CORE  PWR:5.00 TSPK", 10, 37);
        drawRight(g, "AUTH:A", S - 10, 37);

        // ---------- 中央倒计时面板 ----------
        int px = 34, py = 46, pw = S - 68, ph = 88;
        g.setColor(new Color(0x07, 0x15, 0x21, 235));
        g.fillRect(px, py, pw, ph);
        g.setColor(new Color(0x2A, 0x4A, 0x5E));
        g.drawRect(px, py, pw - 1, ph - 1);
        // 四角角标（琥珀色，细）
        g.setColor(new Color(0xC8, 0x8A, 0x2A));
        int c = 8;
        g.drawLine(px, py, px + c, py);
        g.drawLine(px, py, px, py + c);
        g.drawLine(px + pw - 1, py, px + pw - 1 - c, py);
        g.drawLine(px + pw - 1, py, px + pw - 1, py + c);
        g.drawLine(px, py + ph - 1, px + c, py + ph - 1);
        g.drawLine(px, py + ph - 1, px, py + ph - 1 - c);
        g.drawLine(px + pw - 1, py + ph - 1, px + pw - 1 - c, py + ph - 1);
        g.drawLine(px + pw - 1, py + ph - 1, px + pw - 1, py + ph - 1 - c);
        // 小标题
        g.setColor(new Color(0x7F, 0xA6, 0xBC));
        g.setFont(cjk.deriveFont(11f));
        drawCenter(g, "距 起 爆 倒 计 时", S / 2, py + 19);
        // 倒计时数字：58px（旧版相当于 190px，占了大半屏）
        g.setColor(new Color(0xFF, 0x4D, 0x4D));
        g.setFont(monoB.deriveFont(54f));
        drawCenter(g, "00:08", S / 2, py + 67);
        // 副标题
        g.setColor(new Color(0x5E, 0x7A, 0x8C));
        g.setFont(mono.deriveFont(8.5f));
        drawCenter(g, "T-MINUS  /  SECONDS TO DETONATION", S / 2, py + 81);

        // ---------- 引信进度条 ----------
        int bx = 34, by = 146, bw = S - 68, bh = 7;
        g.setColor(new Color(0x10, 0x20, 0x2C));
        g.fillRect(bx, by, bw, bh);
        g.setColor(new Color(0xFF, 0xB3, 0x40));
        g.fillRect(bx, by, Math.round(bw * 0.42f), bh);
        g.setColor(new Color(0x05, 0x0B, 0x12));
        for (int i = 1; i < 12; i++) {
            g.drawLine(bx + bw * i / 12, by, bx + bw * i / 12, by + bh);
        }
        g.setColor(new Color(0x3E, 0x5F, 0x77));
        g.setFont(mono.deriveFont(8f));
        g.drawString("FUSE", bx, by + 18);
        g.setColor(new Color(0xFF, 0xB3, 0x40));
        drawRight(g, "8.0 / 20.0 s", bx + bw, by + 18);

        // ---------- 底部日志 ----------
        int ly = 184;
        g.setColor(new Color(0x0A, 0x1A, 0x28));
        g.fillRect(34, ly - 12, S - 68, 56);
        g.setColor(new Color(0x1C, 0x3B, 0x52));
        g.drawRect(34, ly - 12, S - 69, 55);
        g.setFont(mono.deriveFont(9.5f));
        g.setColor(new Color(0x56, 0xC7, 0xA0));
        g.drawString("> link   DFC core ...... OK", 40, ly + 2);
        g.drawString("> charge 5.00 TSPK .... OK", 40, ly + 16);
        g.setColor(new Color(0x6F, 0xA8, 0xC8));
        g.drawString("> auth   level A ...... OK", 40, ly + 30);
        g.setColor(new Color(0xFF, 0xB8, 0x4D));
        g.drawString("> await detonation cmd ...", 40, ly + 44);

        // ---------- 底边警戒斜纹（细，6px） ----------
        int hy = S - 8;
        g.setColor(new Color(0x10, 0x10, 0x10));
        g.fillRect(4, hy, S - 8, 5);
        g.setColor(new Color(0xD9, 0xA0, 0x2B));
        for (int x = -8; x < S; x += 14) {
            Polygon p = new Polygon();
            p.addPoint(x, hy);
            p.addPoint(x + 7, hy);
            p.addPoint(x + 12, hy + 5);
            p.addPoint(x + 5, hy + 5);
            g.fillPolygon(p);
        }

        g.dispose();
        File f = new File(out);
        if (f.getParentFile() != null) {
            f.getParentFile().mkdirs();
        }
        ImageIO.write(img, "png", f);
        System.out.println("wrote " + f.getPath());
    }

    private static Font load(String path, int style) {
        try {
            return Font.createFont(Font.TRUETYPE_FONT, new File(path)).deriveFont(style);
        } catch (Exception e) {
            return new Font("Monospaced", style, 12);
        }
    }

    private static void drawCenter(Graphics2D g, String s, int cx, int baseline) {
        int w = g.getFontMetrics().stringWidth(s);
        g.drawString(s, cx - w / 2, baseline);
    }

    private static void drawRight(Graphics2D g, String s, int right, int baseline) {
        int w = g.getFontMetrics().stringWidth(s);
        g.drawString(s, right - w, baseline);
    }
}
