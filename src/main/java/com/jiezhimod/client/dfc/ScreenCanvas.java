package com.jiezhimod.client.dfc;

import com.jiezhimod.JiezhiMod;
import com.jiezhimod.dfc.DfcFormat;
import com.jiezhimod.dfc.DfcSnapshot;
import com.jiezhimod.dfc.DfcWatch;
import com.jiezhimod.dfc.GraphHistory;
import com.jiezhimod.dfc.LabelLayout;
import com.jiezhimod.dfc.LaserInfo;
import com.jiezhimod.dfc.LaserLayout;
import com.jiezhimod.dfc.OverlayBanner;
import com.jiezhimod.dfc.ScreenLayout;
import com.jiezhimod.keypad.KeypadLayout;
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
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * 显示器画面 —— 用 AWT 把界面画到一张 BufferedImage 上，再喂给 GL 纹理。
 *
 * 【为什么用 AWT 画，而不是用 MC 的 FontRenderer 在 3D 里直接铺字】
 * 1. 3D 空间里画文字要保持朝向、要处理透视形变，且 MC 字体只有 1 种像素字形，
 *    做不出"液晶面板"的层次（不同字号的数值、进度条、圆环仪表）；
 * 2. 整屏一次性画成纹理后，渲染时只是一个 quad —— 十几个显示器同屏也不会掉帧；
 * 3. 数据刷新频率远低于帧率（0.2s 一次），CPU 绘制摊到每一帧几乎为零。
 *
 * 【字号必须走逻辑量纲 —— 这是"字太小"的根因】
 * 本类的绘制原语（rect/line/oval/text 的**位置**）全部是逻辑坐标，内部乘 SS 变物理。
 * 但早期版本的字号是**物理像素**（{@code mono(6)} 就是 6px），没乘 SS。
 * 于是 SS 从 2 提到 3 时，纹理密度涨了 50%、文字却一点没变 —— 相对缩小了 1.5 倍，
 * 在游戏里就是"字太小、糊成一团"。
 * 现在统一由 {@link #fCjk}/{@link #fMono} 系列把逻辑字号乘 SS，
 * 所有字号都可以照"逻辑像素"来理解（逻辑 10 号 ≈ 屏上 4.7 倍像素）。
 *
 * 【中文字体】等宽英文字体（Consolas 等）不含汉字，用它画中文会得到一排方块。
 * 中文一律走 {@link ScreenFonts#cjk}/{@link ScreenFonts#cjkBold}，
 * 数值/ASCII 才走等宽族 —— 两边混排是刻意的：数值保持终端等宽感，
 * 标签用中文，一眼能读懂每个数据是什么。
 */
@SideOnly(Side.CLIENT)
public final class ScreenCanvas {

    /** 逻辑布局尺寸 */
    private static final int LW = ScreenLayout.W;
    private static final int LH = ScreenLayout.H;
    /**
     * 超采样倍数。
     *
     * 2 倍（512x384）在游戏里其实**不够**：屏幕是 4x3 格，玩家在常见距离下
     * 面板会占到 700+ 像素宽，于是纹理被放大 1.4 倍左右，再叠加 GL_LINEAR 的
     * 双线性放大 —— 小字直接糊掉。提到 3 倍后纹理 768x576，
     * 与屏幕实际占用的像素数基本 1:1，放大模糊消失。
     * 上限只受显存限制：每块屏 768*576*4 ≈ 1.8MB，多屏场景也吃得消。
     */
    private static final int SS = 3;
    /** 实际纹理尺寸 */
    public static final int TEX_W = LW * SS;
    public static final int TEX_H = LH * SS;

    // ==================== 配色（深色液晶面板） ====================
    private static final int BG = 0xFF04070B;
    private static final int PANEL = 0xFF0B1219;
    private static final int LINE = 0xFF1C3648;
    private static final int TXT = 0xFFDCE8F0;
    private static final int TXT_DIM = 0xFF7E97A8;
    private static final int OK = 0xFF52E08A;
    private static final int WARN = 0xFFFFC13D;
    private static final int CRIT = 0xFFFF4B4B;
    private static final int CYAN = 0xFF48D6FF;
    private static final int ACCENT = 0xFFFF6BD6;
    /**
     * 圆盘上"潜在增益"指针的颜色。
     *
     * 【为什么单独一个色】圆盘的底色/刻度环是随崩溃程度变色的（绿→黄→红），
     * 指针如果也用这三个色就会和刻度环糊在一起，分不清"哪根是进度、哪根是指针"。
     * 淡金偏白，在深蓝面板和红/绿两种主题下都看得出来。
     */
    private static final int NEEDLE = 0xFFFFE9A8;

    // ==================== 折线图配色 ====================
    /**
     * 曲线页的两条线各一个色：温度暖橙、发电量青。
     *
     * 【为什么不用状态色（绿/黄/红）】这两条线画的是"历史形状"，
     * 已经持续了几十秒 —— 用报警色会让"十分钟前曾经过热"和"现在正在过热"
     * 长得一模一样。要表达当前状态，标题行的实时数值会变红/变黄。
     * 面积填充取同色的极低透明度，只用来把曲线下方的区域压暗一点，
     * 让两条曲线隔着网格也能分清谁在上。
     */
    private static final int TEMP_LINE = 0xFFFF9A4D;
    private static final int TEMP_FILL = 0x24FF9A4D;
    private static final int PWR_LINE = 0xFF48D6FF;
    private static final int PWR_FILL = 0x2048D6FF;
    /** 图表网格线（极淡的白，压在深底上刚好够分清格子） */
    private static final int GRID_LINE = 0x1AFFFFFF;
    /** 纵轴刻度文字 */
    private static final int AXIS_TXT = 0xFF44586B;
    /** 量程被抬高时，顶栏那个刻度值改成这个色（提醒"现在是自动放宽过的"） */
    private static final int AXIS_TXT_HI = 0xFFC79A4A;

    // ==================== 崩溃报警配色 ====================
    /**
     * 核心一开始崩溃（{@code collapsing > 0}），整块屏立刻切进"报警主题"：
     * 面板边框/分隔线转暗红、顶栏底色变深红、四边加一圈闪烁的红色描边，
     * 并且顶部中央闪一个 "!!"。中栏那个核心圆盘则**立刻变黄**。
     *
     * 【为什么边框和文字要分开两档红】纯红文字在深色底上对比度其实不高，
     * 所以"结构线"用暗红（ALERT_LINE）、"字"用亮红（ALERT_TXT），
     * 远看是一整块发红的屏，近看每个读数仍然读得清。
     */
    private static final int ALERT_LINE = 0xFF7E1A1A;
    private static final int ALERT_BG = 0xFF2A0B0B;
    private static final int ALERT_TXT = 0xFFFF8A8A;

    // 熔毁报错页单独一套更"坏"的红：整屏底色比报警态更暗（屏幕像是烧了），
    // 顶部故障条比底色亮一档当作分隔，正文用中间调、故障码用纯 CRIT。
    private static final int FAULT_BG = 0xFF1A0606;
    private static final int FAULT_BAR = 0xFF40100F;
    private static final int FAULT_TXT = 0xFFC48A8A;
    /** "!!" 的闪烁周期（毫秒）—— 亮/灭各一半。真源在 ScreenLayout，见那里的对齐说明 */
    private static final long BLINK_MS = ScreenLayout.ALERT_BLINK_MS;

    // ==================== 页面 ====================
    // 常量真源在 ScreenLayout（纯函数类，离线自测能断言），这里只是方便画布内部引用。
    /** 页面 0：核心遥测（温度 / 稳定度 / 能量 / 崩溃圆盘 / 事件日志） */
    public static final int PAGE_CORE = ScreenLayout.PAGE_CORE;
    /** 页面 1：部件遥测（发射器 / 接收器 / 燃料 / 燃料喷射器 / 积蓄能量 / 能量抽取） */
    public static final int PAGE_COMPONENTS = ScreenLayout.PAGE_COMPONENTS;
    /** 页面 2：自定义数据列表（最多 8 项，外部设备读数） */
    public static final int PAGE_CUSTOM = ScreenLayout.PAGE_CUSTOM;
    /** 页面 3：折线图（温度 + 发电量，纵轴自动量程） */
    public static final int PAGE_GRAPH = ScreenLayout.PAGE_GRAPH;
    /** 页面 4：标注式示意图（中央设备图 + 七条引线标注，每格可换指标） */
    public static final int PAGE_LABEL = ScreenLayout.PAGE_LABEL;
    /** 页面 5：激光状态（四台激光 2×2） */
    public static final int PAGE_LASER = ScreenLayout.PAGE_LASER;
    /** 页面 6：引爆控制台（吊挂引爆显示器专用） */
    public static final int PAGE_DETON = ScreenLayout.PAGE_DETON;

    // ==================== 布局（逻辑坐标，256x192） ====================
    /** 顶栏高度 */
    private static final int HEADER_H = 19;
    private static final int ROW_TOP = 23;
    private static final int ROW_BOTTOM = 188;

    /** 左栏：温度 / 稳定度 / 能量 */
    private static final int COL_L_X = 4;
    private static final int COL_L_W = 82;
    /** 中栏：圆盘 / 运行状态 */
    private static final int COL_M_X = 90;
    private static final int COL_M_W = 70;
    /** 右栏：事件日志 */
    private static final int COL_R_X = 164;
    private static final int COL_R_W = 88;

    private final BufferedImage image;
    /**
     * 画布像素的**直通视图**。
     *
     * 【为什么不再用 {@code image.getRGB()} 抓一遍】TYPE_INT_ARGB 的
     * BufferedImage 背后本来就是一块 {@code int[]}，把手里的引用交给 GL 上传即可。
     * 老写法每次重绘都要把 768x576 = 442368 个 int（1.7MB）整块 memcpy 一遍，
     * 四块屏 20Hz 时纯属白烧 CPU —— 这是"多屏就卡"里最容易砍掉的一刀。
     *
     * 【为什么还要留 fallback】万一某个 JDK/图形环境给的不是 DataBufferInt
     * （或是带偏移的 Raster），就退回老路子（{@link #directPixels} = false）。
     */
    private final int[] pixels;
    /** pixels 是否就是画布自己的存储（false 时每次重绘要靠 getRGB 抄一份） */
    private final boolean directPixels;
    private final Graphics2D g;

    private DynamicTexture texture;
    /** 自管的 GL 纹理 id（与 texture.getGlTextureId() 一致，便于本类内直用） */
    private int texId;
    /** 自管上传缓冲：直传用，不进 MC 的全局共享 DATA_BUFFER（那玩意会被别的 mod 弄脏） */
    private ByteBuffer uploadBuf;
    /**
     * {@link #uploadBuf} 的 int 视图，**只建一次**。
     *
     * <p>★★★ 不能每次上传都 {@code uploadBuf.asIntBuffer()}：视图的容量是按
     * <b>建视图那一刻父缓冲的 remaining()</b> 算的（{@code capacity = remaining()/4}）。
     * 而上传完为了告诉 GL"只读这么多个字节"，会把父缓冲 {@code limit(w*h*4)} 收小；
     * 于是下一次建出来的视图容量只有上一次那块脏矩形那么大 —— 再传一块更大的区域，
     * {@code put()} 直接抛 {@code BufferOverflowException}，整个渲染线程崩掉
     * （5.6.1 实机：进世界后自检 ready 就 Operator crash）。</p>
     */
    private IntBuffer uploadIntBuf;
    /** 注册到 TextureManager 用的唯一键，由方块实体按坐标设置 */
    private ResourceLocation location = new ResourceLocation("jiezhimod", "dfc_screen_default");
    private boolean pixelDirty = true;

    // ==================== 局部刷新（v5.6） ====================
    /** 上次真正上传时的像素副本，用来算出"到底哪几行/哪几列变了" */
    private final int[] lastUploadPixels = new int[TEX_W * TEX_H];
    private boolean uploadEver;
    /** 资源包重载 / 页面切换 / 全屏重画后置 true，下一次上传整张纹理 */
    private boolean forceFullUpload = true;

    /** 上次重绘时的数据指纹：内容没变就整帧跳过 AWT 重绘 + 纹理上传 */
    private long lastDataFp = Long.MIN_VALUE;
    private long lastEventFp = Long.MIN_VALUE;
    private int lastPageFp = -1;
    /**
     * 上次重绘时所处的界面阶段（{@link ScreenLayout#PHASE_CONSOLE} / PHASE_LOGO / PHASE_MAIN，
     * 断电 = -1，报错页 = -2）。
     *
     * <p>★★★ 这个字段是"屏幕永远停在启动自检 ready"的根因（5.6.3）：
     * 指纹里只有<b>数据</b>，没有<b>阶段</b>。自检跑完切主界面时服务端数据一个字节都没变，
     * 于是 {@code fp == lastDataFp && efp == lastEventFp && page == lastPageFp} 三条全中，
     * 整帧被跳过 —— 屏幕上就永远留着自检的最后一帧。必须把阶段并进指纹。</p>
     */
    private int lastPhase = Integer.MIN_VALUE;
    /**
     * 上一帧画的时候是否还在转场（{@code slideProgress < 1}）。
     *
     * <p>★★★ 转场结束时必须靠它补画最后一帧（5.9.0 实机："滑出来后卡在 logo"）：
     * 转场动态推进靠 {@code animation}（含 {@code slideProgress < 1}），可最后那一帧
     * {@code slideProgress} 正好等于 1 —— 此时 animation 变 false、数据/事件/页码/阶段
     * 全都没变，整帧被当成"没变化"跳过，屏幕就永远停在倒数第二帧（几乎全是 logo）。</p>
     */
    private boolean lastSliding;
    private boolean lastOffline;
    private boolean lastAlert;
    /** 核心页七个分区各自的内容指纹，用来只重画真正变了的那一块 */
    private final long[] regionFp = {
            Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE,
            Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE
    };
    private static final int R_HEADER = 1 << 0;
    private static final int R_TEMP = 1 << 1;
    private static final int R_STAB = 1 << 2;
    private static final int R_ENERGY = 1 << 3;
    private static final int R_DIAL = 1 << 4;
    private static final int R_RUNTIME = 1 << 5;
    private static final int R_EVENTS = 1 << 6;
    /** 上一次真正重绘时的时间桶，用来避免每帧都重画 */
    private long lastBucket = Long.MIN_VALUE;
    /** 强制重传保险：资源包重载会清掉 GL 纹理内容，隔一阵补一次 */
    private long lastUploadMs;

    /** 当前帧是否处于"核心崩溃报警"状态（由 {@link #drawMain} 设置） */
    private boolean alert;
    /** 本帧面板结构线（边框/分隔线）的颜色：正常 LINE、报警 ALERT_LINE */
    private int themeLine = LINE;
    /** 本帧区块标题的颜色：正常暗灰、报警淡红 */
    private int themeTitle = TXT_DIM;
    /** 本帧的时间相位（开机态 = sinceOnMs）。闪烁动画一律用它，保证同一时刻可复现 */
    private long framePhaseMs;

    // ==================== 折线图（第四页）的历史采样 ====================
    //
    // 【为什么放在画布上，而不是方块实体或服务端】一台屏一个 ScreenCanvas，
    // 所以"每块屏各记各的曲线"天然成立；服务端照旧只发当前读数，
    // 曲线上一个字节的网络流量都不多花。见 GraphHistory 的说明。
    private final GraphHistory graph = new GraphHistory();
    /** 上一次采样时刻（毫秒）；{@link Long#MIN_VALUE} = 这一轮还没采过 */
    private long graphLastSampleMs = Long.MIN_VALUE;

    public ScreenCanvas() {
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
        this.g = image.createGraphics();
        this.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        this.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON);
        this.g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL,
                RenderingHints.VALUE_STROKE_PURE);
        this.g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS,
                RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
        // 【QUALITY -> SPEED】整屏 768x576、每帧上百个矩形与文字，质量优先的
        // 渲染管线会为几个像素的色差多花一倍时间；屏幕上本来就是像素风界面。
        // 文字抗锯齿（上一行）保持 ON —— 那个才是可读性的来源。
        this.g.setRenderingHint(RenderingHints.KEY_RENDERING,
                RenderingHints.VALUE_RENDER_SPEED);
    }

    // ==================== 字体（逻辑字号 -> 物理字号） ====================

    private static Font fCjk(int logical) {
        return ScreenFonts.cjk(logical * SS);
    }

    private static Font fCjkBold(int logical) {
        return ScreenFonts.cjkBold(logical * SS);
    }

    private static Font fMono(int logical) {
        return ScreenFonts.mono(logical * SS);
    }

    private static Font fMonoBold(int logical) {
        return ScreenFonts.monoBold(logical * SS);
    }

    // ==================== 对外 ====================

    /**
     * 按当前状态重绘画布（CPU 侧，无 GL 调用，可安全地在客户端 tick 里跑）。
     *
     * 【刷新率 0.2 秒】主界面每 200ms 重画一帧，与服务端的推送周期（4 tick）对齐。
     * 开机动画（进度条、光标闪烁）与关机画面的呼吸环都依赖连续相位，
     * 所以这两个阶段仍按 50ms 重画 —— 它们只持续一两秒，代价可以忽略。
     *
     * @param sinceOnMs 从"按下开机"到现在经过的毫秒
     * @param powered   是否处于开机状态
     * @param data      最新数据快照
     * @param events    事件日志（最新在最后）
     * @param page      显示哪一页，取 {@link #PAGE_CORE} / {@link #PAGE_COMPONENTS}
     */
    public void render(long sinceOnMs, boolean powered, DfcSnapshot data, List<String> events, int page) {
        render(sinceOnMs, powered, data, events, page, -1L);
    }

    /**
     * 同上，外加熔毁报错页。
     *
     * @param faultElapsedMs 报错页已经显示了多少毫秒；**&lt; 0 表示这一帧没有报错页**。
     *                       报错页（{@link #drawFault}）优先于开机自检和主界面 ——
     *                       屏幕"已经坏了"，再去画实时读数没有意义。
     */
    public void render(long sinceOnMs, boolean powered, DfcSnapshot data, List<String> events, int page,
                       long faultElapsedMs) {
        // 覆盖弹窗（熔毁 / 引爆）需要连贯动画，所以有弹窗时把节拍压到 40ms；
        // 没弹窗时仍按各自设定的刷新率走（那是玩家为了省性能调慢的）。
        // 【引爆显示器不弹横幅】PAGE_DETON 自己就是全屏倒计时界面（大字倒计时 + 危险斜纹），
        // 再盖一层"// DFC 核心引爆 //"弹窗纯属重复。其它显示器照旧弹。
        if (page == PAGE_DETON) {
            this.overlayKind = OverlayBanner.KIND_NONE;
        }
        int wantOverlay = powered && page != PAGE_DETON
                ? OverlayBanner.decide(data.collapsing, data.detonation, data.linked,
                        data.explosionIn)
                : OverlayBanner.KIND_NONE;

        // 【关机态降到 10Hz】待机画面只有一个缓慢呼吸的圆环，
        // 20Hz 重画整块 768x576 完全是白烧 —— 而"关机但连着电"的屏在基地里往往是多数。
        long step = powered ? 50L : 100L;
        if (powered && faultElapsedMs < 0L
                && ScreenLayout.phaseAt(sinceOnMs) == ScreenLayout.PHASE_MAIN) {
            // 主界面按这台屏自己的刷新率重绘。开机自检/控制台/报错页仍用 50ms ——
            // 那几段是"动画"，调慢了会像卡住。
            step = this.mainStepMs;
        }
        if (wantOverlay != OverlayBanner.KIND_NONE || this.overlayKind != OverlayBanner.KIND_NONE) {
            step = Math.min(step, 40L);
        }
        // 转场（logo 左滑出 / 主界面右滑入）必须逐帧推进，否则看起来像卡了三下
        if (powered && ScreenLayout.phaseAt(sinceOnMs) == ScreenLayout.PHASE_MAIN
                && ScreenLayout.slideProgress(sinceOnMs) < 1.0F) {
            step = Math.min(step, 40L);
        }
        // 远处的屏看不清细节，按距离再降一档。只在**远离时**放大周期，
        // 近距离保持原样 —— 玩家凑近读数时一秒都不能糊。
        step *= Math.max(1, this.distanceFactor);
        // "大弹窗"= 熔毁预警 / 引爆，会整块盖住屏幕；熔毁进行中的小条不算
        boolean bigBanner = wantOverlay == OverlayBanner.KIND_MELTDOWN
                || wantOverlay == OverlayBanner.KIND_DETONATE;
        long phase = powered ? sinceOnMs : paintMs();
        this.framePhaseMs = phase;

        // 【界面阶段也是画面内容的一部分】断电 / 报错页 / 自检 / 控制台 / 主界面
        // 是五张完全不同的画面，但它们共用同一份数据快照 —— 只比数据指纹会在
        // 阶段切换的那一刻全部"命中"，把整帧丢掉（5.6.2 实机：自检 ready 卡死）。
        int curStage = !powered ? -1 : (faultElapsedMs >= 0L ? -2 : ScreenLayout.phaseAt(sinceOnMs));

        // 【断电 = 曲线清零】关机后重新开机是一次"新的一轮观察"，
        // 上一轮的历史留着会让玩家以为关机期间温度还在涨。
        // 同时把采样时刻复位：sinceOnMs 会从 0 重新开始，旧的时刻会让
        // "已经过半分钟了"这类判断永远成立（甚至溢成负数）。
        if (!powered) {
            graph.clear();
            graphLastSampleMs = Long.MIN_VALUE;
        }

        // ===== 内容指纹：数据没变就一帧都不用画 =====
        // 服务端 4 tick 才推一次数据，而 TESR 每帧都调 render()。以前只按时间桶
        // 节流，等于"没新数据也照画一遍 AWT + 上传 1.7MB"，这是多屏卡顿的大头。
        long fp = data == null ? 0L : data.fingerprint();
        long efp = eventsFingerprint(events);
        // 转场进行中；转场刚结束（上一帧还在滑）也算，好让最后一帧主界面真正画出来
        boolean sliding = powered && faultElapsedMs < 0L
                && ScreenLayout.phaseAt(sinceOnMs) == ScreenLayout.PHASE_MAIN
                && ScreenLayout.slideProgress(sinceOnMs) < 1.0F;
        boolean animation = !powered || faultElapsedMs >= 0L
                || wantOverlay != OverlayBanner.KIND_NONE
                || this.overlayKind != OverlayBanner.KIND_NONE
                || sliding || this.lastSliding
                || (powered && ScreenLayout.phaseAt(sinceOnMs) != ScreenLayout.PHASE_MAIN)
                || (powered && ScreenLayout.slideProgress(sinceOnMs) < 1.0F)
                || page == PAGE_GRAPH;
        if (!animation && this.alert) {
            animation = true;   // 报警闪烁按当前帧相位走，必须跟着刷
        }
        if (!animation && !pixelDirty && fp == lastDataFp && efp == lastEventFp
                && page == lastPageFp && curStage == lastPhase) {
            return;
        }

        boolean offlineNow = powered && data != null && ScreenLayout.offline(data);
        boolean alertNow = powered && data != null && ScreenLayout.alertActive(data);
        boolean full = true;
        int mask = 0;
        if (!animation && powered && data != null && faultElapsedMs < 0L
                && ScreenLayout.phaseAt(sinceOnMs) == ScreenLayout.PHASE_MAIN
                && page == PAGE_CORE && lastPageFp == PAGE_CORE
                && lastDataFp != Long.MIN_VALUE
                && curStage == lastPhase && lastPhase == ScreenLayout.PHASE_MAIN
                && offlineNow == lastOffline && alertNow == lastAlert
                // ★★★ 离线页是**整屏替换**（header + 大字 + 三行摘要），
                //   不属于"哪块数据变了就重画哪块"的任何一格。只要有离线标志就不能分区重画：
                //   否则温度一变就会把在线页的温度卡片盖回离线画面上（5.8.3 实机：
                //   离线页上叠着温度 / 能量 / 运行时长三块旧内容，也就是"没刷新完"）。
                && !offlineNow) {
            mask = dirtyCoreRegions(data, events);
            if (mask != 0) {
                full = false;   // 只有核心页能安全地分区重画，其它页一律整屏
            }
        }

        long bucket = phase / step;
        if (full && animation && bucket == lastBucket && !pixelDirty && !this.lastSliding) {
            return;
        }
        // 【逐帧预算】重绘是纯 CPU 的 AWT 活，而且发生在**渲染线程**上 ——
        // 几块屏正好落在同一帧重绘时，那一帧就要多花十几毫秒，看起来就是"卡一下"。
        // 这里给每帧限个次数，超了就留到下一帧；同一台屏被挡太久（饥饿）时放行。
        long nowWall = System.currentTimeMillis();
        boolean starved = this.lastPaintMs == Long.MIN_VALUE
                || nowWall - this.lastPaintMs > step * 8L;
        if (!starved && !acquirePaintSlot()) {
            return;
        }
        this.lastPaintMs = nowWall;
        lastBucket = bucket;
        // 【阶段切换打一行日志】玩家反馈"卡在 ready"时，这行能直接看出屏幕到底
        // 有没有从 boot 走到 main；每块屏每次开机最多两三行，不会刷屏。
        if (curStage != lastPhase) {
            JiezhiMod.warn("[Screen] {} stage {} -> {}", location, stageName(lastPhase), stageName(curStage));
        }
        lastPhase = curStage;
        this.lastSliding = sliding;
        lastDataFp = fp;
        lastEventFp = efp;
        lastPageFp = page;
        lastOffline = offlineNow;
        lastAlert = alertNow;
        if (full) {
            for (int i = 0; i < this.regionFp.length; i++) {
                this.regionFp[i] = calcRegionFp(i, data, events);
            }
        }

        // 主题色每帧复位：只有主界面（且在崩溃）才会把它改成报警红
        if (!full) {
            // 只重画变了的分区：清掉那几块 → 调对应的绘制函数 → 扫描线也只补那几块
            repaintCoreRegions(data, events, mask);
            return;
        }

        this.alert = false;
        this.themeLine = LINE;

        g.setColor(new Color(BG, true));
        g.fillRect(0, 0, TEX_W, TEX_H);

        if (!powered) {
            drawOff();
        } else if (faultElapsedMs >= 0L && !bigBanner) {
            // 【只有大弹窗才让开报错页】正在数秒时整屏切到 301，反而看不出还剩多久；
            // 但"熔毁进行中"那条顶部小条**不能**把 301 顶掉 —— 301 本来就是
            // "与核心失去连接"的正式报警页，坍缩期恰恰是最该看到它的时候。
            // 小条画在 301 之上（见下面的 drawOverlay），两者叠加正好。
            drawFault(faultElapsedMs);
        } else {
            int p = ScreenLayout.phaseAt(sinceOnMs);
            if (p == ScreenLayout.PHASE_CONSOLE) {
                drawConsole(sinceOnMs);
            } else if (p == ScreenLayout.PHASE_LOGO) {
                drawLogo(sinceOnMs - ScreenLayout.CONSOLE_MS());
            } else {
                drawPageTransition(sinceOnMs, page, data, events);
            }
        }

        drawScanlines();
        // 弹窗画在扫描线之上：警告要清楚，别被 CRT 条纹削弱
        if (powered) {
            drawOverlay(wantOverlay, data, System.currentTimeMillis());
        }
        // 画完就把像素备好；GL 上传留给渲染线程
        snapshotPixels();
        pixelDirty = true;
        forceFullUpload = true;   // 整屏重画：整张上传，避免旧内容残留在显存里
    }


    // ==================== 局部刷新：指纹与分区 ====================

    /** 阶段名，只给日志用（数字看着太费劲） */
    private static String stageName(int s) {
        switch (s) {
            case -2:
                return "fault";
            case -1:
                return "off";
            case ScreenLayout.PHASE_CONSOLE:
                return "console";
            case ScreenLayout.PHASE_LOGO:
                return "logo";
            case ScreenLayout.PHASE_MAIN:
                return "main";
            default:
                return String.valueOf(s);
        }
    }

    private static long eventsFingerprint(List<String> events) {
        long h = 0x9E3779B9L;
        if (events == null) {
            return h;
        }
        for (int i = 0; i < events.size(); i++) {
            String line = events.get(i);
            h = h * 31L + (line == null ? 0L : line.hashCode());
        }
        return h * 31L + events.size();
    }

    /** 核心页七个分区的逻辑矩形：{x, y, w, h}（逻辑像素，画时乘 SS） */
    private static final int[][] CORE_RECTS = {
            {0, 0, LW, 23},                        // 顶栏
            {COL_L_X, ROW_TOP, COL_L_W, 60},       // 温度 23..83
            {COL_L_X, 83, COL_L_W, 50},            // 稳定度 83..133
            {COL_L_X, 133, COL_L_W, 56},           // 能量 133..189
            {COL_M_X, ROW_TOP, COL_M_W, 86},       // 圆盘 23..109
            {COL_M_X, 109, COL_M_W, 80},           // 运行时长 109..189
            {COL_R_X, ROW_TOP, COL_R_W, 166}       // 事件日志 23..189
    };

    private static long fpLong(long h, long v) {
        return h * 31L + v;
    }

    private static long fpD(long h, double v) {
        return fpLong(h, Double.doubleToRawLongBits(v));
    }

    /** 每个分区单独算指纹：只重画真正变了的那一块 */
    private static long calcRegionFp(int idx, DfcSnapshot d, List<String> events) {
        long h = 0x632BE5ABL;
        if (idx == 6) {
            return eventsFingerprint(events);
        }
        if (d == null) {
            return h;
        }
        switch (idx) {
            case 0: // 顶栏：数据源 / 堆芯在不在
                h = fpLong(h, d.linked ? 1L : 0L);
                h = fpLong(h, d.hasCore ? 1L : 0L);
                break;
            case 1: // 温度
                h = fpD(h, d.temperature);
                h = fpD(h, d.tempDelta);
                h = fpLong(h, d.meltingPoint);
                h = fpLong(h, d.linked ? 1L : 0L);
                break;
            case 2: // 稳定度（★ 台数变了也要重画，否则掉一台后条不动）
                h = fpD(h, d.stabilization);
                h = fpLong(h, d.stabilizers);
                h = fpLong(h, d.lastStabilizers);
                h = fpLong(h, d.linked ? 1L : 0L);
                break;
            case 3: // 能量
                h = fpD(h, d.containedEnergy);
                h = fpD(h, d.maxEnergy);
                h = fpD(h, d.gainedEnergy);
                h = fpD(h, d.expellingEnergy);
                h = fpD(h, d.incomingSpk);
                h = fpD(h, d.expellingSpk);
                h = fpD(h, d.potentialGain);
                h = fpLong(h, d.boosted ? 1L : 0L);
                h = fpLong(h, d.linked ? 1L : 0L);
                break;
            case 4: // 圆盘 / 坍缩
                h = fpD(h, d.collapsing);
                h = fpD(h, d.explosionIn);
                h = fpLong(h, d.finalPhase ? 1L : 0L);
                h = fpLong(h, d.destroyed ? 1L : 0L);
                h = fpLong(h, Float.floatToRawIntBits(d.secondsToExplosion));
                h = fpD(h, d.stabilization);
                h = fpLong(h, d.linked ? 1L : 0L);
                break;
            case 5: // 运行时长 / 部件摘要
                h = fpLong(h, d.ticks);
                h = fpLong(h, d.componentCount);
                h = fpLong(h, d.hasCore ? 1L : 0L);
                h = fpLong(h, d.stabPresent ? 1L : 0L);
                h = fpLong(h, d.stabActive ? 1L : 0L);
                h = fpLong(h, d.stabLevel);
                h = fpLong(h, d.stabPower);
                h = fpLong(h, d.lensType == null ? 0 : d.lensType.hashCode());
                h = fpLong(h, Float.floatToRawIntBits(d.lensHealth));
                break;
            default:
                break;
        }
        return h;
    }

    private int dirtyCoreRegions(DfcSnapshot d, List<String> events) {
        int mask = 0;
        for (int i = 0; i < this.regionFp.length; i++) {
            long cur = calcRegionFp(i, d, events);
            if (cur != this.regionFp[i]) {
                this.regionFp[i] = cur;
                mask |= 1 << i;
            }
        }
        return mask;
    }

    /**
     * 只重画变了的分区。扫描线也只补在脏区里 —— 它是半透明叠加，
     * 全屏重复画会让没变的区域越叠越暗。
     */
    private void repaintCoreRegions(DfcSnapshot d, List<String> events, int mask) {
        // 兜底：离线页整屏替换，分区里那六块画的全是"在线页"的内容，
        // 漏到这里就会在离线画面上盖出半套在线内容（残影）。调用方已经拦过一次，这里再拦一次。
        if (d != null && ScreenLayout.offline(d)) {
            return;
        }
        this.alert = ScreenLayout.alertActive(d);
        this.themeLine = this.alert ? ALERT_LINE : LINE;
        this.themeTitle = this.alert ? ALERT_TXT : TXT_DIM;
        g.setClip(0, 0, TEX_W, TEX_H);

        for (int i = 0; i < CORE_RECTS.length; i++) {
            if ((mask & (1 << i)) == 0) {
                continue;
            }
            int[] r = CORE_RECTS[i];
            int x = r[0] * SS, y = r[1] * SS, w = r[2] * SS, h = r[3] * SS;
            g.setClip(x, y, w, h);
            g.setColor(new Color(BG, true));
            g.fillRect(x, y, w, h);
            switch (i) {
                case 0: drawHeader(d, null); break;
                case 1: drawTempBlock(r[0], r[1], r[2], d); break;
                case 2: drawStabBlock(r[0], r[1], r[2], d); break;
                case 3: drawEnergyBlock(r[0], r[1], r[2], d); break;
                case 4: drawDial(r[0], r[1], r[2], d); break;
                case 5: drawRuntimeBlock(r[0], r[1], r[2], d); break;
                case 6: drawEventLog(r[0], r[1], r[2], events); break;
                default: break;
            }
            // 扫描线必须在**这一块自己的裁剪区**里补：它是半透明叠加，
            // 用"所有脏区的并集"会把没清过的缝隙再叠一层，颜色暗 1 级。
            g.setClip(x, y, w, h);
            drawScanlines();
        }
        g.setClip(0, 0, TEX_W, TEX_H);
        snapshotPixels();
        pixelDirty = true;
        forceFullUpload = false;
    }

    /**
     * 把画布像素准备到 {@link #pixels} 里。
     *
     * 正常情况下 pixels 就是画布自己的存储，这里什么都不用做（零拷贝）；
     * 只有极少数图形环境拿不到 DataBufferInt 时才退回整块 getRGB。
     */
    private void snapshotPixels() {
        if (!this.directPixels) {
            image.getRGB(0, 0, TEX_W, TEX_H, pixels, 0, TEX_W);
        }
    }

    /** 默认主界面重绘周期（毫秒），取自 ScreenLayout，与服务端 REFRESH_TICKS 共用同一常量 */
    public static final long REFRESH_MS = ScreenLayout.REFRESH_MS;

    // ==================== 重绘预算（渲染线程） ====================
    //
    // 一次重绘 = 画一遍 AWT（含抗锯齿文字）+ 上传 1.7MB 纹理，全部在渲染线程上同步完成。
    // 十来块屏各自按 20Hz 重绘时，光这一项就能把帧时间顶到 50ms 以上。
    // 预算的作用是**把它们摊开**：每帧最多画 PAINT_BUDGET 块，多出来的下一帧再说。
    // 200ms 的刷新周期对应 12 帧，摊到 2 块/帧绰绰有余，肉眼看不出差别。

    /** 每帧最多重画几块屏 */
    private static final int PAINT_BUDGET = 2;
    /** 本帧已经画了几块 */
    private static int paintsThisFrame;
    /** 本帧开始的纳秒时刻（由 ScreenFrameHook 每帧重置） */
    private static long frameStartNs;

    /**
     * 帧边界。由 {@code ScreenFrameHook}（RenderWorldLastEvent）每帧调一次。
     *
     * 【为什么要外部钩子】TESR 一帧里会被十几台屏各调一次，但没人告诉它
     * "这是新的一帧"。RenderWorldLastEvent 正好在整帧世界渲染结束、下一帧开始之前触发。
     */
    public static void beginFrame() {
        paintsThisFrame = 0;
        frameStartNs = System.nanoTime();
    }

    /**
     * 领一个本帧的重绘名额。
     *
     * 【时间兜底】玩家开着界面（聊天 / 背包）时世界不再逐帧渲染，钩子可能长时间不触发；
     * 超过 100ms 就当作新的一帧，免得画面彻底停住。
     */
    private static boolean acquirePaintSlot() {
        long now = System.nanoTime();
        if (frameStartNs == 0L || now - frameStartNs > 100_000_000L) {
            frameStartNs = now;
            paintsThisFrame = 0;
        }
        if (paintsThisFrame >= PAINT_BUDGET) {
            return false;
        }
        paintsThisFrame++;
        return true;
    }

    /** 上一次真正重绘的墙钟时刻（饥饿保护用） */
    private long lastPaintMs = Long.MIN_VALUE;

    /**
     * 距离系数（1 / 2 / 4）：由 TESR 按"离摄像机多远"设置。
     * 远到只剩几十像素的屏没必要 20Hz 重画。
     */
    private int distanceFactor = 1;

    public void setDistanceFactor(int factor) {
        this.distanceFactor = Math.max(1, Math.min(4, factor));
    }

    /**
     * 这台屏主界面的实际重绘周期（毫秒）。由 TESR 按方块实体里的刷新率设置。
     *
     * 【为什么可调】每重绘一次就要把 768×576 的画布抓成 int[] 再整张上传纹理，
     * 四块屏同时以 20Hz 刷新时这部分开销非常可观（玩家实测掉到 9 FPS）。
     * 部件页 / 自定义屏的读数变化本来就慢，调到 100~200ms 肉眼几乎看不出差别。
     */
    private long mainStepMs = REFRESH_MS;

    /** 设置主界面重绘周期；下限 50ms，避免被填成 0 之后每帧重绘 */
    public void setMainStepMs(long ms) {
        this.mainStepMs = Math.max(50L, ms);
    }

    /**
     * 把像素上传到 GL 纹理。**必须在渲染线程调用**（内部会绑纹理、调 glTexSubImage）。
     *
     * 【为什么不用 DynamicTexture.updateDynamicTexture()】
     * 诊断日志铁证：纹理已按 GL_RGBA8 正确分配、CPU 侧画布有内容、
     * 绑定与纹理参数全对，但显存回读恒为 0 —— 说明 MC 的
     * {@code TextureUtil.uploadTexture} 这条路径在本整合包里失效。
     * 它的实现依赖一个**全局静态的 DATA_BUFFER**（{@code TextureUtil.DATA_BUFFER}，
     * IntBuffer），OptiFine / 其他 mod 也会碰它，一旦 position/limit 被弄脏，
     * glTexSubImage2D 就从错误偏移取数、或直接报 1282 静默失败。
     * 因此这里改为**自管缓冲直传**：自己 newDirect ByteBuffer，自己调
     * glTexSubImage2D，不经过任何共享状态。
     */
    public void uploadIfDirty(long nowMs) {
        boolean forced = nowMs - lastUploadMs > 4000L;
        if (!pixelDirty && !forced) {
            return;
        }
        ensureTexture();
        if (this.uploadBuf != null) {
            int x = 0, y = 0, w = TEX_W, h = TEX_H;

            // ★ 只上传脏矩形：局部重画时通常只有几十行像素变了，
            //   从 1.7MB 降到几十 KB。首次 / 资源包重载 / 整屏重画才走全宽全高。
            if (this.uploadEver && !this.forceFullUpload && !forced) {
                int x0 = TEX_W, y0 = TEX_H, x1 = -1, y1 = -1;
                for (int row = 0; row < TEX_H; row++) {
                    int base = row * TEX_W;
                    boolean rowChanged = false;
                    for (int col = 0; col < TEX_W; col++) {
                        if (pixels[base + col] != lastUploadPixels[base + col]) {
                            rowChanged = true;
                            if (col < x0) {
                                x0 = col;
                            }
                            if (col > x1) {
                                x1 = col;
                            }
                        }
                    }
                    if (rowChanged) {
                        if (row < y0) {
                            y0 = row;
                        }
                        y1 = row;
                    }
                }
                if (x1 < 0) {
                    // 理论上不会发生（pixelDirty=true 意味着至少改了一像素）
                    pixelDirty = false;
                    lastUploadMs = nowMs;
                    return;
                }
                x = x0;
                y = y0;
                w = x1 - x0 + 1;
                h = y1 - y0 + 1;
            }

            // 兜底：万一 rectify 出个比整屏还大的区域（像素数组与 lastUploadPixels 长度不一致
            // 之类），退回整屏上传，绝不让 put() 越界崩渲染线程。
            if (w <= 0 || h <= 0 || w > TEX_W || h > TEX_H || w * h > TEX_W * TEX_H) {
                x = 0;
                y = 0;
                w = TEX_W;
                h = TEX_H;
            }

            // ★ 用**缓存的** int 视图：容量固定 TEX_W*TEX_H，clear() 之后
            //   position=0 / limit=capacity，put 多少行都不会越界。
            IntBuffer ib = this.uploadIntBuf;
            if (ib == null) {
                // 极端情况（纹理在其他路径被建过）：就地补一个，仍然只建一次
                this.uploadBuf.clear();
                ib = this.uploadBuf.asIntBuffer();
                this.uploadIntBuf = ib;
            }
            ib.clear();
            for (int row = 0; row < h; row++) {
                int src = (y + row) * TEX_W + x;
                ib.put(pixels, src, w);
                // 同步更新"上次上传"的副本，下一帧才能算出脏矩形
                System.arraycopy(pixels, src, lastUploadPixels, src, w);
            }
            // GL 从 position 读到 limit：这里显式把父缓冲限定成"这一块"的字节数。
            // 用完立刻 clear() 还原 —— limit 收小不会被下次上传继承（视图容量已固定）。
            this.uploadBuf.clear();
            this.uploadBuf.limit(w * h * 4);

            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GlStateManager.bindTexture(this.texId);
            GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, x, y, w, h,
                    GL12.GL_BGRA, GL11.GL_UNSIGNED_BYTE, this.uploadBuf);
            this.uploadBuf.clear();
            applyTextureParams();
            this.uploadEver = true;
            this.forceFullUpload = false;
        }
        pixelDirty = false;
        lastUploadMs = nowMs;
    }

    /**
     * 建纹理并自行分配显存。**不用 DynamicTexture 的上传路径**，因为它的
     * uploadTexture 走全局共享缓冲（见 uploadIfDirty 的说明）。这里完全自管：
     * glGenTextures + glTexImage2D 分配 + 之后 glTexSubImage2D 直传。
     */
    private void ensureTexture() {
        if (this.texId > 0) {
            return;
        }
        // 【先建容器，再分配】DynamicTexture 只是个 GL id 容器：
        // 构造时它会自己 glGenTextures + allocateTexture。我们随后强绑我们的 id，
        // 保证 drawPanel 用到的 id 与像素通道（uploadBuf）落在同一张纹理上。
        this.texture = new DynamicTexture(TEX_W, TEX_H);
        this.texId = this.texture.getGlTextureId();

        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GlStateManager.bindTexture(this.texId);
        // 显式按 GL_RGBA8 重新分配（DynamicTexture 分配的格式由驱动决定，
        // 这里统一成 RGBA8，配合下面 GL_BGRA/UNSIGNED_BYTE 的直传）
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, TEX_W, TEX_H, 0,
                GL12.GL_BGRA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        applyTextureParams();

        // 私有 direct buffer：每像素 4 字节，容量固定，永不与别的 mod 共享
        this.uploadBuf = ByteBuffer.allocateDirect(TEX_W * TEX_H * 4)
                .order(ByteOrder.nativeOrder());
        // 视图在这里一次建好（此时 limit == capacity），之后只管 clear()，不再重建
        this.uploadIntBuf = this.uploadBuf.asIntBuffer();

        // 注册到 TextureManager，保证资源包重载时这张纹理一起被管理/释放
        Minecraft.getMinecraft().getTextureManager().loadTexture(this.location, this.texture);
        this.pixelDirty = true;
        this.lastUploadMs = 0L;
    }

    /**
     * 非 2 的幂纹理必须用 CLAMP 包裹 + 非 mipmap 采样，否则部分驱动会判定为
     * "纹理不完整"。画布 768x576 两边都不是 2 的幂，所以每次上传后都重设一遍。
     */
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

    /**
     * 供 drawPanel 取纹理 id 的句柄。
     *
     * 返回的 DynamicTexture 只是一个"GL id 容器"：它的像素数组我们不使用，
     * 真正的像素通道是 {@link #uploadBuf} + 自管的 glTexSubImage2D。
     * 之所以仍要 DynamicTexture 这个类型，是因为 TextureManager.loadTexture
     * 只接受 AbstractTexture，用它来挂注册/释放生命周期最省事；
     * 但**绝不能**再调它的 updateDynamicTexture()（会走失效的全局共享缓冲）。
     */
    public DynamicTexture texture() {
        ensureTexture();
        return this.texture;
    }

    /** 传给 TextureManager 的唯一键；用方块坐标保证多块屏幕各有一张自己的纹理 */
    public void setLocation(ResourceLocation loc) {
        if (loc != null) {
            this.location = loc;
        }
    }

    /** 释放 GL 纹理。方块实体失效（拆掉屏幕 / 换维度卸载区块）时必须调用 */
    public void dispose() {
        if (this.texId > 0) {
            // 先把 TextureManager 里的记录摘掉（它 release 时会再删一次，所以先置 0 防重复）
            try {
                Minecraft.getMinecraft().getTextureManager().deleteTexture(this.location);
            } catch (Throwable ignored) {
                // 资源包重载期间可能已被清掉，忽略
            }
            if (this.texId > 0) {
                GL11.glDeleteTextures(this.texId);
            }
        }
        this.texture = null;
        this.texId = 0;
        this.uploadBuf = null;
        this.pixelDirty = true;
    }

    /** 外部数据变化时催一次重绘（不然主界面要等下一个刷新周期） */
    public void invalidate() {
        lastBucket = Long.MIN_VALUE;
        this.pixelDirty = true;
    }

    /**
     * 诊断用：CPU 侧画布内容概况（非黑像素数 / 最大亮度 / 纹理 id）。
     * 用来区分"画布就没画出来"和"画布画了但没传到 GL"——两者症状都是黑屏。
     */
    public String cpuStats() {
        int nonBlack = 0;
        int maxLum = 0;
        for (int p : pixels) {
            int lum = Math.max((p >> 16) & 255, Math.max((p >> 8) & 255, p & 255));
            if (lum > 8) {
                nonBlack++;
            }
            if (lum > maxLum) {
                maxLum = lum;
            }
        }
        return "nonBlack=" + nonBlack + "/" + pixels.length + " maxLum=" + maxLum
                + " texId=" + (this.texture == null ? -1 : this.texture.getGlTextureId());
    }

    // ==================== 画面：关机 ====================

    /**
     * 关机画面。
     *
     * 【必须做到"一眼看得出这是块屏，只是关着"】
     * 屏挂在天花板上，离地 3 格、4 格宽，玩家多半是从两三层楼外抬头扫一眼。
     * 原来这里画的是近黑底 + 一行极小的暗灰字，实际游戏里几乎分辨不出来 ——
     * 结果就是"屏幕全黑 = 渲染坏了"的误判。所以：底色提到可见的深蓝灰、
     * 文字加亮放大、四边加一圈自发光描边、面板中央画一个显眼的待机标记。
     */
    private void drawOff() {
        // 【v5.9.0 需求】关机状态**完全不显示任何内容**：连"无信号""待机"都不要。
        // 屏就是一块黑玻璃 —— 玩家看它黑着，说明它真的关机了，而不是渲染坏了。
        // 边框 / 呼吸环等装饰一并去掉，避免"黑屏上还飘着一点东西"的观感。
        rect(0, 0, LW, LH, 0xFF000000);
    }

    /** 四边描边（逻辑坐标），用于关机画面的可视边界 */
    private void glowFrame(int w, int h, int argb) {
        rect(0, 0, w, 2, argb);
        rect(0, h - 2, w, 2, argb);
        rect(0, 0, 2, h, argb);
        rect(w - 2, 0, 2, h, argb);
    }

    /** 壁钟毫秒，供关机画面的呼吸动画使用 */
    private long paintMs() {
        return System.currentTimeMillis();
    }

    // ==================== 画面：品牌页（启动第二阶段） ====================

    /**
     * 品牌页：命令行滚完之后亮起的 JDFTS-OS 界面。
     *
     * <p>需求原话："随后显示节枝 logo 和『正在进入图形化操作界面』，屏幕界面向左滑出，
     * 主界面从右滑入"。所以这一页只干两件事：**亮品牌**、**报一句状态**，
     * 然后交给 {@link #render} 里的转场把它推走。</p>
     *
     * <p>底部的进度条按 {@link ScreenLayout#LOGO_MS} 走满 —— 它同时是"还要多久"的暗示，
     * 免得玩家以为卡住。</p>
     */
    private void drawLogo(long ms) {
        int cx = LW / 2;
        rect(0, 0, LW, LH, 0xFF000000);

        // 背景：极淡的同心光晕 + 一道缓慢横扫的光带（CRT 开机的那种味道）
        for (int i = 7; i >= 1; i--) {
            oval(cx - i * 13, LH / 2 - 26 - i * 5, i * 26, i * 12, ((3 + i * 2) << 24) | 0x1B4A6E);
        }
        int sweep = (int) ((ms / 14L) % (LW + 80)) - 40;
        rect(Math.max(0, sweep), 0, 26, LH, 0x0E63C8E8);

        // 品牌徽记（v5.9.4）：按"方块视窗向心徽标"重画 ——
        // 切角方框 + 上下两条尖头横杠 + 中间块状 JDFTS 字母。
        // 版式仍按基线排开：徽记 22..88 / 品牌字 112 / 副标题 128 / 状态 152 / 进度条 160 / 版本 184
        int bl = cx - 33;
        int br = cx + 33;
        int bt = 22;
        int bb = 88;
        int ch = 13;
        int[] octX = {bl + ch, br - ch, br, br, br - ch, bl + ch, bl, bl};
        int[] octY = {bt, bt, bt + ch, bb - ch, bb, bb, bb - ch, bt + ch};
        fillPoly(octX, octY, 0xFF9FDEF5);
        int[] inX = {bl + ch + 1, br - ch - 1, br - 2, br - 2, br - ch - 1, bl + ch + 1, bl + 2, bl + 2};
        int[] inY = {bt + 2, bt + 2, bt + ch + 1, bb - ch - 1, bb - 2, bb - 2, bb - ch - 1, bt + ch + 1};
        fillPoly(inX, inY, 0xFF06131B);

        // 上下尖头横杠
        chevronBar(cx - 23, cx + 23, 34, 6, 0xFFE8F4FA);
        chevronBar(cx - 23, cx + 23, 70, 6, 0xFFE8F4FA);

        // 块状 JDFTS（粗体等宽）
        textCenter("JDFTS", 63, 0xFFF2FAFF, fMonoBold(18));

        // 品牌字：JDFTS-OS（等宽粗体，字母间距靠空格拉开）
        textCenter("J D F T S - O S", 112, 0xFFBEE8FF, fMonoBold(22));
        textCenter("节枝DFC设施工具系列 · 图形终端", 128, 0xFF4E8FAE, fCjk(8));

        // 状态行 + 进度：这一段是玩家真正需要的信息
        float p = Math.min(1.0F, ms / (float) ScreenLayout.LOGO_MS);
        int bw = 150;
        int bx = cx - bw / 2;
        int by = 160;
        rect(bx, by, bw, 3, 0xFF10202B);
        rect(bx, by, Math.round(bw * p), 3, 0xFF63C8E8);
        textCenter("正在进入图形化操作界面", 152, 0xFFDCE8F0, fCjk(10));
        if (ScreenLayout.bootCursorVisible(ms)) {
            rect(cx + 62, 144, 4, 6, 0xFF63C8E8);
        }
        textCenter("JDFTS-OS 3.1.0", LH - 8, 0xFF2E5A70, fMono(7));
    }

    /** 填充多边形（徽标用） */
    private void fillPoly(int[] xs, int[] ys, int argb) {
        int[] px = new int[xs.length];
        int[] py = new int[ys.length];
        for (int i = 0; i < xs.length; i++) {
            px[i] = xs[i] * SS;
            py[i] = ys[i] * SS;
        }
        g.setColor(new Color(argb, true));
        g.fillPolygon(px, py, px.length);
    }

    /** 尖头横杠：矩形主体 + 左右各一个三角尖端（与 JDFTS 徽标一致） */
    private void chevronBar(int x0, int x1, int y, int h, int argb) {
        int tip = 5;
        int mid = y + h / 2;
        fillPoly(new int[]{x0 - tip, x0, x0, x0 - tip}, new int[]{mid, y, y + h, mid}, argb);
        rect(x0, y, x1 - x0, h, argb);
        fillPoly(new int[]{x1 + tip, x1, x1, x1 + tip}, new int[]{mid, y, y + h, mid}, argb);
    }

    // ==================== 画面：控制台 ====================

    private void drawConsole(long ms) {
        // 【全屏黑 + 只有命令行】需求：删掉"启动自检"这类标题条，开机就该像真机一样
        // 先滚内核日志。所以这里不画分隔线、不画页眉，第一行就是 JDFTS-OS 版本号。
        rect(0, 0, LW, LH, 0xFF000000);

        int y = 10;
        // 24 行必须塞进 192 逻辑像素：字号 6、行距 7（168px），底部还留 14px 余量。
        Font f = fMono(6);
        int n = ScreenLayout.consoleLineCount(ms);
        int cursorLine = ScreenLayout.consoleCursorLine(ms);
        for (int i = 0; i < n; i++) {
            if (i >= ScreenLayout.BOOT_LOG.length) {
                break;
            }
            String line = ScreenLayout.BOOT_LOG[i];
            int color = 0xFF9FB4C4;
            if (line.indexOf("OK") > 0) {
                color = 0xFF49C46B;
            } else if (line.indexOf("[bound]") > 0) {
                color = 0xFF63C8E8;
            } else if (line.indexOf("loading") == 0) {
                color = 0xFFDCE8F0;
            } else if (line.indexOf("  ") == 0) {
                color = 0xFF5E7484;
            }
            text(line, 6, y, color, f);
            if (i == cursorLine && ScreenLayout.bootCursorVisible(ms)) {
                rectRight(6 + textWidthLog(line, f) + 2, y - 5, 3, 6, 0xFFCFE4F0);
            }
            y += 7;
        }
    }

    // ==================== 画面：熔毁报错 ====================

    /**
     * 熔毁报错页。
     *
     * 需求："在进入熔毁阶段时，显示全屏报错301，与核心失去连接，等待4秒后，重启屏幕"。
     * 触发点是**坍缩度从 0 变成 &gt;0** 的那一瞬间（见 {@code TileDfcScreen.applyServerState}），
     * 也就是核心开始炸的那一刻 —— 这一刻之后屏幕"和数据源失去联系"，
     * 所以这一页**一个实时读数都不画**，就是一个死掉的终端。
     *
     * 整页只用传进来的 {@code ms}（报错页已经显示多久）驱动，不读挂钟 ——
     * 这样离屏导出两帧能拿到"刚开始"和"快重启了"两张不一样的图。
     */
    private void drawFault(long ms) {
        int cx = LW / 2;
        rect(0, 0, LW, LH, FAULT_BG);
        glowFrame(LW, LH, CRIT);

        // 顶部故障条
        rect(0, 0, LW, 20, FAULT_BAR);
        text("!! 系统故障", 6, 14, ALERT_TXT, fCjk(11));
        textRight("SYSTEM FAULT", LW - 8, 14, FAULT_TXT, fMono(9));

        // 故障码：整块屏最显眼的东西，抬头一眼就能读到
        textCenter(String.valueOf(ScreenLayout.FAULT_CODE), 82, CRIT, fMonoBold(46));
        textCenter(ScreenLayout.FAULT_TEXT, 110, ALERT_TXT, fCjkBold(17));

        hline(46, 126, LW - 92, ALERT_LINE);
        // 【v5.9.0】只剩"正在重启"四个字：倒计时数字、进度条、光标、以及
        // "数据链路已中断"这类副标题全部删掉 —— 故障页的信息越少越像死机，
        // 报出故障码本身就够了，数秒的活儿交给重启后的开机流程。
        textCenter("正在重启", 152, FAULT_TXT, fCjk(12));
    }

    // ==================== 画面：引爆控制台（PAGE_DETON） ====================

    /** 引爆页配色：纯黑底 + 血红，和核心页的冷蓝形成"这是另一台设备"的对比 */
    private static final int DETON_BG = 0xFF0A0304;
    private static final int DETON_RED = 0xFFFF2A2A;
    private static final int DETON_DIM = 0xFF7A1C1C;
    private static final int DETON_TXT = 0xFFFFD2D2;
    private static final int DETON_AMBER = 0xFFFFA22A;
    private static final int DETON_OK = 0xFF35E07A;

    /**
     * 引爆专用显示器的主页（第七页）。
     *
     * <p>这一页的用户只有一个场景：**盯着它等起爆**。所以整页的信息层级是
     * 倒计时 &gt; 状态 &gt; 一切其它东西，字号差拉到 4 倍以上，站在三四格外抬头也能读到。</p>
     *
     * <p>紧迫感靠三样东西堆出来：</p>
     * <ul>
     *   <li>外框的**危险斜纹**（黄黑相间，每 100ms 反向走一格）；</li>
     *   <li>倒计时数字在最后 10 秒**整块闪红**（不是变色，是底与字对调）；</li>
     *   <li>底部一条随剩余秒数收缩的引信条 —— 它比数字更快让人意识到"就这么点时间"。</li>
     * </ul>
     *
     * <p>不画温度 / 稳定度：这块屏只回答"爆不爆、还有多久"，多一个数字就少一分威慑。</p>
     */
    private void drawDetonator(DfcSnapshot d, long ms) {
        rect(0, 0, LW, LH, DETON_BG);
        hazardBorder(ms);

        boolean linked = d != null && d.linked;
        boolean armed = linked && d.detonation;
        float remain = d == null ? -1.0F : d.secondsToDetonation;
        if (armed && remain < 0.0F) {
            remain = 0.0F;
        }

        // ---------- 顶栏 ----------
        rect(0, 0, LW, 18, armed ? 0xFF3A0606 : 0xFF120A0C);
        // ★ 这一行含汉字，必须用 CJK 字族（等宽英文字体没有汉字，会画成一排方块）
        text("// JDFTS 引爆控制台 //", 8, 13, armed ? DETON_TXT : 0xFF8A93A0, fCjk(8));
        String tag = armed ? "ARMED" : (linked ? "STANDBY" : "NO LINK");
        textRight(tag, LW - 8, 13, armed ? DETON_RED : (linked ? DETON_OK : 0xFF6A7480),
                fMonoBold(8));
        hline(0, 18, LW, armed ? DETON_RED : 0xFF2A1418);

        if (!linked) {
            drawDetonatorNoLink(ms);
            return;
        }
        if (!armed) {
            drawDetonatorStandby(d, ms);
            return;
        }

        // ---------- 起爆中：全屏为倒计时让路 ----------
        boolean flash = ((ms / 110L) & 1L) == 0L;
        boolean lastTen = remain <= 10.0F;

        // 大字倒计时（mm:ss），最后 10 秒整块反色闪烁
        int whole = (int) Math.ceil(remain);
        String clock = String.format(java.util.Locale.ROOT, "%02d:%02d", whole / 60, whole % 60);
        if (flash && lastTen) {
            rect(12, 52, LW - 24, 66, 0xFFB00000);
        }
        textCenter(clock, 104, (flash && lastTen) ? 0xFFFFFFFF : DETON_RED, fMonoBold(56));

        // 十分位：只在这 30 秒内跳，给"真的在走"的实感
        String tenth = String.format(java.util.Locale.ROOT, ".%d",
                Math.max(0, (int) ((remain - Math.floor(remain)) * 10.0D)));
        textCenter(tenth, 126, (flash && lastTen) ? 0xFFFFB0B0 : DETON_DIM, fMono(12));

        textCenter("距 起 爆", 42, DETON_TXT, fCjk(11));
        textCenter("DETONATION IN PROGRESS", 144, DETON_DIM, fMono(7));

        // 引信条：随剩余秒数收缩（满格 = 30 秒）
        int bw = LW - 44;
        int bx = 22;
        int by = 154;
        float full = Math.max(1.0F, com.jiezhimod.dfc.OverlayBanner.DETONATE_FUSE_SECONDS);
        float ratio = Math.max(0.0F, Math.min(1.0F, remain / full));
        rect(bx, by, bw, 5, 0xFF22090C);
        int fill = Math.round(bw * ratio);
        if (fill > 0) {
            rect(bx, by, Math.max(2, fill), 5, flash ? DETON_RED : DETON_AMBER);
        }
        // 每 1/6 一格刻度：一眼能看出"还剩几段"
        for (int i = 1; i < 6; i++) {
            rect(bx + bw * i / 6, by - 2, 1, 9, 0xCC000000);
        }

        String warn = lastTen ? "立即撤离 · 掩体无效" : "撤离半径 512 m";
        textCenter(warn, 176, lastTen ? (flash ? 0xFFFFFFFF : DETON_RED) : DETON_TXT, fCjk(9));
    }

    /** 未接入数据源：给一句"接线去"，别让玩家以为屏坏了 */
    private void drawDetonatorNoLink(long ms) {
        int cy = LH / 2;
        int pulse = (int) (90 + 80 * Math.sin(ms / 420.0D));
        ovalStroke(LW / 2 - 26, cy - 40, 52, 52, (Math.max(30, pulse) << 24) | 0x8A2A2A, 2);
        textCenter("未接入", cy + 2, 0xFF9A9A9A, fCjkBold(20));
        textCenter("用激光链接器绑定 DFC 核心", cy + 26, 0xFF6A6A6A, fCjk(9));
        textCenter("蹲下右键核心 → 右键本屏", cy + 40, 0xFF4A4A4A, fCjk(8));
    }

    /** 待命：没有下达起爆指令时的常态 —— 冷、静，但保持危险感 */
    private void drawDetonatorStandby(DfcSnapshot d, long ms) {
        int cy = LH / 2;
        // 呼吸的琥珀环：频率比倒计时慢得多，形成"安静但有电"的对比
        int pulse = (int) (40 + 55 * Math.sin(ms / 900.0D));
        ovalStroke(LW / 2 - 34, cy - 62, 68, 68, (Math.max(20, pulse) << 24) | 0xFFA22A, 2);
        textCenter("待 命", cy - 18, DETON_AMBER, fCjkBold(34));
        textCenter("STANDBY", cy + 4, DETON_DIM, fMono(11));

        hline(28, cy + 22, LW - 56, 0xFF3A1E14);
        textCenter("起爆指令未下达", cy + 40, DETON_TXT, fCjk(10));
        textCenter("核心状态 " + (d.destroyed ? "已损毁" : "正常")
                + " · 坍缩度 " + DfcFormat.percent(d.collapsing),
                cy + 56, 0xFF8A7A72, fCjk(8));
        textCenter("JDFTS-OS // ARM CONTROL", LH - 14, 0xFF4A2222, fMono(6));
    }

    /** 黄黑危险斜纹边框（会朝一个方向缓慢流动，像警戒带在卷动） */
    private void hazardBorder(long ms) {
        int step = 12;
        int phase = (int) ((ms / 60L) % (step * 2L));
        int y = 22;
        int h = LH - 26;
        // 左右两条竖带
        for (int side = 0; side < 2; side++) {
            int x = side == 0 ? 0 : LW - 6;
            rect(x, 0, 6, LH, 0xFF1A1206);
            for (int i = -1; i < h / step + 1; i++) {
                int yy = y + i * step + phase;
                if (yy < 0 || yy > LH) {
                    continue;
                }
                rect(x, yy, 6, 6, 0xFFFFB000);
            }
        }
        // 顶部与底部的细带
        rect(0, LH - 4, LW, 4, 0xFF1A1206);
        for (int x = -step; x < LW; x += step * 2) {
            rect(x + phase, LH - 4, step, 4, 0xFFFFB000);
        }
    }

    // ==================== 画面转场：logo 左滑出 / 主界面右滑入 ====================

    /**
     * 主界面首帧的转场。
     *
     * <p>需求原话："屏幕界面向左滑出，主界面从右滑入"。做法是把整页当作一张画片：
     * logo 页按 {@code -shift} 平移（越走越靠左），主界面按 {@code +LW-shift} 平移
     * （从右侧进入）。两者拼起来正好铺满，不需要裁剪 —— 位移量加起来恒等于 LW。</p>
     *
     * <p>为什么不拍两张 BufferedImage 再交叉淡入：多一次 1.7MB 的整屏拷贝，
     * 而这里只是 Graphics2D 变换，零额外内存。</p>
     */
    private void drawPageTransition(long ms, int page, DfcSnapshot data, List<String> events) {
        float sp = ScreenLayout.slideProgress(ms);
        if (sp >= 1.0F) {
            drawPage(page, data, events, ms);
            return;
        }
        java.awt.geom.AffineTransform base = g.getTransform();
        // 位移方向由 ScreenLayout 两个纯函数给（离线自测能钉住"0ms 时 logo 在屏内、
        // 260ms 时主界面在屏内"）—— 别再手算 (1 - sp) * LW，那是反的（见 logoSlideX 注释）。
        int logoX = ScreenLayout.logoSlideX(ms);
        int pageX = ScreenLayout.pageSlideX(ms);

        // 左：品牌页向左退场（用定格帧，避免它的进度条在滑出时还在动）
        g.translate(logoX * SS, 0);
        drawLogo(ScreenLayout.LOGO_MS);
        g.setTransform(base);

        // 右：目标页从右边进场
        g.translate(pageX * SS, 0);
        drawPage(page, data, events, ms);
        g.setTransform(base);
    }

    /** 主界面各页的分派（原来写在 render() 里，抽出来给转场复用） */
    private void drawPage(int page, DfcSnapshot data, List<String> events, long ms) {
        if (page == PAGE_COMPONENTS) {
            drawComponents(data);
        } else if (page == PAGE_CUSTOM) {
            drawCustom(data);
        } else if (page == PAGE_GRAPH) {
            drawGraph(data, ms);
        } else if (page == PAGE_LABEL) {
            drawLabel(data);
        } else if (page == PAGE_LASER) {
            drawLaser(data);
        } else if (page == PAGE_DETON) {
            drawDetonator(data, ms);
        } else {
            drawMain(data, events);
        }
    }

    // ==================== 画面：主界面 ====================

    private void drawMain(DfcSnapshot d, List<String> events) {
        // 【核心开始崩溃 = 整块屏进入报警态】
        // collapsing 是 0~1 的熔毁进度（作者代码 clamp(1 - explosionIn/120, 0, 1)），
        // 只要它一离开 0 就说明"已经在崩了"，此刻立刻：中栏核心变黄 + 面板转红 + 顶上闪 "!!"。
        // 判定本身走 ScreenLayout.alertActive()，好让离线自测能钉住"未连接 / 未到工作温度不许报警"。
        this.alert = ScreenLayout.alertActive(d);
        this.themeLine = this.alert ? ALERT_LINE : LINE;
        this.themeTitle = this.alert ? ALERT_TXT : TXT_DIM;

        drawHeader(d, null);

        // 【离线态】反应堆温度不到 100°C（含刚放下、已停堆降温）时，全屏改画"离线"页。
        // 为什么不是"照常画数据、只加个角标"：冷堆的每一项读数都是 0
        // （稳定度 0 / 能量 0 / 坍缩 0），照常画出来就是满屏的 0 和绿色"正常"，
        // 操作员根本分不清"堆没开"和"堆在正常运行但负载为零"。
        if (ScreenLayout.offline(d)) {
            drawOffline(d);
            return;
        }

        drawTempBlock(COL_L_X, ROW_TOP, COL_L_W, d);            // 23..77
        drawStabBlock(COL_L_X, 83, COL_L_W, d);                 // 83..127
        drawEnergyBlock(COL_L_X, 133, COL_L_W, d);              // 133..188

        drawDial(COL_M_X, ROW_TOP, COL_M_W, d);                 // 23..103
        drawRuntimeBlock(COL_M_X, 109, COL_M_W, d);             // 109..188

        drawEventLog(COL_R_X, ROW_TOP, COL_R_W, events);        // 23..188
    }

    /**
     * 离线页：反应堆还没到工作温度。
     *
     * 只给三样"判断为什么离线"必需的信息 —— 温度（离 100°C 还有多远）、
     * 稳定度、运行时长（温度归零后已清零），外加一句门槛提示。
     * 稳定度这里显示的就是 0，但**不是"危急"**（需求原话："0 度时稳定度为 0 时不显示危急"），
     * 所以这一页一律用中性灰，不出现任何红色报警元素。
     */
    private void drawOffline(DfcSnapshot d) {
        textCenter("离线", 92, WARN, fCjkBold(30));
        textCenter("OFFLINE", 114, TXT_DIM, fMono(12));

        hline(40, 126, LW - 80, themeLine);

        int iw = 120;
        int x = (LW - iw) / 2;
        row(x, 144, iw, "温度", DfcFormat.temperature(d.temperature), WARN);
        row(x, 157, iw, "稳定度", DfcFormat.stabilization(d.stabilization), TXT_DIM);
        row(x, 170, iw, "运行时长", DfcFormat.duration(d.ticks), TXT_DIM);

        textCenter("反应堆温度达到 " + DfcFormat.temperature(ScreenLayout.ONLINE_MIN_TEMP)
                + " 后才进入在线状态", 186, TXT_DIM, fCjk(9));
    }

    /**
     * 顶栏（核心页 / 部件页用）。
     * {@code suffix} 是数据源名后面的小标（"· 部件监视"），传 null 表示不加。
     */
    private void drawHeader(DfcSnapshot d, String suffix) {
        drawHeader(d, suffix, null, null, 0);
    }

    /**
     * 顶栏通用实现。
     *
     * @param suffix      数据源名后面的小标，null = 不加
     * @param title       覆盖左边的标题；null = 用数据源名
     * @param status      覆盖右边的状态词；null = 按"未连接 / 离线 / 已连接"三态自动判断
     * @param statusColor 与 status 配对的状态灯颜色（status 为 null 时忽略）
     */
    private void drawHeader(DfcSnapshot d, String suffix, String title, String status, int statusColor) {
        rect(0, 0, LW, HEADER_H, this.alert ? ALERT_BG : PANEL);
        hline(0, HEADER_H, LW, this.alert ? ALERT_LINE : LINE);

        int nameColor = this.alert ? ALERT_TXT : TXT;
        Font nf = fCjkBold(11);
        String name = title != null ? title : ScreenLayout.sourceName(d);
        text(name, 6, 13, nameColor, nf);

        if (suffix != null && !suffix.isEmpty()) {
            int nx = 6 + textWidthLog(name, nf) + 6;
            text(suffix, nx, 13, this.alert ? ALERT_TXT : CYAN, fCjk(10));
        }

        int color;
        if (status == null) {
            // 三态：未连接（没绑数据源）/ 离线（绑了但温度不到 100°C）/ 已连接。
            // 只分两态的话，"绑了但冷堆"会显示成绿色的"已连接"，
            // 而画面上一片 0 —— 玩家会以为屏坏了。
            if (d == null || !d.linked) {
                status = "未连接";
                color = CRIT;
            } else if (!ScreenLayout.online(d)) {
                status = "离线";
                color = WARN;
            } else {
                status = "已连接";
                color = OK;
            }
        } else {
            color = statusColor;
        }
        Font sf = fCjk(10);
        textRight(status, LW - 8, 13, color, sf);
        rectRight(LW - 8 - textWidthLog(status, sf) - 10, 5, 5, 9, color);

        if (this.alert) {
            drawAlertMark();
        }
    }

    /**
     * 顶栏正中的闪烁 "!!"。
     *
     * 屏幕吊在天花板上，玩家常常是"一抬头扫一眼"，所以报警需要一个
     * **不依赖读数字**的信号：会闪的感叹号。亮/灭各 {@link #BLINK_MS}/2，
     * 用墙钟而不是开机时间轴 —— 报警和"开机多久"无关，任何时候都该在闪。
     * 底色垫一块深红，保证在浅色内容上也看得见。
     */
    private void drawAlertMark() {
        // 闪烁相位取本帧的渲染相位（开机态 = sinceOnMs），不读挂钟：
        // 读挂钟会让"同一时刻导出两帧"永远得到同一张图，闪不闪根本验证不了。
        if (!ScreenLayout.blinkOn(this.framePhaseMs, BLINK_MS)) {
            return;   // 灭的那半周期
        }
        int cx = LW / 2;
        Font f = fCjkBold(14);
        int tw = textWidthLog("!!", f);
        rect(cx - tw / 2 - 5, 2, tw + 10, HEADER_H - 4, 0xFF5A0F0F);
        text("!!", cx - tw / 2, 15, 0xFFFFD2D2, f);
        // 整屏再套一圈闪烁红边：从两三层楼外也能一眼看出"这台在报警"
        glowFrame(LW, LH, 0xFFB32222);
    }

    /**
     * 温度块。四个数据：当前温度（大字）、状态、变化率、熔点上限。
     *
     * 温度数值用 {@link #fitMono} 自适应字号填满栏宽 —— DFC 的温度可能是个位数，
     * 也可能是 "124.7k°C" 这种八字符，固定字号必然在某个区间溢出或留白。
     *
     * 【未连接时要显示"--"而不是 0】0 是个合法读数，一旦拿它去判等级，
     * 0°C 会被判成"正常"（绿）、0% 稳定度会被判成"危急"（红）——
     * 全是假警报，比不显示更糟。
     */
    private void drawTempBlock(int x, int y, int w, DfcSnapshot d) {
        panel(x, y, w, 54);
        text("温度", x + 4, y + 14, themeTitle, fCjk(10));

        if (!d.linked) {
            text("--", x + 4, y + 38, TXT_DIM, fMonoBold(21));
            text("未绑定数据源", x + 4, y + 51, TXT_DIM, fCjk(9));
            return;
        }

        String rate = DfcFormat.rate(d.tempDelta);
        textRight(rate, x + w - 4, y + 14, d.tempDelta > 0.001D ? WARN : CYAN, fMono(9));

        // 阈值可被调试棒改（d.warnTemp / d.critTemp），走同一口子
        int level = DfcFormat.heatLevel(d);
        int color = level == 2 ? CRIT : (level == 1 ? WARN : OK);
        String t = DfcFormat.temperature(d.temperature);
        text(t, x + 4, y + 38, color, fitMono(t, w - 8, 21, 12, true));

        // 底行只留"熔点 + 上限"。
        // 【为什么把热工状态词从这一行摘掉】数值统一保留 2 位小数之后，
        // "6000.00°C" 比原来的 "6000°C" 宽了一截，而这一行只有 74 逻辑像素：
        // 左边"熔点"（18）+ 中间数值（44）+ 右边"正常"（18）必然糊成一团
        // （离屏图上就是 "熔点 6000.00°C正常" 挤在一起）。
        // 温度状态本来就已经由大字的颜色表达了，事件日志里也会写"温度危急/温度回落 正常"，
        // 这里再挂一个词属于重复信息，去掉之后这一行终于读得清。
        String mpv = d.meltingPoint > 0 ? DfcFormat.temperature(d.meltingPoint) : "--";
        row(x + 4, y + 51, w - 8, "熔点", mpv, TXT_DIM);
    }

    /**
     * 稳定度块：数值 + 进度条。满标度 10 见 {@link DfcFormat#STAB_FULL_SCALE}。
     *
     * 【量纲】d.stabilization 是作者那边各稳定器累加的无量纲值（不是 0~1），
     * 必须先经 {@link DfcFormat#stabilizationRatio} 归一到满标度，否则永远 999%。
     */
    private void drawStabBlock(int x, int y, int w, DfcSnapshot d) {
        panel(x, y, w, 44);
        text("稳定度", x + 4, y + 14, themeTitle, fCjk(10));

        if (!d.linked) {
            textRight("未绑定", x + w - 4, y + 14, TXT_DIM, fCjk(10));
            text("--", x + 4, y + 35, TXT_DIM, fMonoBold(20));
            bar(x + 4, y + 39, w - 8, 5, 0.0F, TXT_DIM);
            return;
        }

        double ratio = DfcFormat.stabilizationRatio(d.stabilization, d.stabilizers);
        // 带运行上下文的档位：停堆时 0 稳定度是"没开机"，不是"危急"。
        // 判据见 ScreenLayout.stabLevel —— 与事件日志用的是同一个口子。
        int lv = ScreenLayout.stabLevel(d);
        int color = lv == 2 ? CRIT : (lv == 1 ? WARN : OK);
        textRight(DfcFormat.stabLabel(lv), x + w - 4, y + 14, color, fCjk(10));

        String s = DfcFormat.stabilization(d.stabilization);
        text(s, x + 4, y + 35, color, fitMono(s, w - 8, 20, 12, true));

        bar(x + 4, y + 39, w - 8, 5, (float) ratio, color);
    }

    /**
     * 能量块。四个数据：储能 / 输出 / 输入 / 增益。
     *
     * 【单位一律 SPK，不是 HE】这几个量在这条链路上从头到尾只有 SPK 一种单位
     * （作者自己的 CoreGUI 就是 {@code containedEnergy * 1000 + "SPK"}）。
     * 早期版本走 {@code DfcFormat.energy()} 显示成 HE，量级和游戏本体差 1000 倍。
     * 换算与口径都封在 {@link DfcFormat#spk}/{@link DfcFormat#spkRate} 里。
     *
     * "增益" 是 {@code potentialGain} —— **1 起步的倍率**（圆盘上那根指针的读数），
     * 不是能量，所以既不乘 1000 也不带单位。
     */
    private void drawEnergyBlock(int x, int y, int w, DfcSnapshot d) {
        panel(x, y, w, 55);
        text("能量", x + 4, y + 14, themeTitle, fCjk(10));
        if (d.linked && d.boosted) {
            textRight("增强", x + w - 4, y + 14, ACCENT, fCjk(10));
        }

        int iw = w - 8;
        boolean lk = d.linked;
        row(x + 4, y + 25, iw, "储能", lk ? DfcFormat.spk(d.containedEnergy) : "--",
                lk ? CYAN : TXT_DIM);
        row(x + 4, y + 34, iw, "输出", lk ? DfcFormat.spkRate(d.expellingEnergy) : "--",
                lk ? TXT : TXT_DIM);
        row(x + 4, y + 43, iw, "输入", lk ? DfcFormat.spkRate(d.incomingSpk) : "--",
                lk ? TXT : TXT_DIM);
        row(x + 4, y + 52, iw, "增益", lk ? DfcFormat.gainFactor(d.potentialGain) : "--",
                lk ? (d.gainedEnergy > 0 ? NEEDLE : TXT_DIM) : TXT_DIM);
    }

    /**
     * 中栏：堆芯状态盘。
     *
     * 【一块表盘只归一个量】早期版本把两个**互不相干**的量叠在同一块表盘上：
     * 刻度环的填充 = 堆芯崩溃程度 collapse，而指针 + 右上角金色读数 = 潜在增益 potentialGain。
     * 于是变成"同一根针指着一个数、同一圈环填着另一个数"，操作员读数前得先分辨
     * 自己看的到底是哪一项。需求原话："把潜在增益和崩溃程度分开，不要放一起"。
     *
     * 现在分工：
     *   - **刻度环的填充 + 底行百分比** = 堆芯崩溃程度 collapse（0~1 的熔毁进度，
     *     作者代码 {@code clamp(1 - explosionIn/120, 0, 1)}），36 格逐格点亮，颜色 绿→黄→红；
     *   - **顶行读数** = 稳定度（与左栏"稳定"块同口径、同档位色）；
     *   - **潜在增益**不再出现在这块表盘上 —— 它只留在左栏"能量"块第 4 行。
     *
     * 【指针为什么撤掉】那根针是照抄作者 CoreGUI 的潜在增益指针
     * （{@code angle = min((gain - 1) / 9, client_maxDial) * 360}），
     * 也就是**增益自己的**仪表；只要它还插在崩溃环里，"分开"就等于没做到。
     * {@link DfcFormat#gainRatio} 留着：将来若要给增益单开一格仪表，换算直接可用。
     *
     * 【为什么数字不在盘心】早期版本把 {@code percent(collapsing)} 放在盘心（15 号字），
     * 而盘心那块填充圆半径只有 R*3/5 —— "100.00%" 的宽度是它的两倍多，
     * 于是一串数字横穿同心圆环（放大图里看得非常明显）。
     * 现在盘心只留一个轴点，读数挪到面板顶行/底行，各占一条不重叠的横带。
     *
     * 【纵向分配】面板 23..103（高 80）：
     *   顶行基线 y+12（稳定度）      -> 字底约 y+14
     *   圆盘中心 y+40、半径 R=23     -> 圆盘上下缘 y+17 / y+63
     *   底行基线 y+76（崩溃百分比）  -> 字顶约 y+67
     * 三块之间各留 4px 左右，互不接触。
     */
    private void drawDial(int x, int y, int w, DfcSnapshot d) {
        panel(x, y, w, 80);
        int cx = x + w / 2;
        boolean lk = d.linked;

        float collapse = lk ? (float) Math.max(0.0D, Math.min(1.0D, d.collapsing)) : 0.0F;
        int lv = lk ? DfcFormat.collapseLevel(d.collapsing) : 0;
        int color = lk ? (lv == 2 ? CRIT : (lv == 1 ? WARN : OK)) : 0xFF1E2A34;

        // 【核心一开始崩溃就整盘转黄】盘面是最显眼的位置，操作员一眼扫到的就是它。
        // 崩溃过半后再进一步转红，形成 黄 -> 红 的加剧感（档位判定见 ScreenLayout.alertLevel）。
        //
        // 刻度环跟着一起变色：早期只有盘心变黄、刻度环还按 collapseLevel（>=50% 才降级）
        // 保持青色，于是同一块表盘上"心是黄的、圈是绿的"，读起来自相矛盾。
        int alertLv = ScreenLayout.alertLevel(d);
        if (alertLv > 0) {
            color = alertLv >= 2 ? CRIT : WARN;
        }

        // ---- 顶行：稳定度（这块盘上唯一那不是崩溃的读数） ----
        // 档位走 ScreenLayout.stabLevel（带运行上下文，与左栏"稳定"块同一个口子）——
        // 冷堆的 0 稳定度是"没开机"，不是"危急"。
        text("稳定度", x + 4, y + 12, themeTitle, fCjk(9));
        int slv = lk ? ScreenLayout.stabLevel(d) : -1;
        int sc = slv < 0 ? TXT_DIM : (slv == 2 ? CRIT : (slv == 1 ? WARN : OK));
        String sStab = lk ? DfcFormat.stabilization(d.stabilization) : "--";
        Font sf = fitMono(sStab, w - 8 - textWidthLog("稳定度", fCjk(9)) - 3, 10, 7, false);
        textRight(sStab, x + w - 4, y + 12, sc, sf);

        // ---- 圆盘：环的填充就是"崩溃程度"，与底行那个百分比是**同一个量** ----
        int cy = y + 40;
        int R = Math.min(w, 68) / 2 - 12;

        // 外圈轨道
        ovalStroke(cx - R, cy - R, R * 2, R * 2, themeLine, SS);
        // 36 格刻度画在轨道**内侧**（这样圆盘的外沿就是轨道本身，整体更紧凑）
        g.setStroke(new BasicStroke(SS * 1.0F));
        for (int i = 0; i < 36; i++) {
            // 0 格在**正上方**，顺时针 —— 格数直接就是崩溃程度，读数方向一目了然
            double a = -Math.PI / 2.0D + i * Math.PI / 18.0D;
            int r0 = R - 2;
            int r1 = R - (i % 3 == 0 ? 6 : 3);
            line(cx + (int) (Math.cos(a) * r0), cy + (int) (Math.sin(a) * r0),
                    cx + (int) (Math.cos(a) * r1), cy + (int) (Math.sin(a) * r1),
                    i / 36.0D < collapse ? color : 0xFF1B2C38);
        }
        g.setStroke(new BasicStroke(1.0F));
        // 内圈刻度盘底纹
        ovalStroke(cx - R * 3 / 5, cy - R * 3 / 5, R * 6 / 5, R * 6 / 5, 0xFF163040, SS);
        // 轴心（针撤掉后只留这个点，标明盘心在哪）
        // 颜色刻意用和"内圈底纹"同一个暗色 —— 上一版这里是亮灰(`TXT`)，
        // 没有针的时候那颗亮点就成了盘里唯一的焦点，像一颗掉了针留下的珠子。
        ovalFill(cx - 2, cy - 2, 4, 4, 0xFF163040);

        // ---- 底行：崩溃程度（这块表盘的主读数） ----
        // 颜色直接用上面那个 color（它已经把 alertLevel 算进去了），
        // 不要再单独按 collapseLevel 取一次 —— 否则报警态下会出现"环是红的、数是黄的"，
        // 同一个量两套档位。
        // 标签只能写"崩溃"两个字：中栏只有 70px，"崩溃程度"四个汉字加一个 12 号读数就顶出去了。
        text("崩溃", x + 4, y + 76, themeTitle, fCjk(9));
        String pct = lk ? DfcFormat.percent(d.collapsing) : "--";
        Font pf = fitMono(pct, w - 8 - textWidthLog("崩溃", fCjk(9)) - 3, 12, 9, true);
        textRight(pct, x + w - 4, y + 76, lk ? color : TXT_DIM, pf);
    }

    /**
     * 中栏下：运行时长与结构/稳定器状态。
     *
     * 稳定器那几个值（开关、功率等级、透镜）就是诅咒版
     * {@code MixinTileEntityCoreStabilizer.getQueryData()} 吐出来的东西 ——
     * 玩家在游戏里用控制面板读到的就是这一区，两边对得上才不会一头雾水。
     */
    private void drawRuntimeBlock(int x, int y, int w, DfcSnapshot d) {
        panel(x, y, w, 79);
        text("运行时长", x + 4, y + 14, themeTitle, fCjk(10));

        String dur = DfcFormat.duration(d.ticks);
        Font df = fitMono(dur, w - 8, 15, 11, true);
        g.setFont(df);
        FontMetrics fm = g.getFontMetrics(df);
        g.setColor(new Color(TXT, true));
        g.drawString(dur, (x + w / 2) * SS - fm.stringWidth(dur) / 2, (y + 34) * SS);

        int iw = w - 8;
        row(x + 4, y + 45, iw, "部件", d.componentCount + " 件",
                d.componentCount > 0 ? TXT : WARN);
        row(x + 4, y + 55, iw, "燃料", d.hasCore ? "已装入" : "缺失",
                d.hasCore ? OK : WARN);

        if (d.stabPresent) {
            row(x + 4, y + 65, iw, "稳定器",
                    d.stabActive ? "运行 L" + d.stabLevel : "关闭",
                    d.stabActive ? OK : WARN);
            row(x + 4, y + 75, iw, "透镜", lensText(d),
                    d.lensHealth >= 0.0F && d.lensHealth < 25.0F ? WARN : CYAN);
        } else {
            row(x + 4, y + 65, iw, "稳定器", "未接入", TXT_DIM);
        }
    }

    /**
     * 透镜那一行的值。
     *
     * 透镜类型名是诅咒版的枚举名（PYROCLASTIC / OMEGA...），长的能到 11 个字符，
     * 在 70 逻辑像素宽的栏里必然撞上"透镜"标签 —— 直接截到 6 字符，
     * 保留"能认出是哪种"的最小信息量，健康度用百分比跟在后面。
     */
    private static String lensText(DfcSnapshot d) {
        if (d.lensHealth < 0.0F) {
            return "无";
        }
        String name = d.lensType == null ? "?" : d.lensType;
        if (name.length() > 6) {
            name = name.substring(0, 6);
        }
        return name + " " + DfcFormat.percentRaw(d.lensHealth);
    }

    /** 右栏：事件日志 */
    private void drawEventLog(int x, int y, int w, List<String> events) {
        panel(x, y, w, 165);
        text("事件日志", x + 4, y + 14, this.alert ? ALERT_TXT : CYAN, fCjk(10));
        hline(x + 4, y + 18, w - 8, themeLine);

        int lineH = 11;
        int ty = y + 29;
        int bottom = y + 165 - 5;
        Font f = fCjk(9);
        int textW = w - 9;      // 左右各留一点边距
        int maxRows = (bottom - ty) / lineH + 1;

        // 【先折行，再决定从哪条事件开始画】
        // 一条事件可能占 2~3 行，所以"能显示几条事件"不能再用
        // 行数 = 事件数 来算。这里从**最后一条**往前铺，累计已用行数，
        // 直到超出可视区为止 —— 铺不下的事件直接丢掉（日志本来也就是滚动窗口，
        // 屏幕上显示的是"最近的几条"）。反向铺完之后再正向画，保证
        // 时间顺序仍然是从上到下。
        List<String> rows = new ArrayList<String>();
        List<Integer> colors = new ArrayList<Integer>();
        for (int i = events.size() - 1; i >= 0; i--) {
            String s = events.get(i);
            int color = TXT_DIM;
            if (s.startsWith("##") || s.startsWith("!!")) {
                color = CRIT;
            } else if (s.startsWith("!")) {
                color = WARN;
            } else if (s.startsWith("已连接") || s.startsWith("堆芯上线")) {
                color = OK;
            }
            List<String> parts = wrap(s, textW, f);
            // 一条事件最多占 3 行：占满整屏的日志不是日志，是正文
            if (parts.size() > 3) {
                parts = new ArrayList<String>(parts.subList(0, 3));
                parts.set(2, clip(parts.get(2), textW, f));
            }
            if (rows.size() + parts.size() > maxRows) {
                break;      // 这条塞不下了，更早的也一并放弃
            }
            // 反向插入到列表头，保持"早 -> 晚"的自上而下顺序
            for (int k = parts.size() - 1; k >= 0; k--) {
                rows.add(0, parts.get(k));
                colors.add(0, color);
            }
        }

        for (int i = 0; i < rows.size(); i++) {
            text(rows.get(i), x + 4, ty, colors.get(i), f);
            ty += lineH;
        }
    }

    // ==================== 画面：部件监视（第二页） ====================
    //
    // 布局与第一页共用同一套三栏：左 4..86 / 中 90..160 / 右 164..252，
    // 每栏上下两块（Row1 23..99，Row2 105..188）。六个区块：
    //   发射器 / 接收器 | 燃料 / 燃料喷射器 | 积蓄能量 / 能量抽取
    //
    // 【为什么全部是"合计"】一台反应堆周边可能挂十几台发射器，逐台列出来
    // 在 256x192 上根本放不下，操作员要的也只是"一共几台、总共多少"。

    private static final int PROW1_Y = ROW_TOP;
    private static final int PROW1_H = 76;
    private static final int PROW2_Y = 105;
    private static final int PROW2_H = 83;

    /**
     * 部件页专用的三栏布局。
     *
     * 【为什么不复用核心页的 82/70/88】核心页中栏要放圆盘，只能留 70；
     * 而这一页全是"标签 + 数值"的行，中栏 70 会让 "567.00 kSPK" 这种值被迫缩到
     * 逻辑 6 号字（肉眼已经很吃力）。这一页没有圆盘，三栏可以摊匀，
     * 每栏多出来的 8 个逻辑像素就够数值回到正常字号。
     */
    private static final int CP_L_X = 4;
    private static final int CP_L_W = 78;
    private static final int CP_M_X = 86;
    private static final int CP_M_W = 78;
    private static final int CP_R_X = 168;
    private static final int CP_R_W = 84;

    /** 部件页没有崩溃报警（那是核心页的职责），主题色一律恢复正常 */
    private void drawComponents(DfcSnapshot d) {
        this.alert = false;
        this.themeLine = LINE;
        this.themeTitle = TXT_DIM;

        drawHeader(d, "· 部件监视");

        // 右栏最宽，把需要"一行放下标签 + 名字 + 百分比"的燃料放这儿：
        // 窄栏里流体名会被压得只剩两三个字符（早期版本把 "DFC FUEL" 画成过 "DF.."）。
        drawEmitterBlock(CP_L_X, PROW1_Y, CP_L_W, d);
        drawStoredEnergyBlock(CP_M_X, PROW1_Y, CP_M_W, d);
        drawFuelBlock(CP_R_X, PROW1_Y, CP_R_W, d);

        drawReceiverBlock(CP_L_X, PROW2_Y, CP_L_W, d);
        drawBurstBlock(CP_M_X, PROW2_Y, CP_M_W, d);
        drawInjectorBlock(CP_R_X, PROW2_Y, CP_R_W, d);
    }

    /**
     * 部件页的块标题。
     *
     * 标题一律写**游戏语言文件里的官方中文名**（「DFC发射器」「DFC接收器」
     * 「DFC燃料喷射器」「DFC燃料」「DFC能量抽取」…），跟创造模式物品栏里对得上，
     * 玩家看到屏幕上的名字才知道它说的是哪台机器。
     *
     * 官方名比自造的两字标题长得多（「DFC燃料喷射器」= 3 字母 + 6 汉字），
     * 窄栏（中栏 78 / 右栏 84）里固定 10 号会直接顶出面板 —— 所以这里走
     * {@code fitCjk}：放得下就 10 号，放不下自动缩，绝不溢出。
     */
    private void blockTitle(String s, int x, int y, int w) {
        text(s, x, y, themeTitle, fitCjk(s, w - 8, 10, 7));
    }

    /** 发射器：台数（醒目）+ 工作中台数 / 功率档位之和 / 合计打出 SPK */
    private void drawEmitterBlock(int x, int y, int w, DfcSnapshot d) {
        panel(x, y, w, PROW1_H);
        blockTitle("DFC发射器", x + 4, y + 14, w);

        if (!d.linked) {
            text("--", x + 4, y + 36, TXT_DIM, fMonoBold(19));
            text("未绑定数据源", x + 4, y + 50, TXT_DIM, fCjk(9));
            return;
        }
        String big = d.emitterCount + " 台";
        text(big, x + 4, y + 36, d.emitterCount > 0 ? CYAN : TXT_DIM,
                fitCjk(big, w - 8, 19, 12));
        int iw = w - 8;
        row(x + 4, y + 50, iw, "工作", d.emitterActiveCount + " 台",
                d.emitterActiveCount > 0 ? OK : TXT_DIM);
        row(x + 4, y + 61, iw, "档位", String.valueOf(d.emitterWatts), TXT);
        row(x + 4, y + 72, iw, "输出", DfcFormat.si(d.emitterSpk, "SPK"), TXT);
    }

    /** 接收器：台数 + 合计已接收 / 台均 */
    private void drawReceiverBlock(int x, int y, int w, DfcSnapshot d) {
        panel(x, y, w, PROW2_H);
        blockTitle("DFC接收器", x + 4, y + 14, w);

        if (!d.linked) {
            text("--", x + 4, y + 38, TXT_DIM, fMonoBold(19));
            text("未绑定数据源", x + 4, y + 52, TXT_DIM, fCjk(9));
            return;
        }
        String big = d.receiverCount + " 台";
        text(big, x + 4, y + 38, d.receiverCount > 0 ? CYAN : TXT_DIM,
                fitCjk(big, w - 8, 19, 12));
        int iw = w - 8;
        row(x + 4, y + 54, iw, "合计接收", DfcFormat.si(d.receiverJoules, "J"), TXT);
        double avg = d.receiverCount > 0 ? d.receiverJoules / d.receiverCount : 0.0D;
        row(x + 4, y + 66, iw, "台均", DfcFormat.si(avg, "J"), TXT_DIM);
        // 第三行放"没有接收器"这件事本身 —— 比硬塞一个无从解释的比率有用得多
        row(x + 4, y + 78, iw, "状态",
                d.receiverCount > 0 ? "在线" : "无", d.receiverCount > 0 ? OK : TXT_DIM);
    }

    /** 燃料：核心自带的两个燃料罐（类型 + 液位条 + 百分比） */
    private void drawFuelBlock(int x, int y, int w, DfcSnapshot d) {
        panel(x, y, w, PROW1_H);
        // 标题里带"罐"，行标签就能只用 A / B 一个字母 ——
        // 一个汉字省下来的宽度足够让 "DFC FUEL" 这种长流体名完整显示。
        // 名字用官方的那条（`trait.dfcFuel` = 「DFC燃料」），加个"罐"字说明这里画的是罐。
        blockTitle("DFC燃料罐", x + 4, y + 14, w);

        boolean lk = d.linked;
        drawTankRow(x + 4, y + 30, w - 8, "A", lk ? d.fuelTypeA : "--",
                lk ? d.fuelRatioA : 0.0D, lk);
        drawTankRow(x + 4, y + 54, w - 8, "B", lk ? d.fuelTypeB : "--",
                lk ? d.fuelRatioB : 0.0D, lk);
    }

    /**
     * 一行燃料罐：标签 + 流体名 + 百分比 + 液位条。
     * 流体名先缩字号、实在塞不下才裁切 —— DFC 的燃料名可能是 "DFC FUEL" 这种，
     * 固定字号硬裁会变成 "DF.."，等于没显示。
     */
    private void drawTankRow(int x, int y, int w, String label, String name, double ratio, boolean lk) {
        Font lf = fCjk(9);
        text(label, x, y, themeTitle, lf);

        Font pf = fMono(9);
        // 未连接时百分比也要显示 "--"：0% 是个合法读数，
        // 单独摆在那里会被读成"罐是空的"，而真相是"根本没接上数据源"。
        String pct = lk ? DfcFormat.percent(ratio) : "--";
        int pctW = textWidthLog(pct, pf);
        textRight(pct, x + w, y, lk ? TXT : TXT_DIM, pf);

        int nameX = x + textWidthLog(label, lf) + 5;
        int nameMax = Math.max(6, (x + w) - pctW - 5 - nameX);
        String nm = name == null ? "--" : name;
        Font nf = fitMono(nm, nameMax, 9, 6, false);
        if (g.getFontMetrics(nf).stringWidth(nm) > nameMax * SS) {
            nm = clip(nm, nameMax, nf);
        }
        text(nm, nameX, y, lk ? CYAN : TXT_DIM, nf);

        // 液位条：快见底（<15%）转黄，提醒该加燃料了
        int barColor = !lk ? TXT_DIM : (ratio < 0.15D ? WARN : CYAN);
        bar(x, y + 4, w, 6, lk ? (float) ratio : 0.0F, barColor);
    }

    /** 燃料喷射器：台数 + 合计储液 / 台均 */
    private void drawInjectorBlock(int x, int y, int w, DfcSnapshot d) {
        panel(x, y, w, PROW2_H);
        blockTitle("DFC燃料喷射器", x + 4, y + 14, w);

        if (!d.linked) {
            text("--", x + 4, y + 38, TXT_DIM, fMonoBold(19));
            text("未绑定数据源", x + 4, y + 52, TXT_DIM, fCjk(9));
            return;
        }
        String big = d.injectorCount + " 台";
        text(big, x + 4, y + 38, d.injectorCount > 0 ? CYAN : TXT_DIM,
                fitCjk(big, w - 8, 19, 12));
        int iw = w - 8;
        row(x + 4, y + 54, iw, "储液", DfcFormat.si(d.injectorFuel, "mB"), TXT);
        double avg = d.injectorCount > 0 ? d.injectorFuel / d.injectorCount : 0.0D;
        row(x + 4, y + 66, iw, "台均", DfcFormat.si(avg, "mB"), TXT_DIM);
        row(x + 4, y + 78, iw, "连接率",
                d.emitterCount + d.receiverCount + d.injectorCount + " 件", TXT_DIM);
    }

    /**
     * 核心能量：当前值 + 相对满刻度的进度条（单位 SPK，见 DfcFormat.spk）。
     *
     * 标题用「DFC能量」：这一项在游戏语言文件里**没有**现成的名字
     * （作者 CoreGUI 直接写英文 "Contained Energy"），所以取官方缩写 DFC + 一个中性词，
     * 和旁边那块「DFC能量抽取」成对。
     */
    private void drawStoredEnergyBlock(int x, int y, int w, DfcSnapshot d) {
        panel(x, y, w, PROW1_H);
        blockTitle("DFC能量", x + 4, y + 14, w);

        if (!d.linked) {
            text("--", x + 4, y + 38, TXT_DIM, fMonoBold(19));
            text("未绑定数据源", x + 4, y + 52, TXT_DIM, fCjk(9));
            return;
        }
        String v = DfcFormat.spk(d.containedEnergy);
        text(v, x + 4, y + 38, CYAN, fitMono(v, w - 8, 19, 12, true));

        // 满刻度照抄作者 CoreGUI 的那根条：containedEnergy / 100000
        // （不用 getDFCMaxEnergy 的原因见 DfcFormat.CORE_ENERGY_BAR_SCALE 的注释）
        double ratio = d.containedEnergy / DfcFormat.CORE_ENERGY_BAR_SCALE;
        bar(x + 4, y + 44, w - 8, 7, (float) Math.max(0.0D, Math.min(1.0D, ratio)), CYAN);

        row(x + 4, y + 62, w - 8, "满格", DfcFormat.spk(DfcFormat.CORE_ENERGY_BAR_SCALE), TXT_DIM);
        row(x + 4, y + 72, w - 8, "爆堆", DfcFormat.spk(DfcFormat.CORE_FAILSAFE),
                d.containedEnergy >= DfcFormat.CORE_FAILSAFE ? CRIT : TXT_DIM);
    }

    /**
     * DFC能量抽取：最近 1 秒**从核心抽走**的能量之和（作者 CoreGUI 的 "Expelling Energy" 同口径）。
     *
     * 【标题为什么叫「抽取」而不是整合包里的「能量爆发」】
     * {@code subtitles.block.dfc.energyburst=DFC能量爆发} 是核心放能那一声的字幕，
     * 挂在屏幕上容易被理解成"核心要炸了"。按玩家要求改成「DFC能量抽取」——
     * 读数本身的语义没变（每秒吐给接收器的能量总和），只是换了个不吓人的说法。
     */
    private void drawBurstBlock(int x, int y, int w, DfcSnapshot d) {
        panel(x, y, w, PROW2_H);
        blockTitle("DFC能量抽取", x + 4, y + 14, w);

        if (!d.linked) {
            text("--", x + 4, y + 40, TXT_DIM, fMonoBold(19));
            text("未绑定数据源", x + 4, y + 54, TXT_DIM, fCjk(9));
            return;
        }
        String v = DfcFormat.spkRate(d.expellingEnergy);
        text(v, x + 4, y + 40, d.expellingEnergy > 0.0D ? WARN : TXT_DIM,
                fitMono(v, w - 8, 18, 11, true));

        // 爆发强度条：以"一直在满刻度的输出"为满格，给个直观量级
        double ratio = d.expellingEnergy / DfcFormat.CORE_ENERGY_BAR_SCALE;
        bar(x + 4, y + 46, w - 8, 7,
                (float) Math.max(0.0D, Math.min(1.0D, ratio)), WARN);

        // 标签只写"台均"：中文字族里 "台均SPK" 的宽度会把数值挤到只能裁切，
        // 单位已经在数值里了（"3.40 MSPK/s"）。
        double per = d.receiverCount > 0 ? d.expellingEnergy / d.receiverCount : 0.0D;
        row(x + 4, y + 64, w - 8, "台均",
                d.receiverCount > 0 ? DfcFormat.spkRate(per) : "--", TXT_DIM);
        // 输入（增强打进来的那一份）—— 与核心页同口径，两页对得上
        row(x + 4, y + 74, w - 8, "输入",
                d.incomingSpk > 0.0D ? DfcFormat.spkRate(d.incomingSpk) : "--",
                d.incomingSpk > 0.0D ? ACCENT : TXT_DIM);
    }

    // ==================== 画面：自定义数据列表（第三页） ====================
    //
    // 需求："一个自定义显示屏，最多可以显示 8 个数据 …… 中有列表显示 8 个数据，可以删除数据"。
    // 删除在 GUI 里做（那里才有鼠标），屏幕上只负责"把 8 条读出来"。
    //
    // 【为什么是 8 行单列，而不是 2 列 x 4 行】每行要放下"设备名 · 数据名"和
    // "当前值 / 满值"两段信息。2 列时每列只有 124 逻辑像素，"储液罐 · 柴油" 后面
    // 就再也塞不下 "12.34 kmB / 24.00 kmB"；单列 248 像素宽，两边都放得下，
    // 而且从上往下一行一行扫，读起来就是一张清单。

    /** 自定义页的行高（8 行 × 20 = 160，正好落在 23..183） */
    private static final int CROW_TOP = ROW_TOP;
    private static final int CROW_H = 20;

    private void drawCustom(DfcSnapshot d) {
        // 自定义页不参与崩溃报警：它盯的是储罐和电池，跟堆芯坍缩没有关系。
        // 主题色复位成正常，免得从核心页切页过来时残留红色。
        this.alert = false;
        this.themeLine = LINE;
        this.themeTitle = TXT_DIM;

        List<DfcWatch> list = d.watches;
        // 【顶栏不能沿用"已连接/未连接"】那是"有没有绑上反应堆"的意思。
        // 自定义屏盯的是外部设备，跟反应堆没关系 —— 一块只接了储罐的屏
        // 顶着一行红色"未连接"会让人以为它坏了。这一页改报"已用几个槽"。
        int used = list.size();
        drawHeader(d, null, "数据监视", used + " / " + DfcWatch.MAX + " 条", used > 0 ? OK : WARN);

        // 【一条都没有时整屏只画引导文案】照旧先铺 8 行"空"的话，
        // 正中间那三行会和提示文字叠在一起（离屏图上就是"空 尚未接入数据 空"糊成一团）。
        if (used == 0) {
            textCenter("尚未接入数据", 88, TXT_DIM, fCjk(15));
            // 【文案跟着交互改】原来写的是"蹲下右键本屏接入"，
            // 现在接入动作搬进了 GUI（把遥控器放进槽位点「添加」），
            // 屏幕上再写旧手法会把人引到一条已经不好用的路上。
            textCenter("右键本屏打开面板", 112, TXT_DIM, fCjk(9));
            textCenter("把 DFC 遥控器放入槽位后点「添加」", 126, TXT_DIM, fCjk(9));
            return;
        }

        Font idxF = fMono(9);
        Font nameF = fCjk(9);

        for (int i = 0; i < DfcWatch.MAX; i++) {
            int rowY = CROW_TOP + i * CROW_H;
            // 隔行一条极淡的底：8 行挤在一起，没有斑马纹很容易看串行
            if ((i & 1) == 0) {
                rect(4, rowY - 2, LW - 8, CROW_H - 2, 0x14FFFFFF);
            }
            text(String.valueOf(i + 1), 6, rowY + 11, 0xFF3E586B, idxF);

            if (i >= used) {
                text("空", 18, rowY + 11, 0xFF2E4456, nameF);
                continue;
            }

            DfcWatch w = list.get(i);
            String value = w.alive ? w.value : "离线";
            // 【含汉字的值必须走中文字族】"离线" 用等宽英文字体画出来是一排方块。
            Font vf = hasCjk(value) ? fitCjk(value, 110, 9, 7) : fitMono(value, 110, 9, 7, false);
            int vw = textWidthLog(value, vf);
            int leftMax = Math.max(20, (LW - 6 - vw - 6) - 18);
            String left = w.device + " · " + (w.name == null || w.name.isEmpty() ? "--" : w.name);
            text(clip(left, leftMax, nameF), 18, rowY + 11, w.alive ? TXT : TXT_DIM, nameF);
            textRight(value, LW - 6, rowY + 11, w.alive ? CYAN : CRIT, vf);

            if (w.alive && w.ratio >= 0.0D) {
                bar(18, rowY + 14, LW - 24, 3, (float) w.ratio, barColor(w.ratio));
            }
        }
    }

    /** 进度条配色：快见底（<15%）转黄，其余青色 */
    private static int barColor(double ratio) {
        return ratio < 0.15D ? WARN : CYAN;
    }

    // ==================== 画面：折线图（第四页） ====================
    //
    // 需求："2 个图表，显示发电量和温度折线图，初始区间为 0-100 度，
    // 当温度超过范围时，以最大的温度设置为区间，也就是现实中的样子。"
    //
    // 【版面】并排两张图，各占一半宽度：左温度、右发电量。两块屏本身是 4x3 格，
    // 玩家站在下面抬头看，两张图并排比上下叠放更符合"一眼扫过"的读法。
    //
    // 【纵轴】量程逻辑全在 GraphHistory 里（纯函数，离线自测有断言）：
    // 初始 0~100，观测到更高读数就把上界抬到一个"好看"的刻度（100 -> 150 -> 200 …）。
    // 量程被抬高时顶栏那个刻度值转成暖黄色，操作员能看出"现在不是固定量程"。

    /** 图表块上边界（顶栏下面留 4 像素） */
    private static final int G_TOP = 23;
    /** 图表块高度：23..187，底部留 5 像素给扫描线以外的空白 */
    private static final int G_H = 164;
    /** 左图（温度） */
    private static final int G_L_X = 4;
    /** 右图（发电量） */
    private static final int G_R_X = 130;
    /** 单张图宽度；130 + 122 = 252，右边留 4 像素，两张之间留 4 像素 */
    private static final int G_W = 122;
    /** 纵轴刻度文字占的左边距（曲线从它右边开始画） */
    private static final int GUTTER = 22;

    /**
     * 曲线页总入口。
     *
     * 【为什么要传 ms】采样的节拍要靠它（每 {@link GraphHistory#SAMPLE_MS} 毫秒一个点），
     * 而且这个时刻必须是**本屏自己的开机时间轴** —— 读挂钟会让离屏导出的两帧永远一样。
     */
    private void drawGraph(DfcSnapshot d, long ms) {
        // 曲线页不参与崩溃报警：它画的是历史形状，转成红色会和"过去的峰值"混起来。
        this.alert = false;
        this.themeLine = LINE;
        this.themeTitle = TXT_DIM;

        sampleGraph(d, ms);
        drawHeader(d, "· 曲线记录");

        boolean lk = d != null && d.linked;

        // 空状态文案：只分"没绑数据源"与"还没有采样点"两种。
        // **不再因为温度低于 100°C 就说"堆芯离线 无采样"** —— 见 sampleGraph 的说明，
        // 冷堆的温度是一条真实的读数，曲线照画。
        String empty = lk ? "等待数据" : "未绑定数据源";

        double temp = lk ? d.temperature : 0.0D;
        int receivers = lk ? d.receiverCount : 0;
        double pwr = lk ? GraphHistory.powerOf(d.receiverJoules, d.receiverCount,
                d.expellingSpk, d.expellingEnergy) : 0.0D;
        String pwrUnit = GraphHistory.powerUnit(receivers);

        drawChart(G_L_X, G_TOP, G_W, G_H, "温度", true,
                lk ? DfcFormat.temperature(temp) : "--",
                lk ? tempColor(d) : TXT_DIM, empty);
        drawChart(G_R_X, G_TOP, G_W, G_H, "发电量", false,
                lk ? DfcFormat.si(pwr, pwrUnit) : "--",
                lk ? PWR_LINE : TXT_DIM, empty);
    }

    /**
     * 往历史里补一个采样点。
     *
     * 【不足间隔就什么都不做】主界面重绘比采样快得多（刷新率调到 50ms 时差 10 倍），
     * 每帧都塞点会让 120 个格子在 6 秒内滚完，曲线上什么都看不出来。
     *
     * 【只有"未绑定数据源"才记断点】
     * v3.9.6 把"反应堆温度 &lt; 100°C（判离线）"也当成断点，实机反馈是
     * **升降温时曲线会被切成两段、左边空一大片，看上去像断层**：
     * 冷堆的温度 10.29°C 本来就是一条真实读数，没有理由不画。
     * 现在只在 {@code !linked}（真读不到数据源）时断开 —— 那才是"没有数据"。
     * 至于"这块屏连着的堆是不是凉着"，顶栏的状态灯已经说了。
     */
    private void sampleGraph(DfcSnapshot d, long ms) {
        if (graphLastSampleMs != Long.MIN_VALUE
                && ms - graphLastSampleMs < GraphHistory.SAMPLE_MS) {
            return;
        }
        if (d != null && d.linked) {
            graph.push(d.temperature, GraphHistory.powerOf(d.receiverJoules, d.receiverCount,
                    d.expellingSpk, d.expellingEnergy));
        } else {
            graph.pushGap();
        }
        graphLastSampleMs = ms;
    }

    /**
     * 温度实时值的配色：走和核心页同一套热工分级（正常绿 / 到「黄」阈值黄 / 到「红」阈值红）。
     *
     * <p>★ 必须吃**快照**而不是 {@code (temperature, meltingPoint)} —— 后者是"按熔点比例"
     * 的老口径，看不到调试棒设的自定义阈值。用错的话会出现：警示灯按自定义阈值变黄了，
     * 屏幕上的数字还是绿的（v5.8.8 实机）。</p>
     */
    private static int tempColor(DfcSnapshot d) {
        int lv = DfcFormat.heatLevel(d);
        return lv == 2 ? CRIT : (lv == 1 ? WARN : OK);
    }

    /**
     * 画一张折线图。
     *
     * @param tempSeries true = 画温度序列，false = 画发电量序列
     * @param value      标题行右边那个实时值（未连接时传 "--"）
     * @param emptyText  一个有效点都没有时，绘图区中央的提示语
     */
    private void drawChart(int x, int y, int w, int h, String title, boolean tempSeries,
                           String value, int valueColor, String emptyText) {
        panel(x, y, w, h);

        // ---------- 标题行：左边名字，右边实时值 ----------
        text(title, x + 5, y + 15, themeTitle, fCjkBold(10));
        Font vf = hasCjk(value) ? fitCjk(value, w - 48, 10, 8) : fitMono(value, w - 48, 10, 8, true);
        textRight(value, x + w - 5, y + 15, valueColor, vf);

        // ---------- 绘图区 ----------
        int px = x + 5;
        int py = y + 22;
        int pw = w - 10;
        int ph = h - 34;                      // 底部留 12 像素放窗口提示
        int cx = px + GUTTER;                 // 曲线起点（刻度文字之后）
        int cw = pw - GUTTER;
        int baseY = py + ph;                  // y = 0 的那条线

        rect(px, py, pw, ph, 0xFF060A0F);     // 比面板更暗的绘图底，让曲线浮起来

        double axisMax = tempSeries ? graph.tempAxisMax() : graph.powerAxisMax();
        double baseMax = tempSeries ? GraphHistory.TEMP_BASE_MAX : GraphHistory.POWER_BASE_MAX;
        boolean widened = axisMax > baseMax + 1e-9D;

        // 横向网格 + 纵轴刻度（k = 0 是最上面那条，也就是量程上界）
        for (int k = 0; k <= GraphHistory.DIVISIONS; k++) {
            int gy = py + ph * k / GraphHistory.DIVISIONS;
            rect(cx, gy, cw, 1, GRID_LINE);
            boolean top = k == 0;
            textRight(axisNum(GraphHistory.gridValue(axisMax, k)), cx - 2, gy + 3,
                    top && widened ? AXIS_TXT_HI : AXIS_TXT, fMono(7));
        }
        // 纵向网格（首尾两条就是绘图区边界，不用再画）
        for (int k = 1; k < GraphHistory.DIVISIONS; k++) {
            rect(cx + cw * k / GraphHistory.DIVISIONS, py, 1, ph, GRID_LINE);
        }

        // 右下角标：这块图装了多少秒的历史。窗口长度随刷新率变（见 GraphHistory 说明），
        // 所以不能写死 60 —— 玩家调慢刷新率后窗口会真的变长，屏幕得跟着说实话。
        long windowS = GraphHistory.CAPACITY * Math.max(GraphHistory.SAMPLE_MS, mainStepMs) / 1000L;
        textRight(windowS + "s", x + w - 5, y + h - 4, AXIS_TXT, fMono(7));

        // ---------- 曲线 ----------
        int n = graph.size();
        if (n <= 0 || !graph.hasData()) {
            // 提示语垫一块比绘图区更暗的底：一条横网格线正好从字中间穿过去，
            // 不垫的话 "未绑定数据源" 看起来像被划掉了。
            Font ef = fCjk(9);
            int ew = textWidthLog(emptyText, ef);
            int ey = py + ph / 2;
            rect(cx + (cw - ew) / 2 - 4, ey - 9, ew + 8, 14, 0xE0060A0F);
            textCenterIn(emptyText, cx, cw, ey + 3, TXT_DIM, ef);
            return;
        }

        // 最新的点贴着右边界，历史从右往左堆 —— 和真实记录仪一样，
        // 刚开机时曲线是从右边"长出来"的，而不是从左边慢慢爬。
        double perPt = cw / (double) (GraphHistory.CAPACITY - 1);
        // 【顶部留 2 像素】量程上界那一格正好是绘图区的上边框，读数顶到量程时
        // 曲线会压在那条网格线上（离屏图里看着像被切掉了半根线）。
        int span = Math.max(1, ph - 2);
        int[] xs = new int[n];
        int[] ys = new int[n];
        for (int i = 0; i < n; i++) {
            double v = tempSeries ? graph.tempAt(i) : graph.powerAt(i);
            xs[i] = cx + (int) Math.round(cw - (n - 1 - i) * perPt);
            if (Double.isNaN(v)) {
                ys[i] = Integer.MIN_VALUE;    // 断点
            } else {
                double r = axisMax <= 0.0D ? 0.0D : Math.max(0.0D, Math.min(1.0D, v / axisMax));
                ys[i] = baseY - (int) Math.round(span * r);
            }
        }

        int fillColor = tempSeries ? TEMP_FILL : PWR_FILL;
        int lineColor = tempSeries ? TEMP_LINE : PWR_LINE;
        int i = 0;
        while (i < n) {
            while (i < n && ys[i] == Integer.MIN_VALUE) {
                i++;                          // 跳过断点：折线在这里断开，不连成一条假线
            }
            int start = i;
            while (i < n && ys[i] != Integer.MIN_VALUE) {
                i++;
            }
            int end = i - 1;
            if (start > end) {
                break;
            }
            fillUnderProfile(xs, ys, start, end, baseY, fillColor);
            if (start == end) {
                ovalFill(xs[start] - 1, ys[start] - 1, 3, 3, lineColor);
            } else {
                polyline(xs, ys, start, end, lineColor, 1.6F);
            }
        }

        // 最新点的脉冲圆点：告诉操作员"这条线还在动"
        if (ys[n - 1] != Integer.MIN_VALUE) {
            int dot = ScreenLayout.blinkOn(framePhaseMs, 900L) ? 2 : 1;
            ovalFill(xs[n - 1] - dot, ys[n - 1] - dot, dot * 2 + 1, dot * 2 + 1, lineColor);
        }
    }

    /**
     * 纵轴刻度文字：不带单位（单位在标题行的实时值里已经有了），
     * 只用最少的字符表达量级 —— 刻度栏只有 22 逻辑像素宽（约 5 个字符）。
     *
     * 【为什么阈值放在 1e4 而不是 1e3】刻度值几乎都是"上万以内的 4 位数"
     * （2500 / 1875 / 625…），直接写全比缩写成 "1.3k" 精确得多 ——
     * 1250 写成 1.3k 是**四舍五入后的错数**，会被当成真实刻度去读。
     */
    private static String axisNum(double v) {
        double a = Math.abs(v);
        if (a >= 1.0e6D) {
            return trimNum(v / 1.0e6D) + "M";
        }
        if (a >= 1.0e4D) {
            return trimNum(v / 1.0e3D) + "k";
        }
        return trimNum(v);
    }

    private static String trimNum(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.05D) {
            return String.valueOf((long) Math.rint(v));
        }
        return String.format(java.util.Locale.ROOT, "%.1f", v);
    }

    /** 折线（逻辑坐标，内部 ×SS）。用 AWT 的 drawPolyline，线宽/圆角头由描边决定 */
    private void polyline(int[] xs, int[] ys, int from, int to, int argb, float thickness) {
        int n = to - from + 1;
        if (n < 2) {
            return;
        }
        int[] px = new int[n];
        int[] py = new int[n];
        for (int i = 0; i < n; i++) {
            px[i] = xs[from + i] * SS;
            py[i] = ys[from + i] * SS;
        }
        g.setColor(new Color(argb, true));
        g.setStroke(new BasicStroke(thickness * SS, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.drawPolyline(px, py, n);
        g.setStroke(new BasicStroke(1.0F));
    }

    /** 曲线到基线的面积填充（把曲线下方压暗一点，两条线隔着网格也分得清） */
    private void fillUnderProfile(int[] xs, int[] ys, int from, int to, int baseY, int argb) {
        int n = to - from + 1;
        if (n < 2) {
            return;
        }
        int[] px = new int[n + 2];
        int[] py = new int[n + 2];
        for (int i = 0; i < n; i++) {
            px[i] = xs[from + i] * SS;
            py[i] = ys[from + i] * SS;
        }
        px[n] = px[n - 1];
        py[n] = baseY * SS;
        px[n + 1] = px[0];
        py[n + 1] = baseY * SS;
        g.setColor(new Color(argb, true));
        g.fillPolygon(px, py, n + 2);
    }

    // ==================== 密码盘面板（第四种画法） ====================

    /**
     * 画密码盘。**和 DFC 三块屏共用同一张画布与纹理管线**，
     * 所以这里只需要关心"画什么"，不用再碰 GL。
     *
     * 画布 256×192，布局常量全部来自 {@link com.jiezhimod.keypad.KeypadLayout} ——
     * 渲染和"右键点到哪个键"用的是同一份数字，不会出现"看着按 5、实际输 6"。
     *
     * @param password 正确密码（画在便签纸上，玩家照着输）
     * @param buffer   已输入的数字串
     * @param length   密码位数
     * @param locked   是否已锁定
     * @param accepted 是否已通过验证
     * @param rejecting 刚输错（键盘描边闪红）
     */
    public void renderKeypad(String note, String buffer, int length, boolean locked,
                             boolean accepted, boolean rejecting, long nowMs) {
        long step = rejecting ? 120L : 250L;
        long bucket = nowMs / step;
        if (bucket == this.lastBucket && !this.pixelDirty) {
            return;
        }
        this.lastBucket = bucket;
        this.framePhaseMs = nowMs;
        this.alert = false;
        this.themeLine = LINE;

        g.setColor(new Color(BG, true));
        g.fillRect(0, 0, TEX_W, TEX_H);

        drawKeypadFace(note, buffer, length, locked, accepted, rejecting);

        drawScanlines();
        snapshotPixels();
        pixelDirty = true;
    }

    private void drawKeypadFace(String note, String buffer, int length, boolean locked,
                                boolean accepted, boolean rejecting) {
        // ---------- 顶部：标题 + 状态 ----------
        text("密码锁", 9, 18, 0xFFE6ECF2, fCjkBold(12));
        String state;
        int stateColor;
        if (locked) {
            state = "已锁定";
            stateColor = 0xFFE0736B;
        } else if (accepted) {
            state = "已通过";
            stateColor = 0xFF52E08A;
        } else {
            state = "待输入";
            stateColor = 0xFF7FA8C8;
        }
        textRight(state, 247, 18, stateColor, fCjk(10));
        hline(9, 24, 238, 0xFF243040);

        // ---------- 已输入的位（6 个格子） ----------
        int boxW = 24;
        int gap = 4;
        for (int i = 0; i < length; i++) {
            int bx = 9 + i * (boxW + gap);
            int by = 31;
            rect(bx, by, boxW, 20, 0xFF0E1620);
            rect(bx, by, boxW, 1, 0xFF2A3A4A);
            rect(bx, by + 19, boxW, 1, 0xFF2A3A4A);
            if (i < buffer.length()) {
                String d = String.valueOf(buffer.charAt(i));
                textCenterIn(d, bx, boxW, by + 15, 0xFFEAF2FA, fMonoBold(13));
            } else {
                // 空位画一条短横，比留白更能看出"还有几位没输"
                rect(bx + 8, by + 14, boxW - 16, 2, 0xFF22303E);
            }
        }

        // ---------- 键盘 ----------
        for (int i = 0; i < KeypadLayout.KEY_COUNT; i++) {
            int kx = KeypadLayout.keyX(i);
            int ky = KeypadLayout.keyY(i);
            int kw = KeypadLayout.KEY_W;
            int kh = KeypadLayout.KEY_H;

            int base = 0xFF16202B;
            int edge = rejecting ? 0xFFD05050 : 0xFF2E3F52;
            int fg = 0xFFE8F0F8;
            if (locked) {
                base = 0xFF1A1418;
                edge = 0xFF4A2A2E;
                fg = 0xFF6A5A5E;
            } else if (i == KeypadLayout.KEY_ENTER) {
                base = 0xFF1B3324;
                edge = 0xFF3E7A55;
                fg = 0xFF9BE8B6;
            } else if (i == KeypadLayout.KEY_CLEAR) {
                base = 0xFF2A1D18;
                edge = 0xFF6A4A32;
                fg = 0xFFE0B080;
            }

            rect(kx, ky, kw, kh, base);
            rect(kx, ky, kw, 1, edge);
            rect(kx, ky + kh - 1, kw, 1, edge);
            rect(kx, ky, 1, kh, edge);
            rect(kx + kw - 1, ky, 1, kh, edge);

            String label = KeypadLayout.label(i);
            int ty = ky + kh / 2 + 5;
            if (label.length() > 1) {
                textCenterIn(label, kx, kw, ty, fg, fCjk(10));
            } else {
                textCenterIn(label, kx, kw, ty, fg, fMonoBold(15));
            }
        }

        // ---------- 便签纸：把密码（或玩家自定义的文字）写给玩家看 ----------
        drawNote(note);

        if (locked) {
            textCenterIn("键盘已锁定", KeypadLayout.KEY_X, KeypadLayout.padRight() - KeypadLayout.KEY_X,
                    KeypadLayout.padBottom() + 12, 0xFFE0736B, fCjk(10));
        }
    }

    /**
     * 便签纸。**故意画成微微倾斜的** —— 一块贴在台面上的纸，
     * 正着摆反而像面板的一部分，倾斜一点才一眼看出"这是张便签"。
     */
    private void drawNote(String note) {
        int nx = KeypadLayout.NOTE_X;
        int ny = KeypadLayout.NOTE_Y;
        int nw = KeypadLayout.NOTE_W;
        int nh = KeypadLayout.NOTE_H;

        java.awt.Graphics2D g2 = (java.awt.Graphics2D) g;
        java.awt.geom.AffineTransform old = g2.getTransform();
        double cx = (nx + nw / 2.0D) * SS;
        double cy = (ny + nh / 2.0D) * SS;
        g2.rotate(Math.toRadians(-5.0D), cx, cy);

        // 纸：暖白底 + 一点阴影，边缘压一条浅色
        rect(nx + 2, ny + 2, nw, nh, 0x33000000);
        rect(nx, ny, nw, nh, 0xFFF3E7CC);
        rect(nx, ny, nw, 1, 0xFFFBFAF2);
        // 顶部一条浅红，像便签本上的胶条
        rect(nx, ny, nw, 6, 0xFFE8A9A0);

        text("开发者代码", nx + 5, ny + 18, 0xFF6A5A48, fCjk(8));
        // 正文可能是 6 位密码，也可能是玩家自己写的 8 个字（可能有汉字）——
        // 先用 fit 自适应，缩到最小还塞不下才裁切，绝不让它溢出便签。
        String body = note == null || note.isEmpty() ? "------" : note;
        int bodyMax = nw - 10;
        // 中文字族最小到 7 号：便签正文最多 8 个汉字，58 逻辑像素宽，
        // 8 号（每字约 8px）只能放下 7 个字，7 号才正好排得下 8 个。
        Font bf = hasCjk(body) ? fitCjk(body, bodyMax, 13, 7) : fitMono(body, bodyMax, 13, 8, true);
        if (g.getFontMetrics(bf).stringWidth(body) > bodyMax * SS) {
            body = clip(body, bodyMax, bf);
        }
        text(body, nx + 5, ny + 40, 0xFF2B2622, bf);
        hline(nx + 5, ny + 44, nw - 10, 0xFFC9BBA0);

        g2.setTransform(old);
    }

    // ==================== 覆盖弹窗（熔毁 / 引爆） ====================

    /** 当前正在显示的弹窗类型（0 = 不显示）。进出动画靠它做状态机 */
    private int overlayKind = OverlayBanner.KIND_NONE;
    /** 这一次弹窗出现的时刻（弹入动画起点） */
    private long overlayStartMs;
    /** 开始弹出的时刻；-1 = 还在显示中 */
    private long overlayHideStartMs = -1L;
    /** 剩余秒数（-1 = 没有倒计时） */
    private int overlaySeconds = -1;

    /**
     * 推进弹窗状态机并绘制。
     *
     * 【为什么要有状态机，而不是"有数据就画"】
     * 需求要"弹入有动画、消失也有动画"。如果只按快照判断，
     * 数据一消失画面就硬切 —— 看不出"它是被收走的"。
     * 所以这里记住第一次出现的时刻，并在数据消失后再维持 {@link OverlayBanner#OUT_MS} 播放收起。
     */
    private void drawOverlay(int want, DfcSnapshot data, long now) {
        if (want != OverlayBanner.KIND_NONE) {
            if (this.overlayKind != want) {
                this.overlayKind = want;
                this.overlayStartMs = now;
                this.overlayHideStartMs = -1L;
            }
            // 优先用服务端按"校准后的单位"算好的秒数；没有就退回按坍缩度反算
            float secs = want == OverlayBanner.KIND_DETONATE
                    ? data.secondsToDetonation : data.secondsToExplosion;
            this.overlaySeconds = secs >= 0.0F
                    ? (int) secs : OverlayBanner.remainSeconds(data.collapsing);
        } else if (this.overlayKind != OverlayBanner.KIND_NONE) {
            if (this.overlayHideStartMs < 0L) {
                this.overlayHideStartMs = now;
            }
            if (OverlayBanner.outProgress(now - this.overlayHideStartMs) >= 1.0F) {
                this.overlayKind = OverlayBanner.KIND_NONE;
                this.overlayHideStartMs = -1L;
                return;
            }
        } else {
            return;
        }

        float in = OverlayBanner.inProgress(now - this.overlayStartMs);
        float out = this.overlayHideStartMs < 0L ? 0.0F
                : OverlayBanner.outProgress(now - this.overlayHideStartMs);
        float alpha = Math.max(0.0F, in * (1.0F - out));
        if (alpha <= 0.02F) {
            return;
        }
        // 弹入从上方滑下、弹出往上方滑走 —— 方向一致，看起来像"被塞进去又抽走"
        float slide = (1.0F - in) * 26.0F - out * 26.0F;
        paintBanner(this.overlayKind, this.overlaySeconds, alpha, slide, now);
    }

    private void paintBanner(int kind, int seconds, float alpha, float slideY, long now) {
        if (kind == OverlayBanner.KIND_MELTDOWN_ACTIVE) {
            paintActiveStrip(seconds, alpha, now);
            return;
        }
        boolean melt = kind == OverlayBanner.KIND_MELTDOWN;
        int theme = melt ? 0xFFE03030 : 0xFFFF8A2A;
        int themeSoft = melt ? 0xFF7A1414 : 0xFF7A3C0A;

        float pulse = OverlayBanner.pulse(now);
        int w = 214;
        int h = 104;
        int x = (LW - w) / 2;
        int y = 40 + Math.round(slideY);

        // 光晕：由外到内三层，越靠外越淡 —— 红/橙光晕是"绚丽"的主要来源
        rect(x - 12, y - 12, w + 24, h + 24, argb(theme, alpha * (0.08F + 0.06F * pulse)));
        rect(x - 7, y - 7, w + 14, h + 14, argb(theme, alpha * (0.16F + 0.10F * pulse)));
        rect(x - 3, y - 3, w + 6, h + 6, argb(theme, alpha * (0.26F + 0.14F * pulse)));

        // 底：几乎不透明的深色，保证字在明亮背景下也读得清
        rect(x, y, w, h, argb(melt ? 0xFF160406 : 0xFF180A02, alpha));
        // 边框（随脉冲呼吸）
        int edge = argb(theme, alpha * (0.75F + 0.25F * pulse));
        rect(x, y, w, 2, edge);
        rect(x, y + h - 2, w, 2, edge);
        rect(x, y, 2, h, edge);
        rect(x + w - 2, y, 2, h, edge);

        // 上下斜纹条
        stripes(x + 2, y + 2, w - 4, 9, argb(themeSoft, alpha * 0.9F), argb(theme, alpha * 0.55F));
        stripes(x + 2, y + h - 11, w - 4, 9, argb(themeSoft, alpha * 0.9F), argb(theme, alpha * 0.55F));

        // 标题
        String title = melt ? "注 意 //" : "// DFC 核心引爆 //";
        textCenterIn(title, x, w, y + 26, argb(theme, alpha), fCjkBold(12));

        // 正文两行（序号固定，别再往下加 —— 下面 30px 是倒计时专用的）
        String l1 = melt ? "反应堆核心已达到危急临界级别" : "检测到 DFC 引爆器已启动";
        String l2 = melt ? "立即撤离或紧急关机" : "核心即将引爆，立即撤离";
        textCenterIn(l1, x, w, y + 46, argb(0xFFE8D8D0, alpha), fCjk(8));
        textCenterIn(l2, x, w, y + 59, argb(0xFFE8D8D0, alpha), fCjk(8));

        // 倒计时：箭头批数 3→2→1 脉冲，参考截图里 >>>> 3:14 <<<< 的样子
        int batch = OverlayBanner.arrowBatch(now);
        String arrowsL = repeat('>', batch);
        String arrowsR = repeat('<', batch);
        String time = OverlayBanner.mmss(seconds);
        Font big = fMonoBold(22);
        int tw = textWidthLog(time, big);
        int aw = textWidthLog(arrowsL, big);
        int total = aw * 2 + tw + 18;
        int cx = x + (w - total) / 2;
        int baseY = y + 88;
        text(arrowsL, cx, baseY, argb(theme, alpha * 0.85F), big);
        text(time, cx + aw + 9, baseY, argb(theme, alpha), big);
        text(arrowsR, cx + aw + 9 + tw, baseY, argb(theme, alpha * 0.85F), big);
    }

    /**
     * 熔毁**进行中**的小条：贴顶、20px 高、轻微左右摆动。
     *
     * 【为什么这里不用大弹窗】核心已经在坍缩、玩家正盯着读数想办法，
     * 这时候用一块 214x104 的大板盖住中间，等于把最需要看的数据挡了。
     * 顶部这条只占标题栏，扫光会慢慢经过，既有存在感又不碍事。
     */
    private void paintActiveStrip(int seconds, float alpha, long now) {
        int theme = 0xFFE03030;
        float pulse = OverlayBanner.pulse(now);
        float sway = (float) Math.sin(now / 900.0D) * 3.0F;
        int shift = Math.round(sway);

        rect(0, 0, LW, 20, argb(0xFF2A0505, alpha * 0.94F));
        rect(0, 0, LW, 2, argb(theme, alpha * (0.50F + 0.50F * pulse)));
        rect(0, 19, LW, 1, argb(theme, alpha * (0.55F + 0.45F * pulse)));

        text("熔毁进行中", 8 + shift, 14, argb(theme, alpha), fCjkBold(9));
        textRight(OverlayBanner.mmss(seconds), LW - 8 + shift, 14, argb(theme, alpha),
                fMonoBold(11));

        // 一道缓慢扫过的高光，让这条"在动"而不是死板地贴着
        int sweep = (int) ((now / 12L) % (LW + 80L)) - 40;
        rect(sweep, 3, 26, 15, argb(0xFFFFE0E0, alpha * 0.06F));
    }

    /** 斜纹条：45 度短斜线，模拟警戒带 */
    private void stripes(int x, int y, int w, int h, int bg, int fg) {
        rect(x, y, w, h, bg);
        g.setColor(new Color(fg, true));
        for (int i = -h; i < w; i += 8) {
            g.drawLine((x + i) * SS, (y + h - 1) * SS, (x + i + h - 1) * SS, y * SS);
        }
    }

    /** 把颜色按 alpha 缩放（保留 RGB） */
    private static int argb(int color, float alpha) {
        int a = (color >>> 24) & 255;
        int na = Math.max(0, Math.min(255, Math.round(a * alpha)));
        return (na << 24) | (color & 0x00FFFFFF);
    }

    private static String repeat(char c, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(c);
        }
        return sb.toString();
    }

    // ==================== 绘制原语（逻辑坐标 -> 物理坐标） ====================

    // ==================== 画面：激光状态（第六页） ====================
    //
    // 需求："添加激光状态显示器……一块屏幕最多 4 个激光状态……画一个简单的激光表示不同的类型，
    // 开启会射出激光……所有数据变量使用数据+数据条（像自定义屏那样）"。
    //
    // 版面：2×2 四个格子。每格里左边一张小激光图（机身 + 管子 + 头部 + 电源箱），
    // 右边一行类型短名（SL1 / PL2 …）加五行「名称 ……… 数值」，每行下面一条数据条。
    // 底部一条报警带：只有"该换透镜 / 冷凝胶不够"时才亮，多条按槽位顺序轮播。

    private void drawLaser(DfcSnapshot d) {
        // 激光页不参与堆芯坍缩报警：它看的是各自设备的体检结果
        this.alert = false;
        this.themeLine = LINE;
        this.themeTitle = TXT_DIM;

        int n = d == null ? 0 : d.lasers.size();
        drawHeader(d, null, "激光状态", n + " / " + LaserLayout.SLOTS, n > 0 ? OK : WARN);

        if (n == 0) {
            // 三步都写出来：实机反馈过"加了却什么都没出现"，多半是第①步没做
            textCenter("尚未添加激光", 64, TXT_DIM, fCjk(15));
            textCenter("① 手持【激光链接器】蹲下右键 激光设备", 99, TXT_DIM, fCjk(9));
            textCenter("（稳定器 / 发射器 / 接收器 / 燃料喷射器）", 113, TXT_DIM, fCjk(9));
            textCenter("② 右键本屏 → 把链接器放进槽位 → 点「添加」", 133, TXT_DIM, fCjk(9));
            textCenter("一块屏最多 " + LaserLayout.SLOTS + " 台", 152, 0xFF3E586B, fCjk(8));
            return;
        }
        for (int i = 0; i < LaserLayout.SLOTS; i++) {
            drawLaserCell(i, d);
        }
        drawLaserBanner(d);
    }

    /** 一个格子：小图 + 类型短名 + 五行读数 */
    private void drawLaserCell(int i, DfcSnapshot d) {
        int x = LaserLayout.cellX(i);
        int y = LaserLayout.cellY(i);
        panel(x, y, LaserLayout.CELL_W, LaserLayout.CELL_H);

        if (i >= d.lasers.size()) {
            // 空槽：只写两个字，别画一堆假读数
            textCenterIn("空槽", x, LaserLayout.CELL_W, y + 42, 0xFF2E4456, fCjk(10));
            return;
        }
        LaserInfo lab = d.lasers.get(i);

        // 通用部件按"有罐 = 冷却、类名带 Emitter = 加热"上色；前四类走各自固定的颜色
        boolean cooling = false;
        boolean heating = false;
        for (int k = 0; k < lab.metrics.size(); k++) {
            if (lab.metrics.get(k).ratio >= 0.0D) {
                cooling = true;
            }
        }
        if (lab.kind == LaserInfo.KIND_PL) {
            heating = true;
        }
        int nameColor = LaserLayout.nameColor(lab.kind, cooling, heating);
        if (!lab.alive) {
            nameColor = 0xFF6B7783;
        }

        drawLaserIcon(x + LaserLayout.ICON_X, y + LaserLayout.ICON_Y,
                LaserLayout.ICON_W, LaserLayout.ICON_H, lab, nameColor);
        if (lab.warn >= LaserInfo.WARN_YELLOW) {
            // 图上打三角感叹号：冷凝胶/耐久不行了，先看得到再去看数字
            drawWarnTriangle(x + LaserLayout.ICON_X + LaserLayout.ICON_W - 9,
                    y + LaserLayout.ICON_Y + 12, 9, 8, lab.warn);
        }

        // 类型短名（颜色按类型）+ 设备名（小字，灰）
        Font lf = fCjkBold(10);
        String label = lab.label == null || lab.label.isEmpty() ? "--" : lab.label;
        text(label, x + LaserLayout.NAME_X, y + LaserLayout.NAME_Y, nameColor, lf);
        int lw = textWidthLog(label, lf);
        String dev = clip(lab.device == null ? "" : lab.device,
                LaserLayout.METRIC_RIGHT - LaserLayout.NAME_X - lw - 4, fCjk(8));
        text(dev, x + LaserLayout.NAME_X + lw + 4, y + LaserLayout.NAME_Y, 0xFF7E97A8, fCjk(8));

        // 五行读数：名字 / 数值 / 数据条，颜色统一由"这一行自己的 warn"决定
        Font nf = fCjk(7);
        int lx = x + LaserLayout.METRIC_X;
        int rx = x + LaserLayout.METRIC_RIGHT;
        int nameW = 30;
        int valueW = Math.max(18, rx - lx - nameW - 3);
        for (int k = 0; k < lab.metrics.size() && k < LaserInfo.MAX_METRICS; k++) {
            LaserInfo.LaserMetric m = lab.metrics.get(k);
            int ly = y + LaserLayout.METRIC_TOP + k * LaserLayout.METRIC_STEP;
            int wc = m.warn > 0 ? LaserLayout.warnColor(m.warn) : 0;

            text(clip(m.name == null ? "" : m.name, nameW, nf), lx, ly,
                    wc != 0 ? wc : TXT_DIM, nf);

            String v = m.value == null ? "--" : m.value;
            Font vf = hasCjk(v)
                    ? fitCjk(v, valueW, 9, 7)
                    : fitMono(v, valueW, 9, 7, false);
            String vs = clip(v, valueW, vf);
            textRight(vs, rx, ly, wc != 0 ? wc : (lab.alive ? CYAN : 0xFF6B7783), vf);

            if (m.ratio >= 0.0D) {
                bar(lx, ly + 2, rx - lx, 2, (float) m.ratio,
                        wc != 0 ? LaserLayout.warnColor(m.warn) : barColor(m.ratio));
            }
        }
    }

    /**
     * 小激光图：电源箱 + 管子 + 头部，开启时从头部射出光束。
     *
     * 形状照参考图（一根卧着的激光器），但只用矩形和线拼 —— 36×24 逻辑像素里
     * 画细节会糊成一团，能看出"这是台朝右发射的机器"就够了。
     */
    private void drawLaserIcon(int bx, int by, int w, int h, LaserInfo lab, int tint) {
        rect(bx, by, w, h, 0xFF0B141A);
        rect(bx, by, w, 1, 0xFF1B2A34);

        int body = lab.alive ? 0xFF35434F : 0xFF232B32;
        int edge = lab.alive ? 0xFF546A79 : 0xFF2E383F;

        // 电源箱（左，带一格电量窗）
        rect(bx + 2, by + 6, 9, 12, body);
        rect(bx + 2, by + 6, 9, 1, edge);
        rect(bx + 4, by + 9, 5, 5, 0xFF17222B);
        ovalFill(bx + 5, by + 10, 3, 3, lab.on && lab.alive ? OK : 0xFF3A4A56);
        // 管子（中）
        rect(bx + 10, by + 9, 9, 6, body);
        rect(bx + 10, by + 9, 9, 1, edge);
        rect(bx + 10, by + 14, 9, 1, 0xFF1D2830);
        // 头部（右）
        rect(bx + 19, by + 8, 4, 8, edge);
        rect(bx + 23, by + 10, 1, 4, tint);

        if (!lab.alive) {
            // 离线：一道红色斜杠，比写"离线"两个字更快看懂
            line(bx + 5, by + 18, bx + 31, by + 5, 0xFF8E3A3A);
            return;
        }
        if (lab.on) {
            // 光束：三条线（上下暗、中间亮）做出"发激光"的厚度感
            int ex = bx + w - 1;
            line(bx + 24, by + 12, ex, by + 12, tint);
            line(bx + 24, by + 11, ex, by + 11, 0x90FFFFFF);
            line(bx + 24, by + 13, ex, by + 13, 0x90000000 | (tint & 0x00FFFFFF));
        }
    }

    /**
     * 警示三角（中间一个"!"）。
     *
     * 用三角形而不是图标贴图：这里只有十几像素，画一个实心三角 + 一个竖条
     * 就足够在远处看出"这台出问题了"，而且颜色可以跟着等级走。
     */
    private void drawWarnTriangle(int x, int y, int w, int h, int warn) {
        int color = LaserLayout.warnColor(warn);
        int dark = 0xFF14090A;
        g.setColor(new Color(color, true));
        java.awt.Polygon tri = new java.awt.Polygon();
        tri.addPoint((x + w / 2) * SS, y * SS);
        tri.addPoint(x * SS, (y + h) * SS);
        tri.addPoint((x + w) * SS, (y + h) * SS);
        g.fillPolygon(tri);
        g.setColor(new Color(dark, true));
        Font f = fMonoBold(7);
        g.setFont(f);
        FontMetrics fm = g.getFontMetrics(f);
        int tw = fm.stringWidth("!");
        g.drawString("!", (x + w / 2) * SS - tw / 2, (y + h) * SS - 2 * SS);
    }

    /**
     * 底部报警带。
     *
     * 【为什么要"轮播"】四台激光的同时报警是常态（比如整排都没冷凝胶了），
     * 一条带子写不下四条；按 2.5 秒轮换，玩家抬头扫一眼就能看出是哪几台。
     * 用本帧相位算，不读挂钟 —— 离线导出才能复现同一张图。
     */
    /**
     * 激光页的报警层。
     *
     * 【为什么从"底部一条"改成"居中弹窗"】实机反馈："弹窗不够明显，应该是 DFC 引爆器
     * 那种弹窗，并且把耗尽时间算在弹窗上"。原来那一条只有 16 逻辑像素高、压在页面最底下，
     * 玩家盯的是中间四台设备的读数，根本注意不到。
     *
     * <p>现在的做法：**整页压暗 + 居中卡片**（和熔毁报错页同一套"把视线抓过来"的思路），
     * 卡片里三行：</p>
     * <ol>
     *   <li>标题（三角图标 + "冷凝胶不足" / "更换透镜"），边框每 0.4 秒闪一次；</li>
     *   <li>哪一台 + 还剩多少（{@code warnText}）；</li>
     *   <li><b>预计多久耗尽</b>（{@code etaSeconds}，服务端实测斜率算的；测不到就说"未知"）；</li>
     * </ol>
     * 没有报警时仍然只画底部那一行"激光状态正常"（不需要抢注意力）。
     */
    private void drawLaserBanner(DfcSnapshot d) {
        int count = 0;
        for (int i = 0; i < d.lasers.size(); i++) {
            if (d.lasers.get(i).hasWarning()) {
                count++;
            }
        }
        if (count == 0) {
            hline(LaserLayout.BANNER_X, LaserLayout.BANNER_Y - 2, LaserLayout.BANNER_W, themeLine);
            text("激光状态正常", LaserLayout.BANNER_X + 4, LaserLayout.BANNER_Y + 11,
                    0xFF3E586B, fCjk(8));
            return;
        }
        int pick = (int) ((this.framePhaseMs / 2500L) % count);
        LaserInfo hit = null;
        for (int i = 0, k = 0; i < d.lasers.size(); i++) {
            LaserInfo l = d.lasers.get(i);
            if (l.hasWarning() && k++ == pick) {
                hit = l;
                break;
            }
        }
        if (hit == null) {
            return;
        }

        int x = LaserLayout.WARN_X;
        int y = LaserLayout.WARN_Y;
        int w = LaserLayout.WARN_W;
        int h = LaserLayout.WARN_H;
        int edge = LaserLayout.warnColor(hit.warn);
        boolean red = hit.warn >= LaserInfo.WARN_RED;

        // ① 整页压暗：底下四台设备的读数退成背景，注意力落到卡片上
        rect(0, 0, LW, LH, red ? 0xB0160505 : 0xB0140E04);

        // ② 卡片本体 + 闪动的边框（0.4 秒一换，比整屏闪不刺眼但足够抓眼）
        rect(x, y, w, h, red ? 0xFF2A0C0C : 0xFF2A1E0A);
        boolean blink = (this.framePhaseMs / 400L) % 2L == 0L;
        // 灭的那半周期：同色压到 35% 透明度（别用纯黑，那样像边框消失了）
        int border = blink ? edge : ((edge & 0x00FFFFFF) | 0x59000000);
        rect(x, y, w, 2, border);
        rect(x, y + h - 2, w, 2, border);
        rect(x, y, 2, h, border);
        rect(x + w - 2, y, 2, h, border);

        // ③ 标题：三角 + 大字
        drawWarnTriangle(x + 10, y + LaserLayout.WARN_TITLE_DY - 9, 11, 10, hit.warn);
        String head = hit.warnHead == null || hit.warnHead.isEmpty() ? "需要注意" : hit.warnHead;
        textCenterIn(head, x + 24, w - 34, y + LaserLayout.WARN_TITLE_DY, edge, fCjkBold(12));

        // ④ 哪一台 · 还剩多少
        String body = hit.warnText == null ? "" : hit.warnText;
        textCenterIn(clip(body, w - 24, fCjk(9)), x + 12, w - 24, y + LaserLayout.WARN_BODY_DY,
                0xFFD8C8B8, fCjk(9));

        // ⑤ 预计耗尽时间（需求点名的这一行）
        String eta;
        if (hit.etaSeconds >= 0) {
            eta = "预计 " + DfcFormat.countdown(hit.etaSeconds * 20.0D) + " 后耗尽";
        } else {
            eta = "耗尽时间：测不到消耗速度";
        }
        textCenterIn(clip(eta, w - 24, fCjkBold(10)), x + 12, w - 24, y + LaserLayout.WARN_ETA_DY,
                blink ? edge : 0xFFB89A6A, fCjkBold(10));

        // ⑥ 多台时标明"还有几项"，并让玩家知道会轮换
        if (count > 1) {
            textRight(count + " 项", x + w - 8, y + h - 6, 0xFF8A6A3A, fCjk(8));
        }
    }

    // ==================== 画面：标注示意（第五页） ====================
    //
    // 需求（参考图）："中央一台设备示意图，四周用引线拉出「小标题 + 大数值」的标注块，
    // 每个格子显示什么可以自定义"。
    //
    // 和前三页的取舍：核心页/部件页都是"分栏仪表"，读数位置是死的，玩家得记住
    // 哪一栏是什么。这一页把名字贴在数字旁边，一眼就能读 —— 代价是能放的指标少，
    // 所以做成七格可配置：需要哪七项就装哪七项。

    /** 状态等级 -> 颜色，下标与 LabelLayout.L_* 对齐 */
    private static final int[] LEVEL_COLOR = {OK, WARN, CRIT, CYAN, TXT_DIM};

    private void drawLabel(DfcSnapshot d) {
        // 报警规则与核心页一致：坍缩度离开 0 就整屏转红（含顶栏闪 !!）
        this.alert = ScreenLayout.alertActive(d);
        this.themeLine = this.alert ? ALERT_LINE : LINE;
        this.themeTitle = this.alert ? ALERT_TXT : TXT_DIM;

        drawHeader(d, null, "标注监视", null, 0);

        // 冷堆（已绑定但温度没到 100°C）沿用核心页那张"离线"页 ——
        // 这一页的读数全是 0 的话，七条引线会一起写成 0.00%，比不显示更误导。
        if (ScreenLayout.offline(d)) {
            drawOffline(d);
            return;
        }
        boolean linked = d != null && d.linked;
        drawFigure(d, linked);

        if (!linked) {
            // 垫一条暗底：红字直接压在设备图上会糊，
            // 与折线页"空数据"提示同款处理
            rect(24, 84, LW - 48, 42, 0xE6050A0F);
            textCenter("未连接数据源", 102, CRIT, fCjkBold(18));
            textCenter("用 DFC 遥控器蹲下右键本屏绑定核心", 120, TXT_DIM, fCjk(9));
            return;
        }
        for (int i = 0; i < LabelLayout.SLOTS; i++) {
            drawCallout(i, d);
        }
    }

    /**
     * 中央设备示意图（一台包着外壳的暗核聚变堆：穹顶 + 柱体 + 底座 + 两侧管道）。
     *
     * 【为什么是"示意图"而不是真实贴图】256x192 的逻辑画布上，这台设备只有
     * 四十来像素宽；画贴图会糊成一团。用几块纯色矩形 + 一个椭圆拼出"机器感"，
     * 边界清楚，引线扎上去也看得清扎在哪。
     */
    private void drawFigure(DfcSnapshot d, boolean linked) {
        int cx = 128;
        int cy = 96;

        // 光晕：几圈极淡的椭圆，让核心看起来在发光
        for (int i = 4; i >= 1; i--) {
            int pad = i * 5;
            ovalFill(cx - 26 - pad, cy - 18 - pad, 52 + pad * 2, 36 + pad * 2, 0x0A48D6FF);
        }
        int core = !linked ? 0xFF26323C
                : this.alert ? 0xFFFF5A4A
                : ScreenLayout.online(d) ? 0xFF63E2FF : 0xFF2F6C80;
        ovalFill(cx - 26, cy - 18, 52, 36, core);
        ovalFill(cx - 20, cy - 12, 40, 24, 0x55FFFFFF);

        // 四角括号（照参考图：一个椭圆 + 四个直角框，比画整台机器干净得多）
        int bx = LabelLayout.FIG_L;
        int by = LabelLayout.FIG_T;
        int bw = LabelLayout.FIG_R - LabelLayout.FIG_L;
        int bh = LabelLayout.FIG_B - LabelLayout.FIG_T;
        int arm = 12;
        int bcol = 0xFF5C8AA3;
        rect(bx, by, arm, 1, bcol);
        rect(bx, by, 1, arm, bcol);
        rect(bx + bw - arm, by, arm, 1, bcol);
        rect(bx + bw - 1, by, 1, arm, bcol);
        rect(bx, by + bh - 1, arm, 1, bcol);
        rect(bx, by + bh - arm, 1, arm, bcol);
        rect(bx + bw - arm, by + bh - 1, arm, 1, bcol);
        rect(bx + bw - 1, by + bh - arm, 1, arm, bcol);

        textCenter("DFC 核心", 136, TXT_DIM, fCjk(8));
    }

    /**
     * 一条标注：引线 + 小标题 + 大数值。
     *
     * @param i 第几格（0~6），位置与左右栏由 {@link LabelLayout} 给定
     */
    private void drawCallout(int i, DfcSnapshot d) {
        int metric = LabelLayout.clampMetric(d.labelMetrics[i]);
        if (metric == LabelLayout.M_NONE) {
            return;   // 空槽什么都不画，版面自然留白
        }
        boolean right = LabelLayout.SLOT_RIGHT[i];
        int y = LabelLayout.SLOT_Y[i];
        int ax = LabelLayout.ANCHOR_X[i];
        int ay = LabelLayout.ANCHOR_Y[i];

        String value = LabelLayout.valueText(d, metric);
        if (LabelLayout.coldOffline(d, metric)) {
            value = "离线";
        }
        int level = LabelLayout.level(d, metric);
        int color = LEVEL_COLOR[level];

        // ---------- 引线 ----------
        // 先一小段水平（贴着文字右/左侧），再斜着扎到设备上：
        // 一条直斜线看起来像射线，加了折角才像"标注"。
        if (right) {
            int x0 = LabelLayout.RIGHT_TEXT_LEFT - 1;
            int ex = LabelLayout.ELBOW_RIGHT;
            line(x0, y - 3, ex, y - 3, this.themeLine);
            line(ex, y - 3, ax, ay, 0xFF2A4150);
        } else {
            int x0 = LabelLayout.LEFT_TEXT_RIGHT + 1;
            int ex = LabelLayout.ELBOW_LEFT;
            line(x0, y - 3, ex, y - 3, this.themeLine);
            line(ex, y - 3, ax, ay, 0xFF2A4150);
        }
        // 落点小圆：颜色跟着数值走，一眼能对上"这条线指的是哪个数"
        ovalFill(ax - 2, ay - 2, 4, 4, color);

        // ---------- 文字 ----------
        Font lf = fCjk(LabelLayout.LABEL_SIZE);
        Font vf = hasCjk(value)
                ? fitCjk(value, LabelLayout.TEXT_W, LabelLayout.VALUE_MAX_SIZE,
                        LabelLayout.VALUE_MIN_SIZE)
                : fitMono(value, LabelLayout.TEXT_W, LabelLayout.VALUE_MAX_SIZE,
                        LabelLayout.VALUE_MIN_SIZE, true);
        String name = clip(LabelLayout.metricName(metric), LabelLayout.TEXT_W, lf);
        if (right) {
            text(name, LabelLayout.RIGHT_TEXT_LEFT, y, TXT_DIM, lf);
            text(clip(value, LabelLayout.TEXT_W, vf), LabelLayout.RIGHT_TEXT_LEFT, y + 15, color, vf);
        } else {
            textRight(name, LabelLayout.LEFT_TEXT_RIGHT, y, TXT_DIM, lf);
            textRight(clip(value, LabelLayout.TEXT_W, vf), LabelLayout.LEFT_TEXT_RIGHT, y + 15,
                    color, vf);
        }
    }

    private void rect(int x, int y, int w, int h, int argb) {
        g.setColor(new Color(argb, true));
        g.fillRect(x * SS, y * SS, w * SS, h * SS);
    }

    /** 以逻辑右边界对齐的矩形 */
    private void rectRight(int rightX, int y, int w, int h, int argb) {
        rect(rightX - w, y, w, h, argb);
    }

    /**
     * 一个带底与 1px 描边的面板块。
     * 描边颜色取 {@link #themeLine} —— 崩溃报警时整块屏的面板边框一起转暗红，
     * 这是"面板主题色转红"的主要体现。
     */
    private void panel(int x, int y, int w, int h) {
        rect(x, y, w, h, PANEL);
        rect(x, y, w, 1, themeLine);
        rect(x, y + h - 1, w, 1, themeLine);
        rect(x, y, 1, h, themeLine);
        rect(x + w - 1, y, 1, h, themeLine);
    }

    private void hline(int x, int y, int w, int argb) {
        rect(x, y, w, 1, argb);
    }

    private void line(int x0, int y0, int x1, int y1, int argb) {
        g.setColor(new Color(argb, true));
        g.drawLine(x0 * SS, y0 * SS, x1 * SS, y1 * SS);
    }

    private void ovalFill(int x, int y, int w, int h, int argb) {
        g.setColor(new Color(argb, true));
        g.fillOval(x * SS, y * SS, w * SS, h * SS);
    }

    private void ovalStroke(int x, int y, int w, int h, int argb, int thickness) {
        g.setColor(new Color(argb, true));
        g.setStroke(new BasicStroke((float) thickness));
        g.drawOval(x * SS, y * SS, w * SS, h * SS);
        g.setStroke(new BasicStroke(1.0F));
    }

    private void oval(int x, int y, int w, int h, int argb) {
        ovalFill(x, y, w, h, argb);
    }

    /** 进度条：底槽 + 按比例填充 */
    /** 进度条：底槽 + 按比例的填充。ratio > 0 时至少画 1 像素 —— 见下方说明 */
    private void bar(int x, int y, int w, int h, float ratio, int color) {
        rect(x, y, w, h, 0xFF12202B);
        int fw = Math.round(w * Math.max(0.0F, Math.min(1.0F, ratio)));
        if (fw == 0 && ratio > 0.0F) {
            // 【为什么留 1 像素的地板】DFC 的"能量抽取"相对容量只有千分之几，
            // 取整后是 0 像素 —— 一条完全空着的槽在屏幕上和"没画"分不清，
            // 操作员会以为坏了。留 1 像素是"确实有流量"的最低可读信号。
            fw = 1;
        }
        if (fw > 0) {
            rect(x, y, fw, h, color);
        }
    }

    /**
     * 一行"中文标签 …… 数值"，数值右对齐到 x+width。
     *
     * 值的字体按内容选：含汉字走中文族（"已装入"），纯 ASCII 走等宽族（"1.50 kHE/t"）；
     * 再用 {@link #fitMono} 压到剩余宽度内。**缩到最小字号仍塞不下就裁切** ——
     * 早期只缩不裁，遇到过 "合计储液" + "4.00 kmB" 挤成一坨"合计储液4.00 kmB"，
     * 标签和数值糊在一起两个都读不出来。
     */
    private void row(int x, int y, int width, String label, String value, int valueColor) {
        Font lf = fCjk(9);
        text(label, x, y, TXT_DIM, lf);
        int avail = Math.max(8, width - textWidthLog(label, lf) - 6);
        String vs = value == null ? "--" : value;
        Font vf = hasCjk(vs) ? fitCjk(vs, avail, 9, 7) : fitMono(vs, avail, 9, 6, false);
        if (g.getFontMetrics(vf).stringWidth(vs) > avail * SS) {
            vs = clip(vs, avail, vf);
        }
        textRight(vs, x + width, y, valueColor, vf);
    }

    /** 有没有汉字（用来决定用中文族还是等宽族） */
    private static boolean hasCjk(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) >= 0x2E80) {
                return true;
            }
        }
        return false;
    }

    /**
     * 从 maxSize 往下找一个能塞进 maxLogicalW 的字号。
     * 温度/百分比这类数值长度差异很大（"9°C" ↔ "124.7k°C"），
     * 固定字号必然在某一端溢出或留一大片空，自适应才是"数值占满整行"的正解。
     */
    private Font fitMono(String s, int maxLogicalW, int maxSize, int minSize, boolean bold) {
        for (int sz = maxSize; sz > minSize; sz--) {
            Font f = bold ? fMonoBold(sz) : fMono(sz);
            if (g.getFontMetrics(f).stringWidth(s) <= maxLogicalW * SS) {
                return f;
            }
        }
        return bold ? fMonoBold(minSize) : fMono(minSize);
    }

    /**
     * 同 {@link #fitMono}，但走中文字族 —— 用于 "12 台" 这种含汉字的短串。
     * （等宽英文字体不含汉字，拿它画会得到一排方块。）
     */
    private Font fitCjk(String s, int maxLogicalW, int maxSize, int minSize) {
        for (int sz = maxSize; sz > minSize; sz--) {
            Font f = fCjk(sz);
            if (g.getFontMetrics(f).stringWidth(s) <= maxLogicalW * SS) {
                return f;
            }
        }
        return fCjk(minSize);
    }

    private void text(String s, int x, int y, int argb, Font f) {
        g.setFont(f);
        g.setColor(new Color(argb, true));
        g.drawString(s, x * SS, y * SS);
    }

    /** 右对齐到逻辑 x = rightX */
    private void textRight(String s, int rightX, int y, int argb, Font f) {
        g.setFont(f);
        int pw = g.getFontMetrics(f).stringWidth(s);
        g.setColor(new Color(argb, true));
        g.drawString(s, rightX * SS - pw, y * SS);
    }

    private void textCenter(String s, int cy, int argb, Font f) {
        g.setFont(f);
        FontMetrics fm = g.getFontMetrics(f);
        int w = fm.stringWidth(s);
        g.setColor(new Color(argb, true));
        g.drawString(s, (LW / 2) * SS - w / 2, cy * SS);
    }

    /** 在以 x 起、宽 w 的区域内水平居中 */
    private void textCenterIn(String s, int x, int w, int baselineY, int argb, Font f) {
        g.setFont(f);
        FontMetrics fm = g.getFontMetrics(f);
        int sw = fm.stringWidth(s);
        g.setColor(new Color(argb, true));
        g.drawString(s, (x + w / 2) * SS - sw / 2, baselineY * SS);
    }

    /** 字符串的逻辑宽度（向上取整，供布局判断用） */
    private int textWidthLog(String s, Font f) {
        return (int) Math.ceil(g.getFontMetrics(f).stringWidth(s) / (double) SS);
    }

    /** 超宽就截断并加省略号（显示器不能让文字溢出面板） */
    private String clip(String s, int maxLogicalWidth, Font f) {
        FontMetrics fm = g.getFontMetrics(f);
        if (fm.stringWidth(s) <= maxLogicalWidth * SS) {
            return s;
        }
        String ell = "..";
        int i = s.length();
        while (i > 0 && fm.stringWidth(s.substring(0, i) + ell) > maxLogicalWidth * SS) {
            i--;
        }
        return s.substring(0, Math.max(0, i)) + ell;
    }

    /**
     * 按逻辑宽度把一行文字**折成多行**（不截断）。
     *
     * 【为什么要折行而不是截断】事件日志里像
     * "消耗速率 5.00 mB/t（正常）" 这种句子在 88 逻辑像素宽的栏里一行放不下，
     * 早期直接 {@link #clip} 成 "消耗速率 5.00 m.." —— 后半截正是关键信息
     * （是"正常"还是"偏高"），被砍掉了等于没写。日志本来就不长，
     * 折成两行反而读得全。
     *
     * 【折行规则】
     *   - 逐个字符累加，超宽就在**前一个可断点**处切；
     *   - 断点优先取空格（英文/数字之间），中文没有空格就按字符断（CJK 本来就逐字可断）；
     *   - 单个字符就超过整行宽（极端窄栏）时强制放一个字符，保证不死循环。
     *
     * 【为什么要按逻辑宽度算】绘制坐标都乘了 SS，用物理像素算出来的折行点
     * 在 SS=3 下会偏到三倍宽度去 —— 与字号必须走逻辑量纲是同一个道理。
     */
    private List<String> wrap(String s, int maxLogicalWidth, Font f) {
        List<String> lines = new ArrayList<String>();
        if (s == null || s.isEmpty()) {
            lines.add("");
            return lines;
        }
        FontMetrics fm = g.getFontMetrics(f);
        int maxPx = Math.max(1, maxLogicalWidth * SS);
        int start = 0;
        while (start < s.length()) {
            int end = start;
            int lastBreak = -1;
            // 尽量往后吃字符，直到超宽；记住最后一个可断点（空格之后）
            while (end < s.length()) {
                int w = fm.stringWidth(s.substring(start, end + 1));
                if (w > maxPx) {
                    break;
                }
                if (s.charAt(end) == ' ') {
                    lastBreak = end;
                }
                end++;
            }
            if (end >= s.length()) {
                lines.add(s.substring(start));
                break;
            }
            int cut;
            if (lastBreak > start) {
                cut = lastBreak;          // 在空格处断，空格本身留给下一行前导（下面 trim）
            } else if (end > start) {
                cut = end;                // 中文没有空格，逐字断
            } else {
                cut = start + 1;          // 单字就超宽：强制吃一个，避免死循环
            }
            lines.add(s.substring(start, cut));
            start = cut;
            // 跳过被断在行首的空格
            while (start < s.length() && s.charAt(start) == ' ') {
                start++;
            }
        }
        return lines;
    }

    /**
     * 扫描线：液晶面板的横向暗纹。
     * 每 3 逻辑像素一条 —— 早期每 2 像素一条且不透明度偏高，
     * 在 3 倍超采样下会把小字啃掉一半笔画，看起来就是"糊"。
     */
    private void drawScanlines() {
        g.setColor(new Color(0, 0, 0, 16));
        for (int y = 0; y < TEX_H; y += 3 * SS) {
            g.fillRect(0, y, TEX_W, SS);
        }
    }
}
