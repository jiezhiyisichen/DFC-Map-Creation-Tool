package com.jiezhimod.client.dfc;

import com.jiezhimod.block.BlockDfcMonitor;
import com.jiezhimod.block.BlockDfcScreen;
import com.jiezhimod.block.TileDfcScreen;
import com.jiezhimod.dfc.ScreenLayout;
import com.jiezhimod.dfc.ScreenStructure;
import net.minecraft.block.Block;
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
 * 显示器渲染器：整块设备（吊架 + 外壳 + 屏幕）全部在这里画。
 *
 * 【为什么不用 JSON 方块模型】
 * 面板要按玩家放置时的视线下倾 —— 这个自由度静态模型表达不了
 * （要么给每个角度写一套模型，要么放弃倾斜）。交给 TESR 之后倾斜只是矩阵里的
 * 一个 rotate，外壳的倒角、吊架的收腰这些"现代感"细节也能直接用代码画出来。
 *
 * 【本地坐标系：原点 = 面板几何中心，这一点是强制的】
 *   x: -2  -> 2   （右）
 *   y: -1.5 -> 1.5 （上）
 *   z: 0 是面板中心平面，**-z 是正面**（朝向 facing）
 * 早期版本把原点放在 part 0 的方块角上（x ∈ [0, 4] 单侧），
 * 结果绕 Y 轴转 90/180/270 度时整段区间被甩到坐标轴负半轴 ——
 * NORTH 以外的三个朝向，画出来的屏幕与真实的 12 个方块**整整错开一格**
 * （自测里 12/12 格全部 mismatch）。改成中心对称后，
 * x 与 y 都跨越原点两侧，任何旋转都落回原处。
 *
 * 【吊装】{@link ScreenStructure} 里 part 0 是结构的**左上角**，
 * 玩家对天花板下表面放置即为吊装。这里屏幕绕**顶边**（y = +1.5）下倾：
 * 顶边贴着天花板不动，下缘朝玩家甩出来 —— 站在下面正好抬头看到整块屏。
 * 吊架刻意画在倾斜**之外**：它的全部几何都位于 y > 1.5，
 * 而 y = 1.5 正是旋转轴，所以无论倾角多大都不会和屏幕穿模。
 */
@SideOnly(Side.CLIENT)
public class RenderDfcScreen extends TileEntitySpecialRenderer<TileDfcScreen> {

    // ==================== 配色（冷灰金属 + 深色内衬） ====================
    private static final int C_BACK = 0xFF3B4148;      // 背板
    private static final int C_FRAME = 0xFF565E67;     // 前框
    private static final int C_FRAME_DARK = 0xFF2A2F35; // 前框内沿（做出厚度感）
    private static final int C_ARM = 0xFF2B3036;       // 吊臂 / 细杆
    private static final int C_MOUNT = 0xFF3F464E;     // 顶部法兰 / 转轴座
    private static final int C_HINGE = 0xFF6E7781;     // 转轴亮边
    private static final int C_BUMP = 0xFF23282E;      // 背部中央电子仓
    private static final int C_GLASS = 0xFF030507;     // 屏幕黑玻璃衬底
    private static final int C_HI = 0xFF8A949E;        // 顶部高光棱线
    private static final int C_SLOT = 0xFF12161A;      // 散热槽
    private static final int C_LED_ON = 0xFF5CE1FF;    // 电源灯（开机）
    private static final int C_LED_OFF = 0xFF4A1F24;   // 电源灯（关机）

    private static final float HW = ScreenStructure.COLS / 2.0F;   // 半宽 2 格
    private static final float HH = ScreenStructure.ROWS / 2.0F;   // 半高 1.5 格

    // ==================== 实心薄板机身（v5.9.3 重做） ====================
    //
    // 上一版把机身压到 0.105 格厚，而且"前框 + 背壳"是两段不同颜色的薄片拼的，
    // 从侧面/顶边看只有 1~2 像素厚、还能看到拼缝，像一张纸板/中间是空的。
    // 现在按真实液晶显示器做：
    //   屏幕玻璃 (-0.066) → 窄前框 (-0.070..-0.060) → **整块实心机身** (-0.060..+0.070，同一色)
    //   → 背部内嵌深色背板 (+0.070..+0.074，四周留 0.04 金属边) → 背部中央电子仓 (+0.074..+0.100)
    // 总厚 0.170 格（主板 0.14），四边/顶/底是一整块闭合金属体，没有夹层、没有空腔。
    /** 面板外沿（比占用格小 0.12，顶部留出可见的吊架颈；底部居中同样留 0.12） */
    private static final float OX = ScreenStructure.PANEL_HALF_W;
    private static final float OY = ScreenStructure.PANEL_HALF_H;
    /** 窄边框宽度（屏幕内沿到外沿） */
    private static final float BEZEL = 0.08F;
    /** 屏幕（玻璃）平面 z：位于前框之后、机身之前 */
    private static final float Z_GLASS = -0.066F;
    /** 前框正面（面板最前） */
    private static final float Z_FRAME_F = -0.070F;
    /** 实心机身前面（= 前框背面） / 后面 */
    private static final float Z_CORE_F = -0.060F;
    private static final float Z_BODY_B = 0.070F;
    /** 背部内嵌背板 / 电子仓后面 */
    private static final float Z_BACK_P = 0.074F;
    private static final float Z_BUMP_B = 0.100F;

    @Override
    public void render(TileDfcScreen te, double x, double y, double z,
                       float partialTicks, int destroyStage, float alpha) {
        if (te == null || te.getWorld() == null) {
            return;
        }
        IBlockState state = te.getWorld().getBlockState(te.getPos());
        if (!(state.getBlock() instanceof BlockDfcScreen)) {
            return;
        }
        // 只有控制器会走到这里（11 个占位块是另一个方块类型，没有方块实体，
        // 也不会被挂上 TESR），所以整个结构天然只渲染一次。

        ScreenCanvas canvas = te.canvas();
        boolean powered = te.isPowered();
        // 同一台"外壳 + 屏幕"承载四块显示器：控制器方块决定显示哪一页。
        // 这样后几块屏不需要另写 TESR / 会话，只有数据页不同。
        // 判定走 ScreenLayout.pageFor（纯函数，离线自测里钉住"哪种方块 -> 哪一页"）。
        Block ctrl = state.getBlock();
        int page = ScreenLayout.pageFor(
                ctrl instanceof com.jiezhimod.block.BlockCustomScreen,
                ctrl instanceof BlockDfcMonitor,
                ctrl instanceof com.jiezhimod.block.BlockDfcGraph,
                ctrl instanceof com.jiezhimod.block.BlockDfcLabel,
                ctrl instanceof com.jiezhimod.block.BlockDfcLaser,
                ctrl instanceof com.jiezhimod.block.BlockDfcDetonator);
        // 【熔毁报错页】核心开始炸（坍缩度离开 0）时整屏改画 301，4 秒后自动重启。
        // 优先级最高：报错页连开机自检都盖掉 —— 屏幕"已经坏了"，还在画进度条就不像了。
        // 只有开着的屏才推进这段状态机（关着的屏本来就什么都不显示）。
        // 把"这台屏自己的刷新率"交给画布：调试棒里调过之后立刻生效
        canvas.setMainStepMs(te.getRefreshMs());
        // 【按距离降频】远处的屏在画面上只剩几十像素，20Hz 重画纯属浪费 ——
        // x/y/z 是"相对摄像机"的坐标，直接算距离，不必再查 RenderManager。
        // 20 格外降一半、48 格外降到 1/4；距离近时系数恒为 1，凑近读数不受影响。
        double distSq = x * x + y * y + z * z;
        canvas.setDistanceFactor(distSq > 2304.0D ? 4 : distSq > 400.0D ? 2 : 1);
        canvas.render(powered ? te.clientBootElapsedMs() : -1L, powered,
                te.getData(), te.getEvents(), page,
                powered ? te.clientFaultElapsedMs() : -1L);
        canvas.uploadIfDirty(System.currentTimeMillis());

        EnumFacing facing = state.getValue(BlockDfcScreen.FACING);
        float tilt = ScreenStructure.tiltDegrees(te.getTilt());

        // 把原点从"part 0 的方块角"搬到整个面板的几何中心 ——
        // 偏移量由 ScreenStructure 统一给出，和 partPos 用的是同一套坐标约定。
        double[] anchor = ScreenStructure.anchor(facing);

        GlStateManager.pushMatrix();
        GlStateManager.pushAttrib();

        GlStateManager.translate(x + anchor[0], y + anchor[1], z + anchor[2]);
        GlStateManager.rotate(ScreenStructure.yawOf(facing), 0.0F, 1.0F, 0.0F);

        // 【v5.9.2 修】吊架永远固定在原地，贴着天花板；
        // 屏幕只绕**自己的上沿**（y = OY，正好在铰链梁里）下倾 —— 顶边不离开吊架，
        // 不会出现"吊架飘在天花板上、屏幕在下面斜躺着"的脱节。
        // 旧版有一句 translate(0,0,-HH*sinθ) 想把屏整体往前推，结果把吊架也一起推离了
        // 天花板，还让 60° 的屏伸出两块多格，看起来像一块平躺的大板子。
        drawHanger();

        // 屏幕绕**上沿**（铰链轴 y = OY）下倾。负号是关键 —— 见 ScreenStructure.rotateX 的说明：
        // rotate(+tilt) 会让屏幕仰望天花板，站在下面的玩家只能看到背壳。
        GlStateManager.translate(0.0F, OY, 0.0F);
        GlStateManager.rotate(-tilt, 1.0F, 0.0F, 0.0F);
        GlStateManager.translate(0.0F, -OY, 0.0F);

        drawShell(powered);
        drawPanel(canvas);

        GlStateManager.popAttrib();
        GlStateManager.popMatrix();
    }

    // ==================== 吊架 ====================

    /**
     * 吊装支架（v5.9.4 重做）：整条天花板安装板 + 三个吊臂 + 整条包住屏顶的铰链横梁。
     *
     * <p>横梁前后都包住面板上沿（z -0.080..+0.082，y OY-0.055..OY+0.040），
     * 旋转轴 y = OY 正好在梁内 —— 无论倾角多少，屏顶都藏在横梁里，不会露缝/悬空。</p>
     *
     * <p>面板顶部 y = +OY（1.38）比天花板（HH=1.5）低 0.12 格，这段由吊臂填充；
     * 所有几何 y 在 OY-0.062..HH+0.002 之间，不会插进天花板。</p>
     */
    private void drawHanger() {
        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();

        GlStateManager.disableTexture2D();
        GlStateManager.disableLighting();
        GlStateManager.disableBlend();
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);

        // 【v5.9.4 吊装结构重做】旧版是"中间一小段铰链梁 + 两根细杆"，只盖住屏顶 43% 的宽度，
        // 从下面/侧面看屏顶两边悬空、中间一颗小方块，像零件散架。
        // 现在做成完整的吊装横梁：整条包住屏顶的铰链横梁 + 三个吊臂 + 贴天花板的整条安装板。

        // 1) 整条铰链横梁：包住面板上沿（前后都包，旋转轴藏在梁里 → 任何倾角都不露缝）
        box(buf, -1.46F, OY - 0.055F, -0.080F, 1.46F, OY + 0.040F, 0.082F, C_MOUNT);
        // 横梁正面的亮色棱线 + 下沿暗线（做出金属横梁的层次）
        box(buf, -1.42F, OY - 0.044F, -0.0825F, 1.42F, OY - 0.032F, -0.079F, C_HI);
        box(buf, -1.42F, OY - 0.055F, -0.082F, 1.42F, OY - 0.048F, 0.080F, C_ARM);
        // 横梁两端端盖（稍粗一圈）
        box(buf, -1.52F, OY - 0.062F, -0.086F, -1.46F, OY + 0.048F, 0.088F, C_HINGE);
        box(buf, 1.46F, OY - 0.062F, -0.086F, 1.52F, OY + 0.048F, 0.088F, C_HINGE);

        // 2) 三个吊臂：左 / 中 / 右，把横梁吊到天花板安装板
        for (int i = -1; i <= 1; i++) {
            float ax = i * 1.18F;
            box(buf, ax - 0.065F, OY + 0.035F, -0.052F, ax + 0.065F, HH - 0.026F, 0.070F, C_ARM);
            // 吊臂前棱高光
            box(buf, ax - 0.016F, OY + 0.035F, -0.055F, ax + 0.016F, HH - 0.026F, -0.050F, C_HINGE);
        }

        // 3) 天花板安装板：整条贴着天花板下表面（y 到 HH 为止，不插进天花板）
        box(buf, -1.55F, HH - 0.030F, -0.110F, 1.55F, HH + 0.002F, 0.170F, C_MOUNT);
        box(buf, -1.50F, HH - 0.036F, -0.080F, 1.50F, HH - 0.028F, 0.140F, C_HINGE);
        // 安装板前沿一条细高光
        box(buf, -1.52F, HH - 0.026F, -0.112F, 1.52F, HH - 0.016F, -0.108F, C_HI);
        // 安装板上的四颗螺栓
        for (int i = -1; i <= 1; i += 2) {
            box(buf, i * 1.36F - 0.035F, HH - 0.058F, -0.060F, i * 1.36F + 0.035F, HH - 0.030F, 0.010F, C_HINGE);
            box(buf, i * 0.60F - 0.035F, HH - 0.058F, -0.060F, i * 0.60F + 0.035F, HH - 0.030F, 0.010F, C_HINGE);
        }

        tess.draw();
    }

    // ==================== 外壳 ====================

    /**
     * 薄板机身：主体背壳 + 背部中央电子仓 + 前框四边 + 顶部高光棱 + 电源灯 + 黑玻璃衬底。
     * 每层 z 严格错开（≥0.002），不存在共面闪烁；机身是闭合的，没有"内腔"可看穿。
     */
    private void drawShell(boolean powered) {
        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();

        GlStateManager.disableTexture2D();
        GlStateManager.disableLighting();
        GlStateManager.disableBlend();
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);

        // 1) 实心机身：一整块闭合金属体（四个侧面、顶面、底面都是同一个颜色 → 厚度可见、没有夹层感）
        box(buf, -OX, -OY, Z_CORE_F, OX, OY, Z_BODY_B, C_FRAME);

        // 2) 窄前框四边（比机身前面再向前 0.01，屏幕嵌在框里）
        float ix = OX - BEZEL;
        float iy = OY - BEZEL;
        box(buf, -OX, -OY, Z_FRAME_F, OX, -iy, Z_CORE_F, C_FRAME);   // 下
        box(buf, -OX, iy, Z_FRAME_F, OX, OY, Z_CORE_F, C_FRAME);     // 上
        box(buf, -OX, -iy, Z_FRAME_F, -ix, iy, Z_CORE_F, C_FRAME);   // 左
        box(buf, ix, -iy, Z_FRAME_F, OX, iy, Z_CORE_F, C_FRAME);     // 右
        // 前框内沿暗缝（四边各一条，做出"屏幕嵌在框里"的层差）
        float k = 0.006F;
        box(buf, -ix - k, -iy - k, Z_FRAME_F - 0.0015F, ix + k, -iy, Z_FRAME_F + 0.004F, C_FRAME_DARK);
        box(buf, -ix - k, iy, Z_FRAME_F - 0.0015F, ix + k, iy + k, Z_FRAME_F + 0.004F, C_FRAME_DARK);
        box(buf, -ix - k, -iy, Z_FRAME_F - 0.0015F, -ix, iy, Z_FRAME_F + 0.004F, C_FRAME_DARK);
        box(buf, ix, -iy, Z_FRAME_F - 0.0015F, ix + k, iy, Z_FRAME_F + 0.004F, C_FRAME_DARK);

        // 3) 黑玻璃衬底：填满屏幕后方（比可视区大 0.004），把屏幕与机身隔开
        box(buf, -ix - 0.004F, -iy - 0.004F, Z_GLASS + 0.002F,
                ix + 0.004F, iy + 0.004F, Z_CORE_F, C_GLASS);

        // 4) 顶部高光棱线（一条细亮边，让平直的顶边有金属倒角的层次）
        box(buf, -OX + 0.012F, OY - 0.012F, Z_FRAME_F - 0.0018F, OX - 0.012F, OY - 0.003F,
                Z_FRAME_F + 0.001F, C_HI);

        // 5) 电源指示灯（下边框右侧，一颗小灯：开机青蓝 / 关机暗红）
        float ledX = ix - 0.16F;
        float ledY = -OY + 0.034F;
        box(buf, ledX, ledY, Z_FRAME_F - 0.002F, ledX + 0.050F, ledY + 0.018F,
                Z_FRAME_F + 0.001F, powered ? C_LED_ON : C_LED_OFF);

        // 6) 背部内嵌背板（四周留一圈金属边），深色，与机身形成层次
        float m = 0.040F;
        box(buf, -OX + m, -OY + m, Z_BODY_B, OX - m, OY - m, Z_BACK_P, C_BACK);

        // 7) 背部中央电子仓 + 散热槽
        float bx = OX * 0.52F;
        float by = OY * 0.46F;
        box(buf, -bx, -by, Z_BACK_P, bx, by, Z_BUMP_B, C_BUMP);
        for (int i = 0; i < 4; i++) {
            float yy = -0.32F + i * 0.20F;
            box(buf, -bx * 0.74F, yy, Z_BUMP_B, bx * 0.74F, yy + 0.030F, Z_BUMP_B + 0.0015F, C_SLOT);
        }

        tess.draw();
    }

    // ==================== 屏幕 ====================

    private void drawPanel(ScreenCanvas canvas) {
        if (canvas.texture() == null) {
            return;
        }
        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();

        float x0 = -(OX - BEZEL);
        float x1 = OX - BEZEL;
        float y0 = -(OY - BEZEL);
        float y1 = OY - BEZEL;
        float zf = Z_GLASS;   // 嵌在前框之内、黑玻璃之前（前框 -0.070，玻璃 -0.065）

        GlStateManager.enableTexture2D();
        // 屏幕是自发光的：关掉光照，让面板在暗处也清清楚楚
        GlStateManager.disableLighting();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ZERO);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        // 【必须先回到 0 号纹理单元】见 ScreenCanvas.uploadIfDirty 里的说明：
        // 活动单元被其他 mod 切走时，这里会把纹理绑到错误单元，
        // quad 实际采样的仍是 0 号单元上的旧纹理（通常是地形图集）。
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GlStateManager.bindTexture(canvas.texture().getGlTextureId());

        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX_COLOR);

        // -Z 面朝外（正面）。顶点顺序照抄 ModelBox 的 NORTH 面，
        // 保证背面剔除不会把屏幕本身剔掉。
        //
        // UV 一律从 ScreenStructure.panelUv() 取，不要在这里写死 ——
        // u 的方向是反的（本地 +x 落在观察者左手边），写死很容易又改成镜像的。
        // 详见该方法上的说明。
        float[] uv = ScreenStructure.panelUv();
        float ux0 = uv[0];
        float ux1 = uv[1];
        float vy0 = uv[2];
        float vy1 = uv[3];
        buf.pos(x1, y0, zf).tex(ux1, vy0).color(1.0F, 1.0F, 1.0F, 1.0F).endVertex();
        buf.pos(x0, y0, zf).tex(ux0, vy0).color(1.0F, 1.0F, 1.0F, 1.0F).endVertex();
        buf.pos(x0, y1, zf).tex(ux0, vy1).color(1.0F, 1.0F, 1.0F, 1.0F).endVertex();
        buf.pos(x1, y1, zf).tex(ux1, vy1).color(1.0F, 1.0F, 1.0F, 1.0F).endVertex();

        tess.draw();

        GlStateManager.disableBlend();
        GlStateManager.enableLighting();
    }

    // ==================== 几何原语 ====================

    /**
     * 画一个长方体（6 个面）。
     * 顶点顺序与顶点绕向照抄原版 ModelBox：从外面看是逆时针，
     * 顺序写反的话这个面会被背面剔除吃掉 —— 症状是"从某个角度能看穿方块"。
     */
    private static void box(BufferBuilder buf, float x0, float y0, float z0,
                            float x1, float y1, float z1, int argb) {
        float a = ((argb >>> 24) & 255) / 255.0F;
        float r = ((argb >> 16) & 255) / 255.0F;
        float g = ((argb >> 8) & 255) / 255.0F;
        float b = (argb & 255) / 255.0F;

        // -Z
        v(buf, x1, y0, z0, r, g, b, a); v(buf, x0, y0, z0, r, g, b, a);
        v(buf, x0, y1, z0, r, g, b, a); v(buf, x1, y1, z0, r, g, b, a);
        // +Z
        v(buf, x0, y0, z1, r, g, b, a); v(buf, x1, y0, z1, r, g, b, a);
        v(buf, x1, y1, z1, r, g, b, a); v(buf, x0, y1, z1, r, g, b, a);
        // -X
        v(buf, x0, y0, z0, r, g, b, a); v(buf, x0, y0, z1, r, g, b, a);
        v(buf, x0, y1, z1, r, g, b, a); v(buf, x0, y1, z0, r, g, b, a);
        // +X
        v(buf, x1, y0, z1, r, g, b, a); v(buf, x1, y0, z0, r, g, b, a);
        v(buf, x1, y1, z0, r, g, b, a); v(buf, x1, y1, z1, r, g, b, a);
        // -Y（v5.9.6 修：原先顶/底面绕序写反，从上方看顶面被背面剔除 → 像"空了一块"）
        v(buf, x0, y0, z0, r, g, b, a); v(buf, x1, y0, z0, r, g, b, a);
        v(buf, x1, y0, z1, r, g, b, a); v(buf, x0, y0, z1, r, g, b, a);
        // +Y
        v(buf, x0, y1, z1, r, g, b, a); v(buf, x1, y1, z1, r, g, b, a);
        v(buf, x1, y1, z0, r, g, b, a); v(buf, x0, y1, z0, r, g, b, a);
    }

    private static void v(BufferBuilder buf, float x, float y, float z,
                          float r, float g, float b, float a) {
        buf.pos(x, y, z).color(r, g, b, a).endVertex();
    }
}
