package com.jiezhimod.client.render;

import com.jiezhimod.JiezhiMod;
import com.jiezhimod.block.BlockAlarmLight;
import com.jiezhimod.block.TileAlarmLight;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.Vec3i;
import org.lwjgl.opengl.GL11;

/**
 * 旋转警示灯的渲染器（v4.5）—— 底座 + 旋转灯芯 + 圆灯罩 + 扫出去的光锥 + 落点光斑。
 *
 * <h3>为什么不给方块贴图</h3>
 * 16×16 的像素材质画圆只能得到锯齿圈，而需求是「完美的圆」。所以这里<b>全部现画几何</b>：
 * 圆柱按 {@link #SIDES} 边形细分，{@link #SIDES}=48 时一格宽度上是 48 段，
 * 肉眼已经完全看不出折线。
 *
 * <h3>光效去哪儿了（v4.15 定案）</h3>
 * 1.12.2 的原版方块光只有亮度、没有颜色（见 {@code RingGlowRenderer} 的说明），
 * 所以「一束光扫过墙面、把墙照出颜色」这件事不可能靠 {@code getLightValue} 做出来。
 *
 * <p>历史上这里前后画过三层东西，现在<b>全部移除</b>，只留灯体本身：</p>
 * <ul>
 *   <li>v4.8 的 3D 体积光柱 —— 真实警示灯在空气里看不见光束，删；</li>
 *   <li>v4.10 的网格射线光斑 —— 会穿模；</li>
 *   <li>v4.11~4.14 的 {@code drawGroundSpot} 面片光斑 —— 和屏幕空间聚光灯（SSS）
 *       叠在一起时会出现「柔和光照 + 一圈生硬红圈」，所以 v4.15 直接删掉。</li>
 * </ul>
 *
 * <p>现在真正的光照由 {@code DepthDebugPass} 的屏幕空间聚光灯负责，
 * 方向唯一来源是 {@link #beamWorldDir}。本类只负责画出灯的外壳、反光板与灯罩。</p>
 *
 * <h3>朝向怎么处理</h3>
 * 不依赖 {@code GlStateManager.rotate} 的欧拉角顺序，而是先算一组正交基
 * （灯轴 {@code axis} + 两个径向 {@code u/v}），所有局部坐标一律
 * {@code world = axis*y + u*x + v*z} 变换。反光板和光锥共用同一组基，
 * 不会出现「锥体朝东、影子朝西」这种对不上的情况。
 */
public class RenderAlarmLight extends TileEntitySpecialRenderer<TileAlarmLight> {

    /** 圆周细分段数。32 已经看不出多边形，48 更稳（一格 48 段） */
    private static final int SIDES = 48;
    /**
     * 光束起点在灯轴上的位置（±0.5 = 方块的进出两个面）。
     *
     * <p>★ v4.17：从 {@code -0.02}（几乎就是方块几何中心）改成 {@code +0.5}。
     * 挂壁安装时，灯体中心离墙面只有半格，光锥等于从灯罩<b>内部</b>点亮，
     * 打出去的光斑会整体偏向墙里一侧；推到灯口外面的那一面之后，光才真正
     * "从灯的侧面射出"。顺带好处：射线起点不再落在方块内部，
     * {@code rayTraceBlocks} 第一次命中不会再是灯自己。</p>
     */
    private static final double BEAM_ORIGIN_Y = 0.5D;
    /**
     * 抬离径向平面的角度（度）：-5 = 微微朝下，平地上放也能扫到地面。
     *
     * <p>★ <b>只对 {@link LightType#FLOOR} 生效</b>。挂壁 / 吊装各走自己的分支，
     * 这条完全不参与 —— 详见 {@link LightType}。</p>
     */
    private static final double BEAM_PITCH = -5.0D;
    /**
     * 光轴上再额外下压的分量（单位向量系），让光束几格内就落到地面而不是平飞。
     *
     * <p>同上，<b>只对立杆生效</b>。</p>
     */
    static final double BEAM_DROP = 0.20D;

    /** 墙面平面内的"向下"切向：{@code V = (0,-1,0)}，挂壁画圆的下垂基准 */
    private static final Vec3d WALL_DOWN = new Vec3d(0.0D, -1.0D, 0.0D);

    /** v5.5.9 排查日志：挂壁方向日志的节流计数（每 10 次调用打一行） */
    private static int wallLogCount;

    /**
     * 吊装（{@link LightType#CEILING}）光束的径向倾斜量 —— <b>必须是 0</b>。
     *
     * <h3>★★ v5.0.0：从 0.45 改为 0（吊顶灯只许垂直向下）</h3>
     * v5.0.0-beta 用 0.45 的径向倾斜让吊装灯"看得出在转"，但那是<b>探照灯</b>的行为，
     * 不是吊灯：吊在天花板上的灯就该把光往脚下倒，光斑是灯正下方的一个圆。
     *
     * <p>而且 0.45 会带来一个更实际的问题：吊装灯几乎总是装在<b>走道正上方</b>，
     * 斜出去的光一半打在墙面、一半打在旁边的机器上，玩家看到的是"灯在乱晃"。
     * 垂直向下 + 45°/75° 的宽锥已经足以覆盖整片地面，不需要任何横向分量。</p>
     *
     * <p>留这个常量（而不是直接删掉那一乘项）是为了让公式三支保持同构：
     * 想调回一点点扫描感只改这一个数，读代码的人也不用重新推导。</p>
     */
    static final double CEILING_RADIAL = 0.0D;

    private static final int BASE_RGB = 0x2E3338;
    private static final int RIM_RGB = 0x4A525A;

    @Override
    public void render(TileAlarmLight te, double x, double y, double z, float partialTicks,
                       int destroyStage, float alpha) {
        if (te == null || te.getWorld() == null) {
            return;
        }
        IBlockState state = te.getWorld().getBlockState(te.getPos());
        if (!(state.getBlock() instanceof BlockAlarmLight)) {
            return;
        }
        EnumFacing facing = state.getValue(BlockAlarmLight.FACING);
        boolean on = state.getValue(BlockAlarmLight.ON).booleanValue();
        // ★ v5.7.1：关灯停转 —— 灭灯时灯片固定在一个角度，不再空转。
        //   （旧版无论开关都在算角度，灭灯时罩子里还有东西在慢慢转，很滑稽）
        float spin = on ? te.angleDeg(partialTicks) : 0.0F;
        int rgb = te.config().color & 0xFFFFFF;

        // 正交基：axis = 灯口朝外；u/v 是垂直于轴的两个径向
        // 1.12.2 的 EnumFacing 是 getFrontOffsetX/Y/Z（getXOffset 是 1.13+ 的名字），
        // 直接用 getDirectionVec() 取 Vec3i 更省事
        Vec3i n = facing.getDirectionVec();
        Vec3d axis = new Vec3d(n.getX(), n.getY(), n.getZ());
        Vec3d u = perpendicular(axis);
        Vec3d v = axis.crossProduct(u);

        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();

        boolean cullWasOn = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        // 光照开关也要原样还回去：TESR 通常跑在 disableLighting 状态，
        // 无条件 enableLighting 会让后面渲染的东西突然变暗（或变亮）
        boolean lightingWasOn = GL11.glIsEnabled(GL11.GL_LIGHTING);

        GlStateManager.pushMatrix();
        // ★★★ v5.7.1：整个模型的原点必须是<b>方块几何中心</b> {@code (0.5, 0.5, 0.5)}，
        // 之后所有几何都用"以中心为原点"的局部坐标（±0.5 = 方块两个面）。
        // 这里少加或多加任何一个 0.5 都会让整盏灯偏半格 —— 之前看着"严重偏移"就是
        // 灯片只有一条单臂、视觉重心全甩在一侧，矩阵本身是对的（见 blade() 的对称化）。
        GlStateManager.translate(x + 0.5D, y + 0.5D, z + 0.5D);
        GlStateManager.disableTexture2D();
        GlStateManager.disableLighting();
        GlStateManager.enableBlend();
        GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA,
                GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
        GlStateManager.disableCull();

        // ---------- 1) 厚重底座（v5.7.0：高 0.2、半径 0.40，关灯也画） ----------
        // 局部坐标里 y = -0.5 是方块底面，所以 0.2 高的底座占 -0.50 .. -0.30。
        // ★ 底座是"实体"，不依赖 on：关灯时灯也是完整的一台机器，不能只剩空气。
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
        cylinder(buf, axis, u, v, -0.50D, -0.30D, 0.40D, 0.40D, BASE_RGB, 1.0F, true, false);
        // 顶沿一圈略亮的倒角（只画侧壁、不封盖，且比顶面低 0.01 —— 共面的圆盘会 z-fighting）
        cylinder(buf, axis, u, v, -0.34D, -0.31D, 0.415D, 0.415D, RIM_RGB, 1.0F, false, false);
        tess.draw();

        // ---------- 2) 灯芯（v5.7.1：半径 0.16、高 0.12 的发光圆台，坐在底座上） ----------
        // 局部 -0.30 .. -0.18，正好坐在底座顶面上。
        // ★ 亮度来源说明：TESR 全程 disableLighting + 无纹理的 POSITION_COLOR 管线，
        //   lightmap（240）在这条管线上根本不参与顶点调制 —— 调 setLightmapTextureCoords
        //   只是写一个没人采样的纹理坐标。所以"满亮度"直接体现为颜色：开灯 = 灯色冲白 25%，
        //   关灯 = 0x333333。想要更亮只改这个 mix 比例，别去动 lightmap。
        int coreColor = on ? mix(rgb, 0xFFFFFF, 0.25F) : 0x333333;
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
        // 底盖不画：它和底座顶面完全共面，会 z-fighting；反正也被挡住看不见
        cylinder(buf, axis, u, v, -0.30D, -0.18D, 0.16D, 0.16D, coreColor, 1.0F, true, false);
        tess.draw();

        // ---------- 3) 灯片（v5.7.0：单叶片，但做厚做矮，嵌在底座上方） ----------
        // 轴向 -0.20 .. -0.05（高 0.15）、厚 0.06、半径到 0.28 —— 不再是悬空的一张薄纸。
        // ★ 同样关灯也画：灭灯时是深灰实体，扫一眼就能看出"罩子里有东西在转"。
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
        // ★ v5.7.1：+90° —— 让灯片的<b>扁面</b>正对光射出的方向（径向），
        //   长边横在切向上。这样转起来的观感是"一片挡板在扫"，而不是"一根棍在晃"。
        blade(buf, axis, u, v, Math.toRadians(spin + 90.0D), on ? rgb : 0x5A6068, on);
        tess.draw();

        // ---------- 4) 灯罩（v5.7.0：整体缩小，alpha 0.10） ----------
        // y -0.32 .. 0.02、半径 0.30→0.27，刚好罩住灯片，不再是一只"大玻璃桶"。
        // 只有罩子不写深度：半透明面片写深度会把后面画的几何挡掉。
        GlStateManager.depthMask(false);
        float glassAlpha = 0.10F;
        int glass = on ? mix(rgb, 0xFFFFFF, 0.62F) : 0xB8C2CC;
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
        cylinder(buf, axis, u, v, -0.32D, 0.02D, 0.30D, 0.27D, glass, glassAlpha, true, false);
        // 顶盖：一圈略亮的边，让"圆"的轮廓在亮处也看得见
        cylinder(buf, axis, u, v, 0.02D, 0.045D, 0.27D, 0.22D, mix(glass, 0xFFFFFF, 0.35F),
                glassAlpha + 0.05F, true, false);
        tess.draw();

        // ---------- 4) 3D 体积光柱：v4.8 废弃，v4.10 连同 beamCuts/emitCone 一并删除 ----------
        // 真实警示灯在空气里看不到光束（没开光影体积雾时），光只出现在被打亮的表面上。

        GlStateManager.popMatrix();

        // 恢复
        // v5.0：不再改 lightmap，所以这里也不需要写回
        GlStateManager.depthMask(depthMask);
        if (cullWasOn) {
            GlStateManager.enableCull();
        }
        GlStateManager.disableBlend();
        if (lightingWasOn) {
            GlStateManager.enableLighting();
        }
        GlStateManager.enableTexture2D();
    }

    // ==================== 几何 ====================

    /** 与 axis 垂直的单位向量（挑一个和它不平行的参考轴叉乘） */
    static Vec3d perpendicular(Vec3d axis) {
        Vec3d ref = Math.abs(axis.y) < 0.9D ? new Vec3d(0, 1, 0) : new Vec3d(1, 0, 0);
        Vec3d p = axis.crossProduct(ref);
        double len = p.lengthVector();
        return len < 1.0E-6D ? new Vec3d(1, 0, 0) : p.scale(1.0D / len);
    }

    /** 局部 (x, y, z) → 世界偏移；y 沿灯轴，x/z 是径向 */
    static Vec3d local(Vec3d axis, Vec3d u, Vec3d v, double lx, double ly, double lz) {
        return new Vec3d(
                axis.x * ly + u.x * lx + v.x * lz,
                axis.y * ly + u.y * lx + v.y * lz,
                axis.z * ly + u.z * lx + v.z * lz);
    }

    private static void vertex(BufferBuilder buf, Vec3d axis, Vec3d u, Vec3d v,
                               double lx, double ly, double lz, int rgb, float a) {
        Vec3d p = local(axis, u, v, lx, ly, lz);
        buf.pos(p.x, p.y, p.z)
                .color(((rgb >> 16) & 0xFF) / 255.0F, ((rgb >> 8) & 0xFF) / 255.0F,
                        (rgb & 0xFF) / 255.0F, a)
                .endVertex();
    }

    /** 圆台侧面（r0→r1），可选上下盖 */
    private static void cylinder(BufferBuilder buf, Vec3d axis, Vec3d u, Vec3d v,
                                 double y0, double y1, double r0, double r1,
                                 int rgb, float a, boolean capTop, boolean capBottom) {
        for (int i = 0; i < SIDES; i++) {
            double a0 = Math.PI * 2.0D * i / SIDES;
            double a1 = Math.PI * 2.0D * (i + 1) / SIDES;
            double x0 = Math.cos(a0);
            double z0 = Math.sin(a0);
            double x1 = Math.cos(a1);
            double z1 = Math.sin(a1);
            vertex(buf, axis, u, v, x0 * r0, y0, z0 * r0, rgb, a);
            vertex(buf, axis, u, v, x1 * r0, y0, z1 * r0, rgb, a);
            vertex(buf, axis, u, v, x1 * r1, y1, z1 * r1, rgb, a);
            vertex(buf, axis, u, v, x0 * r1, y1, z0 * r1, rgb, a);
        }
        if (capTop) {
            cap(buf, axis, u, v, y1, r1, rgb, a, true);
        }
        if (capBottom) {
            cap(buf, axis, u, v, y0, r0, rgb, a, false);
        }
    }

    /** 圆面（扇形拼） */
    private static void cap(BufferBuilder buf, Vec3d axis, Vec3d u, Vec3d v,
                            double y, double r, int rgb, float a, boolean up) {
        for (int i = 0; i < SIDES; i++) {
            double a0 = Math.PI * 2.0D * i / SIDES;
            double a1 = Math.PI * 2.0D * (i + 1) / SIDES;
            vertex(buf, axis, u, v, 0, y, 0, rgb, a);
            vertex(buf, axis, u, v, Math.cos(a0) * r, y, Math.sin(a0) * r, rgb, a);
            vertex(buf, axis, u, v, Math.cos(a1) * r, y, Math.sin(a1) * r, rgb, a);
            vertex(buf, axis, u, v, 0, y, 0, rgb, a);
        }
    }

    /**
     * 灯罩里<b>唯一</b>的旋转灯片（v5.7.1：关于轴心对称的厚长条）。
     *
     * <h3>为什么不是原来那对反光板</h3>
     * v4.5 用的是两块 180° 对置、宽 0.14、半径到 0.30 的大平板。它们在灯罩里几乎
     * 占满整个内腔，玩家看到的是"两个三角形在转"，而且亮面把整个罩子映成一片色。
     *
     * <h3>v5.7.1 的尺寸（局部坐标，y 沿灯轴、rr 沿切向、tt 是厚度）</h3>
     * 轴向 {@code -0.19 .. -0.03}（高 0.16，底边埋进灯芯 0.01）、
     * 厚 0.05、切向 {@code ±0.245} —— 一块<b>绕轴心对称</b>的长条。
     * 对称是关键：单臂版本会让整盏灯的视觉重心偏到一边，看着像"模型偏移了"。
     *
     * @param rad 当前转角（弧度），绕灯轴；渲染时额外 +90° 让扁面朝外
     * @param rgb 底色（开灯 = 灯色，关灯 = 深灰）
     * @param lit 开灯时亮面冲白，关灯时整体压暗 —— 灭灯也要一眼看得出"罩子里有东西"
     */
    private static void blade(BufferBuilder buf, Vec3d axis, Vec3d u, Vec3d v,
                              double rad, int rgb, boolean lit) {
        double cs = Math.cos(rad);
        double sn = Math.sin(rad);
        // ★ v5.7.1：改成<b>关于轴心对称</b>的长条（两端 ±rXxx），不再是单臂。
        //   单臂时整盏灯的视觉重心全甩在一边，站在旁边看就像"灯片跑到方块外面去了"。
        //   对称长条的几何中心严格落在灯轴上 ⇒ 无论转到哪个角度都是居中的。
        double rInBot = -0.245D;   // 长边（切向）两端
        double rOutBot = 0.245D;
        double rInTop = -0.205D;
        double rOutTop = 0.205D;
        double yLow = -0.19D;   // 往下埋 0.01 进灯芯：贴着灯芯顶面的共面片会 z-fighting
        double yHigh = -0.03D;
        double ht = 0.025D;     // 半厚 → 整片厚 0.05

        int face = lit ? mix(rgb, 0xFFFFFF, 0.30F) : mix(rgb, 0x000000, 0.10F);
        int edge = lit ? mix(rgb, 0x000000, 0.25F) : mix(rgb, 0x000000, 0.35F);

        // 8 个角：(径向, 轴向, 厚度)
        double[][] p = {
                {rInBot, yLow, -ht}, {rOutBot, yLow, -ht}, {rOutTop, yHigh, -ht}, {rInTop, yHigh, -ht},
                {rInBot, yLow, ht}, {rOutBot, yLow, ht}, {rOutTop, yHigh, ht}, {rInTop, yHigh, ht}
        };
        quad(buf, axis, u, v, cs, sn, p[0], p[1], p[2], p[3], face);  // 正面
        quad(buf, axis, u, v, cs, sn, p[4], p[5], p[6], p[7], face);  // 背面
        quad(buf, axis, u, v, cs, sn, p[0], p[1], p[5], p[4], edge);  // 底边
        quad(buf, axis, u, v, cs, sn, p[3], p[2], p[6], p[7], edge);  // 顶边
        quad(buf, axis, u, v, cs, sn, p[0], p[3], p[7], p[4], edge);  // 内侧
        quad(buf, axis, u, v, cs, sn, p[1], p[2], p[6], p[5], edge);  // 外缘
    }

    /** 叶片上的一个面（四个角按顺序给，双面渲染所以绕序无所谓） */
    private static void quad(BufferBuilder buf, Vec3d axis, Vec3d u, Vec3d v,
                             double cs, double sn, double[] a, double[] b, double[] c, double[] d,
                             int rgb) {
        bladeVertex(buf, axis, u, v, cs, sn, a[0], a[1], a[2], rgb);
        bladeVertex(buf, axis, u, v, cs, sn, b[0], b[1], b[2], rgb);
        bladeVertex(buf, axis, u, v, cs, sn, c[0], c[1], c[2], rgb);
        bladeVertex(buf, axis, u, v, cs, sn, d[0], d[1], d[2], rgb);
    }

    /**
     * 叶片的局部坐标换算：径向 = {@code (cos, 0, sin)}、厚度 = {@code (-sin, 0, cos)}，
     * 都落在灯轴的两个径向基 {@code u/v} 张成的平面里。
     */
    private static void bladeVertex(BufferBuilder buf, Vec3d axis, Vec3d u, Vec3d v,
                                    double cs, double sn, double rr, double yy, double tt,
                                    int rgb) {
        double lx = rr * cs - tt * sn;
        double lz = rr * sn + tt * cs;
        vertex(buf, axis, u, v, lx, yy, lz, rgb, 1.0F);
    }

    /**
     * 径向平面里的单位朝向量：{@code u·cos(spin) + v·sin(spin)}。
     *
     * <p>{@code angleDeg} 就是灯芯转到的角度。立杆时 {@code u/v} 组成水平面，
     * 于是这一项把光束在<b>水平面</b>里扫 —— 真实旋转警示灯的样子。</p>
     */
    private static Vec3d radialUnit(Vec3d u, Vec3d v, double angleDeg) {
        double spin = Math.toRadians(angleDeg);
        return u.scale(Math.cos(spin)).add(v.scale(Math.sin(spin)));
    }

    /** 取一个向量的水平分量并单位化；退化时兜底 {@code (0,0,1)} */    private static Vec3d horizontal(Vec3d v) {
        Vec3d flat = new Vec3d(v.x, 0.0D, v.z);
        double len = flat.lengthVector();
        if (len < 1.0E-6D) {
            return new Vec3d(0.0D, 0.0D, 1.0D);
        }
        return flat.scale(1.0D / len);
    }

    /** 光束起点（世界坐标）：灯体中心沿轴内缩一点点，光从灯罩侧面射出 */
    static Vec3d beamMouth(BlockPos pos, Vec3d axis) {
        return new Vec3d(pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D)
                .add(axis.scale(BEAM_ORIGIN_Y));
    }

    /**
     * 光束在世界系里的方向（已归一化）—— <b>屏幕空间光照的唯一方向真源</b>。
     *
     * <p>★★ 以前光斑贴片和光照各写一遍的时候，只要有一边改了 pitch 或压角，
     * 就会出现"光斑在左、光照在右"，而且因为两边看起来都"像是有光"、极难定位。
     * 现在整个 mod 只有这里算一次，{@code AlarmSpotlights} 直接拿来用。</p>
     *
     * <h3>v5.0.0：按 {@link LightType} 三分支（不再"先算通用式再局部打补丁"）</h3>
     * v4.x 的写法是"先用局部正交基算一个通用方向，挂壁时再特殊处理"，
     * 结果每次调参都在补丁之间互相踩。现在三种姿态各写一段，
     * 每段只有三五行，改一种不会波及另外两种：
     * <ul>
     *   <li><b>FLOOR</b>：径向扫描 + {@link #BEAM_PITCH} 抬离 + {@link #BEAM_DROP} 下压；</li>
     *   <li><b>CEILING</b>：<b>严格垂直向下</b>（{@code axis}），零横向扫描；</li>
     *   <li><b>WALL</b>：<b>单束完整贴墙圆环</b>（v5.5.9 回滚 5.4.8 公式）——
     *       {@code normalize(T·(R·cos) + V·(R·sin) − n·SEEP)}，圆心在灯口水平面上，
     *       sin 自然在 ±R 摆动 ⇒ 光斑有上有下。radius {@code 0.5}、SEEP {@code 0.2}。</li>
     * </ul>
     *
     * @param axis     灯口朝外的单位向量（{@code FACING}）
     * @param u        与 axis 垂直的径向基
     * @param v        {@code axis × u}，第二个径向基
     * @param angleDeg 灯芯当前转角（含 partialTicks 插值）
     */
    static Vec3d beamWorldDir(Vec3d axis, Vec3d u, Vec3d v, double angleDeg) {
        LightType type = LightType.classify(axis);
        Vec3d radial = radialUnit(u, v, angleDeg);
        switch (type) {
            case WALL: {
                // ★★★ v5.5.9：回滚到 5.4.8 的完美全圆公式 —— 完全取消 yOffset。
                //
                //   dir = normalize(T·(R·cos) + V·(R·sin) − n·SEEP)，V = WALL_DOWN = (0,-1,0)。
                //   sin 自然在 ±R 之间摆动 ⇒ 圆心在灯口水平面上，光斑有上有下。
                //   ★ v5.5.7 的教训： yOffset(0.75)/D(1.5) 的有效圆心 = 0.5（灯下），
                //     dir.y 恒为负 ⇒ 光束永远朝下 ⇒ 光斑只在下半圆、完全没有向上扫。
                //     只有圆心回到灯口（无 yOffset），dir.y 才能取到正值。
                //   ★ SEEP = 0.2 是法线分量（投影深度）：越小光斑越大（有效半径 ≈ R/SEEP = 2.5 格）、
                //     扫得越远；越大光斑越小越贴灯。别写 ≥ 0.5（贴脸）、也别写 0.1 以下（飞远）。
                //   ★ 裁剪平面已在 AlarmSpotlights.trace() 里对 WALL 整体停用（提前 return）。
                Vec3d n = horizontal(axis); // 墙面朝外（房间方向）
                Vec3d t = horizontal(u);    // 沿墙水平
                double ang = Math.toRadians(angleDeg);
                double radius = 0.5D;
                // 向内倾斜分量（投影深度）
                double WALL_NORMAL_SEEP = 0.2D;
                Vec3d targetOnWall = t.scale(radius * Math.cos(ang))
                        .add(WALL_DOWN.scale(radius * Math.sin(ang)));
                Vec3d unit = targetOnWall.subtract(n.scale(WALL_NORMAL_SEEP)).normalize();
                // ★ v5.5.9 排查日志 —— v5.6 封版：已停用（防刷屏）。
                //   需要排查时取消下面的注释即可；dir.y 的符号直接说明这束光
                //   朝上（正 = 光斑在灯上方）还是朝下（负）。
                // if ((++wallLogCount % 10) == 0) {
                //     JiezhiMod.warn("[SSS] 挂壁 ang={}° dir=({}, {}, {}) target=({}, {}, {}) R={} SEEP={}",
                //             String.format("%.1f", Double.valueOf(angleDeg)),
                //             String.format("%.3f", Double.valueOf(unit.x)),
                //             String.format("%.3f", Double.valueOf(unit.y)),
                //             String.format("%.3f", Double.valueOf(unit.z)),
                //             String.format("%.3f", Double.valueOf(targetOnWall.x)),
                //             String.format("%.3f", Double.valueOf(targetOnWall.y)),
                //             String.format("%.3f", Double.valueOf(targetOnWall.z)),
                //             String.format("%.2f", Double.valueOf(radius)),
                //             String.format("%.2f", Double.valueOf(WALL_NORMAL_SEEP)));
                // }
                return unit;
            }
            case CEILING: {
                // axis 指向正下方 ⇒ 光束就是"垂直向下"，不吃 angleDeg、不吃 pitch、不吃 drop。
                // CEILING_RADIAL 必须是 0（见常量说明），公式保留径向项只为三支同构。
                return axis.add(radial.scale(CEILING_RADIAL)).normalize();
            }
            case FLOOR:
            default: {
                // 原 v4.x 的通用式等价形式：axis 分量 = sin(pitch)（负 = 朝下），
                // 径向分量 = cos(pitch)。写成这样比走 local() 更好读，结果完全一致。
                double pitch = Math.toRadians(BEAM_PITCH);
                Vec3d dir = radial.scale(Math.cos(pitch)).add(axis.scale(Math.sin(pitch)));
                return new Vec3d(dir.x, dir.y - BEAM_DROP, dir.z).normalize();
            }
        }
    }
    /** 两个颜色按 t 混合（t=0 全 a，t=1 全 b） */
    private static int mix(int a, int b, float t) {
        int ar = (a >> 16) & 0xFF;
        int ag = (a >> 8) & 0xFF;
        int ab = a & 0xFF;
        int br = (b >> 16) & 0xFF;
        int bg = (b >> 8) & 0xFF;
        int bb = b & 0xFF;
        int r = (int) (ar + (br - ar) * t);
        int g = (int) (ag + (bg - ag) * t);
        int bl = (int) (ab + (bb - ab) * t);
        return (r << 16) | (g << 8) | bl;
    }
}
