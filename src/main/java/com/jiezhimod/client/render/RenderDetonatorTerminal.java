package com.jiezhimod.client.render;

import com.jiezhimod.block.BlockDetonatorTerminal;
import com.jiezhimod.block.TileDetonatorTerminal;
import com.jiezhimod.terminal.TerminalStructure;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.util.EnumFacing;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

/**
 * 引爆终端的整机渲染（v5.9.5 实心厚机身重做）。
 *
 * <p>v5.9.1 把机身压成 0.178 格厚，屏幕又高 1.72 格 —— 从侧面看就是一片 10:1 的
 * "刀刃"贴在小底座上，加上背部深色板，看起来像建模坏了。这版按真实桌面显示器做：</p>
 * <ul>
 *   <li><b>实心机身</b>：前框 -0.405..-0.350，整块同色机身 -0.350..-0.140（0.21 厚），
 *       内嵌深色背板 -0.140..-0.125，背部中央电子仓 -0.125..-0.070；
 *       屏幕到电子仓总厚 0.33 格，侧视高厚比约 5:1，是一台正常的液晶显示器；</li>
 *   <li>四个侧面/顶面/底面都是整块同色机身，没有夹层、没有空腔；</li>
 *   <li>细颈加粗（半径 0.085）并加一根矩形立柱，从底座（z -0.36..+0.28）接到电子仓；</li>
 *   <li>底座 1.0×0.64 扁薄带倒角高光。</li>
 * </ul>
 * <p>屏幕 quad 嵌在前框内（z=-0.4025，前框最前 -0.405），黑玻璃衬底 -0.4005..-0.350 填实。</p>
 */
@SideOnly(Side.CLIENT)
public class RenderDetonatorTerminal extends TileEntitySpecialRenderer<TileDetonatorTerminal> {

    // 外壳配色（和 DFC 显示器同一套冷灰金属，看上去是同一家厂的设备）
    private static final int C_BACK = 0xFF343A41;
    private static final int C_FRAME = 0xFF565E67;
    private static final int C_FRAME_DARK = 0xFF2A2F35;
    private static final int C_DARK = 0xFF22272C;
    private static final int C_STAND = 0xFF3E454D;
    private static final int C_HINGE = 0xFF6A727B;
    private static final int C_BUMP = 0xFF262C33;
    private static final int C_GLASS = 0xFF030507;
    private static final int C_HI = 0xFF8C96A0;
    private static final int C_LED_ON = 0xFF5CE1FF;
    private static final int C_LED_OFF = 0xFF4A1F24;
    private static final int C_ARM_DARK = 0xFF2E343B;

    /** 结构中心：控制器在左下角，所以中心要往右半格、上整格 */
    private static final float CX = 0.5F;
    private static final float CY = 1.0F;

    // ---- 屏体几何（本地坐标，-z 为正面） ----
    /** 面板外沿：1.68 宽 × 1.72 高，屏幕可视区正好 1.5×1.5 */
    private static final float PX = 0.84F;
    private static final float PY0 = -0.73F;
    private static final float PY1 = 0.99F;
    /** 屏幕可视区 */
    private static final float SX = 0.75F;
    private static final float SY0 = -0.62F;
    private static final float SY1 = 0.88F;
    /** 各层 z：屏幕玻璃在前框之内，机身实心，背部内嵌背板 + 中央电子仓 */
    private static final float Z_GLASS = -0.4025F;
    private static final float Z_FRAME_F = -0.405F;
    private static final float Z_CORE_F = -0.350F;
    private static final float Z_CORE_B = -0.140F;
    private static final float Z_BACK_P = -0.125F;
    private static final float Z_BUMP_B = -0.070F;

    @Override
    public void render(TileDetonatorTerminal te, double x, double y, double z,
                       float partialTicks, int destroyStage, float alpha) {
        if (te == null || te.getWorld() == null) {
            return;
        }
        IBlockState state = te.getWorld().getBlockState(te.getPos());
        if (!(state.getBlock() instanceof BlockDetonatorTerminal)) {
            return;
        }
        EnumFacing facing = state.getValue(BlockDetonatorTerminal.FACING);
        EnumFacing right = TerminalStructure.rightOf(facing);

        GlStateManager.pushMatrix();
        GlStateManager.pushAttrib();
        GlStateManager.translate(x + CX + right.getFrontOffsetX() * 0.5D,
                y + CY, z + 0.5D + right.getFrontOffsetZ() * 0.5D);
        GlStateManager.rotate(TerminalStructure.yawOf(facing), 0.0F, 1.0F, 0.0F);
        // 局部坐标：x ±1（2 格宽）、y ±1（2 格高）、z ±0.5（1 格厚），-z 是正面

        drawStand();
        drawHousing(te.isPowered());
        drawScreen(te);

        GlStateManager.popAttrib();
        GlStateManager.popMatrix();
    }

    // ==================== 支架（底座 + 细颈） ====================

    private void drawStand() {
        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();
        GlStateManager.disableTexture2D();
        GlStateManager.disableLighting();
        GlStateManager.disableBlend();
        // 细颈是多边形柱体，侧面朝向各异：关掉背面剔除，省得某个角度的面被剔掉
        GlStateManager.disableCull();
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);

        // 底座主盘：扁薄（厚 0.046），前缘探出屏体
        box(buf, -0.50F, -1.000F, -0.360F, 0.50F, -0.954F, 0.280F, C_STAND);
        // 底座上盖：略小一圈的亮色倒角层
        box(buf, -0.485F, -0.954F, -0.345F, 0.485F, -0.938F, 0.265F, C_HINGE);
        // 底座前缘一条细高光，做出金属板切边
        box(buf, -0.46F, -0.988F, -0.364F, 0.46F, -0.972F, -0.358F, C_HI);

        // 矩形立柱（近看是支架，不是一根线）
        box(buf, -0.075F, -0.944F, -0.170F, 0.075F, -0.460F, -0.045F, C_STAND);
        // 细颈（10 边柱，半径 0.085）藏在立柱里，上下各一个转轴套环
        prism(buf, 0.0F, -0.950F, -0.105F, 0.085F, -0.440F, 10, C_ARM_DARK);
        prism(buf, 0.0F, -0.946F, -0.105F, 0.105F, -0.906F, 12, C_HINGE);
        prism(buf, 0.0F, -0.478F, -0.105F, 0.105F, -0.440F, 12, C_HINGE);

        tess.draw();
        GlStateManager.enableCull();
    }

    // ==================== 外壳 / 边框 ====================

    private void drawHousing(boolean powered) {
        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();
        GlStateManager.disableTexture2D();
        GlStateManager.disableLighting();
        GlStateManager.disableBlend();
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);

        // 1) 实心机身：一整块闭合同色金属体（侧面/顶面/底面都是 C_FRAME → 厚度真实可见）
        box(buf, -PX, PY0, Z_CORE_F, PX, PY1, Z_CORE_B, C_FRAME);

        // 2) 前框四边（比机身前面再向前 0.055，屏幕嵌在框里）
        box(buf, -PX, PY0, Z_FRAME_F, PX, SY0, Z_CORE_F, C_FRAME);        // 下（宽边框）
        box(buf, -PX, SY1, Z_FRAME_F, PX, PY1, Z_CORE_F, C_FRAME);        // 上
        box(buf, -PX, SY0, Z_FRAME_F, -SX, SY1, Z_CORE_F, C_FRAME);       // 左
        box(buf, SX, SY0, Z_FRAME_F, PX, SY1, Z_CORE_F, C_FRAME);         // 右
        // 内沿暗缝（四边各一条）
        float k = 0.006F;
        box(buf, -SX - k, SY0 - k, Z_FRAME_F - 0.0015F, SX + k, SY0, Z_FRAME_F + 0.004F, C_FRAME_DARK);
        box(buf, -SX - k, SY1, Z_FRAME_F - 0.0015F, SX + k, SY1 + k, Z_FRAME_F + 0.004F, C_FRAME_DARK);
        box(buf, -SX - k, SY0, Z_FRAME_F - 0.0015F, -SX, SY1, Z_FRAME_F + 0.004F, C_FRAME_DARK);
        box(buf, SX, SY0, Z_FRAME_F - 0.0015F, SX + k, SY1, Z_FRAME_F + 0.004F, C_FRAME_DARK);

        // 3) 黑玻璃衬底：填满屏幕与机身之间的空腔（比可视区大 0.004）
        box(buf, -SX - 0.004F, SY0 - 0.004F, Z_GLASS + 0.002F,
                SX + 0.004F, SY1 + 0.004F, Z_CORE_F, C_GLASS);

        // 4) 顶部高光棱线
        box(buf, -PX + 0.012F, PY1 - 0.012F, Z_FRAME_F - 0.0018F, PX - 0.012F, PY1 - 0.003F,
                Z_FRAME_F + 0.001F, C_HI);

        // 5) 电源灯（下边框右侧）
        float ledY = (PY0 + SY0) * 0.5F - 0.008F;
        box(buf, 0.57F, ledY, Z_FRAME_F - 0.002F, 0.62F, ledY + 0.016F,
                Z_FRAME_F + 0.001F, powered ? C_LED_ON : C_LED_OFF);

        // 6) 背部内嵌背板（四周留一圈金属边）
        float m = 0.040F;
        box(buf, -PX + m, PY0 + m, Z_CORE_B, PX - m, PY1 - m, Z_BACK_P, C_BACK);

        // 7) 背部中央电子仓 + 散热槽（占中间约一半面积，做出前后层次）
        float bx = 0.43F;
        float by0 = -0.50F;
        float by1 = 0.76F;
        box(buf, -bx, by0, Z_BACK_P, bx, by1, Z_BUMP_B, C_BUMP);
        for (int i = 0; i < 3; i++) {
            float yy = -0.30F + i * 0.22F;
            box(buf, -bx * 0.72F, yy, Z_BUMP_B, bx * 0.72F, yy + 0.030F, Z_BUMP_B + 0.0015F, C_DARK);
        }

        tess.draw();
    }

    // ==================== 屏幕 ====================

    private void drawScreen(TileDetonatorTerminal te) {
        float zf = Z_GLASS;
        float x0 = -SX;
        float x1 = SX;
        float y0 = SY0;
        float y1 = SY1;

        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();

        if (!te.isPowered()) {
            // 关机：纯黑玻璃（不画任何内容，也不更新画布）
            GlStateManager.disableTexture2D();
            GlStateManager.disableLighting();
            GlStateManager.disableBlend();
            buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
            quad(buf, x0, y0, x1, y1, zf, 0.015F, 0.018F, 0.022F, 1.0F);
            tess.draw();
            return;
        }

        // 动态液晶屏（v5.9.2）：开机 Linux 命令行 -> 实时数据界面，全是活数据
        TerminalCanvas canvas = te.canvas();
        long now = System.currentTimeMillis();
        canvas.render(te.clientBootElapsedMs(), true, te.linked(), te.codeSet(),
                te.armed(), te.pulserOn(), te.coreDetonating(), te.charge(),
                te.clientFuseSeconds(), now);
        canvas.uploadIfDirty(now);

        GlStateManager.enableTexture2D();
        GlStateManager.disableLighting();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ZERO);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        GlStateManager.bindTexture(canvas.texture().getGlTextureId());

        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX_COLOR);
        // u 反向：与显示器面板同一个约定（本地 +x 在观察者左手边）
        buf.pos(x1, y0, zf).tex(0.0D, 1.0D).color(1.0F, 1.0F, 1.0F, 1.0F).endVertex();
        buf.pos(x0, y0, zf).tex(1.0D, 1.0D).color(1.0F, 1.0F, 1.0F, 1.0F).endVertex();
        buf.pos(x0, y1, zf).tex(1.0D, 0.0D).color(1.0F, 1.0F, 1.0F, 1.0F).endVertex();
        buf.pos(x1, y1, zf).tex(0.0D, 0.0D).color(1.0F, 1.0F, 1.0F, 1.0F).endVertex();
        tess.draw();

        // 起爆态：整屏盖一层呼吸红（0.10~0.34 透明度，1.2 秒一个周期）
        if (te.armed() || te.coreDetonating()) {
            float t = (float) ((System.currentTimeMillis() % 1200L) / 1200.0D);
            float a = 0.10F + 0.24F * (float) Math.abs(Math.sin(t * Math.PI));
            GlStateManager.disableTexture2D();
            buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
            quad(buf, x0, y0, x1, y1, zf - 0.002F, 1.0F, 0.12F, 0.10F, a);
            tess.draw();
        }

        GlStateManager.disableBlend();
        GlStateManager.enableLighting();
    }

    // ==================== 原语 ====================

    private static void quad(BufferBuilder buf, float x0, float y0, float x1, float y1,
                             float z, float r, float g, float b, float a) {
        buf.pos(x1, y0, z).color(r, g, b, a).endVertex();
        buf.pos(x0, y0, z).color(r, g, b, a).endVertex();
        buf.pos(x0, y1, z).color(r, g, b, a).endVertex();
        buf.pos(x1, y1, z).color(r, g, b, a).endVertex();
    }

    /**
     * 正多边形柱体（用 n 个侧面近似圆柱，用来画显示器细颈）。
     * 调用方需先关掉背面剔除（多边形面的朝向随角度变化）。
     */
    private static void prism(BufferBuilder buf, float cx, float y0, float cz, float r,
                              float y1, int sides, int argb) {
        float a = ((argb >>> 24) & 255) / 255.0F;
        float cr = ((argb >> 16) & 255) / 255.0F;
        float cg = ((argb >> 8) & 255) / 255.0F;
        float cb = (argb & 255) / 255.0F;
        for (int i = 0; i < sides; i++) {
            double a0 = 2.0D * Math.PI * i / sides;
            double a1 = 2.0D * Math.PI * (i + 1) / sides;
            float x0 = cx + (float) (Math.cos(a0) * r);
            float z0 = cz + (float) (Math.sin(a0) * r);
            float x1 = cx + (float) (Math.cos(a1) * r);
            float z1 = cz + (float) (Math.sin(a1) * r);
            v(buf, x0, y0, z0, cr, cg, cb, a);
            v(buf, x1, y0, z1, cr, cg, cb, a);
            v(buf, x1, y1, z1, cr, cg, cb, a);
            v(buf, x0, y1, z0, cr, cg, cb, a);
        }
    }

    private static void box(BufferBuilder buf, float x0, float y0, float z0,
                            float x1, float y1, float z1, int argb) {
        float a = ((argb >>> 24) & 255) / 255.0F;
        float r = ((argb >> 16) & 255) / 255.0F;
        float g = ((argb >> 8) & 255) / 255.0F;
        float b = (argb & 255) / 255.0F;

        v(buf, x1, y0, z0, r, g, b, a); v(buf, x0, y0, z0, r, g, b, a);
        v(buf, x0, y1, z0, r, g, b, a); v(buf, x1, y1, z0, r, g, b, a);
        v(buf, x0, y0, z1, r, g, b, a); v(buf, x1, y0, z1, r, g, b, a);
        v(buf, x1, y1, z1, r, g, b, a); v(buf, x0, y1, z1, r, g, b, a);
        v(buf, x0, y0, z0, r, g, b, a); v(buf, x0, y0, z1, r, g, b, a);
        v(buf, x0, y1, z1, r, g, b, a); v(buf, x0, y1, z0, r, g, b, a);
        v(buf, x1, y0, z1, r, g, b, a); v(buf, x1, y0, z0, r, g, b, a);
        v(buf, x1, y1, z0, r, g, b, a); v(buf, x1, y1, z1, r, g, b, a);
        // v5.9.6 修：顶/底面绕序写反会被背面剔除 → 从上方看"空了一块"
        v(buf, x0, y0, z0, r, g, b, a); v(buf, x1, y0, z0, r, g, b, a);
        v(buf, x1, y0, z1, r, g, b, a); v(buf, x0, y0, z1, r, g, b, a);
        v(buf, x0, y1, z1, r, g, b, a); v(buf, x1, y1, z1, r, g, b, a);
        v(buf, x1, y1, z0, r, g, b, a); v(buf, x0, y1, z0, r, g, b, a);
    }

    private static void v(BufferBuilder buf, float x, float y, float z,
                          float r, float g, float b, float a) {
        buf.pos(x, y, z).color(r, g, b, a).endVertex();
    }

    @Override
    public boolean isGlobalRenderer(TileDetonatorTerminal te) {
        return false;
    }
}
