package com.jiezhimod.block;

import com.jiezhimod.alarm.AlarmConfig;
import com.jiezhimod.alarm.AlertRules;
import com.jiezhimod.alarm.AlertSignal;
import com.jiezhimod.alarm.ColorLayer;
import com.jiezhimod.api.ISpotLightSource;
import com.jiezhimod.client.render.LightType;
import com.jiezhimod.dfc.DfcSnapshot;
import net.minecraft.block.state.IBlockState;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.play.server.SPacketUpdateTileEntity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ITickable;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;

/**
 * 旋转警示灯的方块实体：只存"长什么样"（颜色 / 转速 / 开关），不存相位。
 *
 * <h3>相位为什么按坐标算，而不是记一个"放置时刻"</h3>
 * HBM 的旋转灯存的是 {@code timeAdded}（放下那一刻的世界刻），渲染时用
 * {@code now - timeAdded} 当转角。那样每盏灯都多一个必须<b>精确同步到客户端</b>的字段，
 * 一旦网络包晚到 / 存档重载，相位就会跳一下。
 *
 * <p>这里改用 {@code hash(x, y, z)} 当固定相位偏移：不占存档、不用同步、
 * 重进世界也完全一致，而且天然让相邻的灯错开（不会整排同步闪成一条线）。</p>
 */
public class TileAlarmLight extends TileEntity implements ITickable, ISpotLightSource {

    private final AlarmConfig cfg = new AlarmConfig();

    // ==================== 颜色叠加（v5.8.1） ====================

    /**
     * **基础色**：玩家用染料刷的、报警联动按等级给的、或者控制台默认的那一份。
     *
     * <p>它和 {@link #cfg}.color 是两回事：{@code cfg.color} 是**此刻真正画出去的颜色**，
     * 可能被某个激活中的颜色控制器覆盖；{@code baseColor} 是"没人覆盖时该是什么颜色"。
     * 关掉控制器之后要能准确退回这一份，所以必须分开存。</p>
     */
    private int baseColor = 0xFF3A3A;

    /**
     * 颜色层栈：按<b>激活顺序</b>排列，最后一个（栈顶）生效。
     *
     * <p>玩家要的语义就是栈：C1 黄激活 → 黄；C1 还在时 C2 橙激活 → 橙；
     * 关掉 C2 → 弹栈 → 回到 C1 的黄。见 {@link ColorLayer}。</p>
     */
    private final List<ColorLayer> layers = new ArrayList<ColorLayer>();

    /** 坐标哈希出来的相位偏移（度），渲染时直接加在转角上 */
    private float phaseOffset;

    // ==================== 报警联动（v4.5） ====================

    /**
     * 绑定的**数据源**（一块 DFC 显示屏 / 激光显示屏的坐标）。{@code null} = 不联动，
     * 只受控制台 / 染料 / 红石摆布。
     *
     * <p>★ 联动期间**控制台的推送会被忽略**（见 {@link #applyConsoleConfig}）——
     * 否则控制台每次红石沿都会把颜色刷回统一色，报警就白做了。
     * 但绑定动作本身是玩家显式操作：重新用链接器绑控制台会先把数据源清掉。</p>
     */
    private BlockPos source;

    /** 上一次判出来的等级（-1 = 还没判过）；只在变化时下发，避免每 10 刻刷包 */
    private int alertLevel = -1;

    /**
     * 当前这盏灯是不是**报警点亮**的（v5.8.6）。
     *
     * <p>亮灭有两个来源：开关控制器、报警联动。谁点亮的谁负责关 ——
     * 报警等级回落到 0 时只能关"自己点亮的"，否则会把红石通着电的灯一起关掉，
     * 玩家看到的就是"转速设好了却不转"。</p>
     */
    private boolean litByAlert;

    /**
     * 转速是不是**被控制器显式设过**（v5.8.7）。
     *
     * <p>它只用来区分这两种「0 rpm」：</p>
     * <ul>
     *   <li>玩家在开关控制器里**故意**选的 0（只亮不转）—— 必须尊重；</li>
     *   <li>历史遗留 / 老存档里被旧报警代码写进去的 0 —— 必须纠正，
     *       否则联动灯永远"亮着不转"（v5.8.6 实机）。</li>
     * </ul>
     *
     * <p>★ 为什么不能只判 {@code rpm == 0}：v5.8.5 之前的报警代码在等级 0 时会写
     * {@code withRpm(rpmFor(OK))}（那时 OK = 0），于是**每盏被联动过的灯**存档里都躺着
     * 一个 0；v5.8.6 改成"联动不动转速"之后，这个 0 就再也没人改回去，
     * 灯从此亮着不转。落盘这个标志位，才能既纠正历史数据、又不踩玩家的显式选择。</p>
     */
    private boolean rpmExplicit;

    /** 轮询节流：读 DFC 要走一堆反射，别每刻都来 */
    private static final int SCAN_TICKS = 10;
    private int scanTimer;

    public AlarmConfig config() {
        return this.cfg;
    }

    /** 绑定的数据源坐标（可能已被拆掉）；{@code null} = 未联动 */
    public BlockPos sourcePos() {
        return this.source;
    }

    public boolean isAuto() {
        return this.source != null;
    }

    /** 最近一次判定的等级（0~3），{@code -1} = 还没判过 */
    public int alertLevel() {
        return this.alertLevel;
    }

    /**
     * 绑定一块显示屏当数据源，并**立刻**判一次（不用等 10 刻，绑定瞬间就该看到颜色）。
     */
    public void bindSource(BlockPos src) {
        this.source = src == null ? null : src.toImmutable();
        this.alertLevel = -1;
        this.scanTimer = 0;
        this.markDirty();
        if (this.world != null && !this.world.isRemote) {
            this.poll();
        }
    }

    /** 解除联动（重新绑控制台时调），灯保持当前颜色不动 */
    public void clearSource() {
        this.source = null;
        this.alertLevel = -1;
        this.markDirty();
    }

    /**
     * 写入一份新配置（染料刷色 / 报警联动 / 开关控制器都走这里）。
     *
     * <p>注意这里写的是**基础色**：如果当前有颜色控制器压在栈顶，
     * 画面仍然是栈顶那一层的颜色（{@link #effectiveColor()}），
     * 关掉控制器后才会退回刚写进来的这份。</p>
     *
     * <p>顺带把 {@code ON} 写进方块状态：{@code getLightValue} 是按状态返回的，
     * 光改方块实体，原版光照不会跟着变（而且客户端也拿不到）。</p>
     */
    public void applyConfig(AlarmConfig next) {
        if (next == null) {
            return;
        }
        this.baseColor = next.color & 0xFFFFFF;
        this.applyResolved(next.rpm, next.on);
    }

    /**
     * 开关控制器专用入口：只改亮灭，颜色 / 转速沿用现状。
     *
     * <p>★ 刻意<b>不</b>看 {@link #isAuto()}：报警联动管的是颜色，
     * 而"这个灯到底亮不亮"是开关控制器的职责，两者互不越界。</p>
     */
    public void applySwitch(boolean on) {
        this.litByAlert = false;   // 开关（或玩家）接管亮灭，报警不再对它负责
        this.rpmExplicit = true;   // 转速也算"有人管了"：0 就是玩家要的只亮不转
        this.applyResolved(this.cfg.rpm, on);
    }

    /**
     * 报警联动专用入口（v5.8.6）：**只改基础色与亮灭，转速原样保留**。
     *
     * <p>为什么要单开一个入口而不是复用 {@code applyConfig}：{@code applyConfig}
     * 会把 rpm 一起写进去，于是"温度一波动 → 转速被报警改回默认"，
     * 玩家在开关控制器里设的档位当场失效。报警回答的是"什么颜色"，
     * 转速回答的是"装在哪、想多显眼"，两件事必须分开。</p>
     */
    public void applyAlert(int color, boolean lit) {
        this.baseColor = color & 0xFFFFFF;
        // 报警**只负责把自己点亮的灯关掉**，绝不关别人点亮的灯：
        //   开关控制器通着电、显示器这边等级回落到 0（比如反应堆降到 100°C 以下），
        //   以前会把灯一起关掉 —— 表现就是"红石通着、转速设好了，灯却不转"（v5.8.6 实机）。
        boolean targetOn = lit ? true : (this.litByAlert ? false : this.cfg.on);
        this.litByAlert = lit;
        // ★ 要亮却拿着 0 转速、而且这个 0 不是控制器显式设的 ⇒ 救回默认档。
        //   否则"灯亮了但不转"—— 报警联动的画面里灯转起来才是"在工作"的信号，
        //   而历史存档里那种 0 是旧版本写进去的垃圾值（见 rpmExplicit 注释）。
        int rpm = this.cfg.rpm;
        if (targetOn && rpm <= 0 && !this.rpmExplicit) {
            rpm = AlertRules.RPM_DEFAULT;
        }
        this.applyResolved(rpm, targetOn);
    }

    /**
     * 开关控制器专用入口（带转速，v5.8.5）：只改亮灭与转速，颜色沿用现状。
     *
     * <p>转速和颜色一样是**"控制器说了算"的量**，但两台控制器管的是不同维度：
     * 颜色控制器管色相、开关控制器管亮灭 + 转多快。这样"红灯转 90 rpm 示警"
     * 和"黄灯慢转表示注意"可以只用一台颜色控制器 + 一台开关控制器搞定。</p>
     */
    public void applySwitch(boolean on, int rpm) {
        this.litByAlert = false;   // 同上：亮灭交给开关控制器
        this.rpmExplicit = true;   // 控制器显式给了转速（含 0），报警别再纠正它
        this.applyResolved(AlarmConfig.clampRpm(rpm), on);
    }

    /**
     * 三个入口共用的收尾：重算生效色 → 落盘 → 同步方块状态 + 广播。
     *
     * @param rpm 目标转速（会被 clamp）
     * @param on  目标亮灭
     */
    private void applyResolved(int rpm, boolean on) {
        int eff = this.effectiveColor();
        int nextRpm = AlarmConfig.clampRpm(rpm);
        boolean changed = this.cfg.color != eff || this.cfg.rpm != nextRpm || this.cfg.on != on;
        this.cfg.color = eff;
        this.cfg.rpm = nextRpm;
        this.cfg.on = on;
        if (this.world != null && !this.world.isRemote) {
            IBlockState state = this.world.getBlockState(this.pos);
            if (state.getBlock() instanceof BlockAlarmLight
                    && state.getValue(BlockAlarmLight.ON).booleanValue() != this.cfg.on) {
                this.world.setBlockState(this.pos,
                        state.withProperty(BlockAlarmLight.ON, Boolean.valueOf(this.cfg.on)), 3);
            }
            // 基础色 / 层栈都可能变了而生效色没变（被上层盖着），所以无条件标脏；
            // 只有画面真的变了才发包，避免平白刷 96 格内的玩家。
            this.markDirty();
            if (changed) {
                this.broadcastState();
            }
        }
    }

    // ==================== 颜色层（v5.8.1） ====================

    /** 此刻真正该显示的颜色：栈顶那层，没有层就是基础色 */
    public int effectiveColor() {
        for (int i = this.layers.size() - 1; i >= 0; i--) {
            ColorLayer l = this.layers.get(i);
            if (l.pos != null) {
                return l.color & 0xFFFFFF;
            }
        }
        return this.baseColor & 0xFFFFFF;
    }

    public int baseColor() {
        return this.baseColor & 0xFFFFFF;
    }

    /** 当前压着几层（GUI / 调试提示用） */
    public int layerCount() {
        return this.layers.size();
    }

    /**
     * 颜色控制器通电：把它的颜色压到栈顶。
     *
     * <p>同一台控制器重复激活只会**更新**自己那一层并被移到栈顶，
     * 绝不会叠出两层 —— 否则"关掉 C1"就只能弹掉一层，灯会永远卡在 C1 的颜色上。</p>
     */
    public void pushColorLayer(BlockPos ctrl, int color) {
        if (ctrl == null) {
            return;
        }
        this.removeLayerInternal(ctrl);
        this.layers.add(new ColorLayer(ctrl, color));
        this.applyResolved(this.cfg.rpm, this.cfg.on);
    }

    /** 颜色控制器断电：把自己那一层弹掉，剩下的最上层（或基础色）接手 */
    public void popColorLayer(BlockPos ctrl) {
        if (this.removeLayerInternal(ctrl)) {
            this.applyResolved(this.cfg.rpm, this.cfg.on);
        }
    }

    /**
     * 控制器在 GUI 里改了颜色。
     *
     * <p>只有**这一台已经激活**（层存在）时才立刻影响画面；没激活的话，
     * 新颜色就只存在控制器自己的配置里，等下次通电再压栈 —— 这正好是
     * 玩家要的"不管灯开没开，改的就是它的设定色"。</p>
     */
    public void updateColorLayer(BlockPos ctrl, int color) {
        for (ColorLayer l : this.layers) {
            if (l.sameOwner(ctrl)) {
                l.color = color & 0xFFFFFF;
                this.applyResolved(this.cfg.rpm, this.cfg.on);
                return;
            }
        }
    }

    private boolean removeLayerInternal(BlockPos ctrl) {
        for (int i = this.layers.size() - 1; i >= 0; i--) {
            if (this.layers.get(i).sameOwner(ctrl)) {
                this.layers.remove(i);
                return true;
            }
        }
        return false;
    }

    /**
     * 清掉"控制器已经不存在"的层。
     *
     * <p>为什么必须清：颜色控制器被拆掉时不会有人来通知这盏灯（灯可能隔着半张地图）。
     * 不清的话那层颜色会永远压在栈顶，玩家怎么弄都改不回来。</p>
     */
    private void pruneLayers() {
        if (this.world == null || this.world.isRemote || this.layers.isEmpty()) {
            return;
        }
        boolean removed = false;
        for (int i = this.layers.size() - 1; i >= 0; i--) {
            BlockPos p = this.layers.get(i).pos;
            if (p == null) {
                this.layers.remove(i);
                removed = true;
                continue;
            }
            if (!this.world.isBlockLoaded(p)) {
                continue;   // 没加载 ≠ 拆了，保持现状
            }
            if (!(this.world.getTileEntity(p) instanceof TileAlarmColor)) {
                this.layers.remove(i);
                removed = true;
            }
        }
        if (removed) {
            this.applyResolved(this.cfg.rpm, this.cfg.on);
        }
    }

    // ==================== 报警轮询 ====================

    /**
     * 每 {@link #SCAN_TICKS} 刻读一次数据源，等级变了才改颜色。
     *
     * <p>为什么是"变了才改"：{@link #applyConfig} 会 {@code setBlockState} +
     * {@link #broadcastState()}（给 96 格内每个玩家发 TE 包）。每刻无脑写就是
     * v4.4 灯圈那种卡顿的来源，而报警状态几分钟也不一定变一次。</p>
     */
    @Override
    public void update() {
        if (this.world == null || this.world.isRemote || this.source == null) {
            return;
        }
        if (--this.scanTimer > 0) {
            return;
        }
        this.scanTimer = SCAN_TICKS;
        // 顺手清掉"控制器已经被拆"的层：灯可能离控制器很远，没人会来通知它
        this.pruneLayers();
        this.poll();
    }

    private void poll() {
        // 区块没加载 ≠ 数据源没了：这时候什么都不做，否则走远一点灯就会自己灭
        if (!this.world.isBlockLoaded(this.source)) {
            return;
        }
        TileEntity te = this.world.getTileEntity(this.source);
        // ★ 老存档里可能记的是显示器的**非控制器格**（多方块只有控制器那格有方块实体）。
        //   点在旁边那几格时取不到 TE，以前就直接判"没数据源"⇒ 灯永远不联动。
        //   这里补一次换算：是显示器的一部分就找控制器。
        if (te == null
                && com.jiezhimod.block.ScreenMultiblock.isPart(
                        this.world.getBlockState(this.source).getBlock())) {
            BlockPos ctrl = com.jiezhimod.block.ScreenMultiblock.findController(this.world, this.source);
            if (ctrl != null) {
                te = this.world.getTileEntity(ctrl);
            }
        }
        AlertSignal sig;
        if (te instanceof TileDfcScreen) {
            TileDfcScreen screen = (TileDfcScreen) te;
            // 屏幕关着（没通红石）= 没在监视，别拿旧数据一直报警
            sig = screen.isPowered()
                    ? AlertRules.evaluate(screen.getData())
                    : new AlertSignal(AlertRules.OK, "off", "");
        } else if (te == null) {
            // 已经加载了却找不到方块实体 ⇒ 屏被拆了。按"正常"处理并留着绑定，
            // 重建之后再接上就行（玩家拆屏不一定想重新绑一次）
            sig = new AlertSignal(AlertRules.OK, "nosrc", "");
        } else {
            sig = new AlertSignal(AlertRules.OK, "nosrc", "");
        }
        if (sig.level == this.alertLevel) {
            return;
        }
        this.alertLevel = sig.level;
        // 报警等级给的只是**基础色**：颜色控制器若正压在栈顶，画面上仍是它那层颜色。
        // ★ 只改颜色 + 亮灭，**不碰转速**：转速归开关控制器（没绑就用默认档），
        //   否则玩家把转速调好，温度一波动就被报警改回去（v5.8.6 定案）。
        this.applyAlert(AlertRules.colorFor(sig.level), AlertRules.litFor(sig.level));
        dbgAlert(sig);
    }

    /** 只在等级变化时打一行（前 60 条），进游戏验联动时靠它判断"判没判到" */
    private static int dbgAlertCount;

    private void dbgAlert(AlertSignal sig) {
        if (dbgAlertCount++ < 60) {
            com.jiezhimod.JiezhiMod.warn("[Alarm] " + this.pos + " level=" + sig.level
                    + " " + sig.key + (sig.detail.isEmpty() ? "" : " (" + sig.detail + ")")
                    + " on=" + this.cfg.on + " rpm=" + this.cfg.rpm
                    + (this.rpmExplicit ? "(ctrl)" : ""));
        }
    }

    /**
     * 把颜色 / 转速推给周围玩家。
     *
     * <p>★★ 不能只靠 {@code notifyBlockUpdate}：它只发 {@code SPacketBlockChange}（方块状态），
     * <b>不带方块实体 NBT</b>；而 {@code SPacketUpdateTileEntity} 只在区块加载时随
     * {@code SPacketChunkData} 发一次。不自己发的话，服务端颜色改了、客户端画面一点不变
     * （v4.4 灯圈"永不变色"就是这么来的，见 docs/踩坑记录 #15）。</p>
     *
     * <p>这里直接发原版 TE 包，不用自建网络包：{@link #getUpdatePacket()} 已经把
     * 配置写进 NBT，客户端 {@link #onDataPacket} 读同一份 NBT。</p>
     */
    public void broadcastState() {
        if (this.world == null || this.world.isRemote) {
            return;
        }
        SPacketUpdateTileEntity pkt = this.getUpdatePacket();
        if (pkt == null) {
            return;
        }
        double range = 96.0D * 96.0D;
        for (Object o : this.world.playerEntities) {
            if (o instanceof net.minecraft.entity.player.EntityPlayerMP) {
                net.minecraft.entity.player.EntityPlayerMP p = (net.minecraft.entity.player.EntityPlayerMP) o;
                if (p.getDistanceSq(this.pos.getX() + 0.5D, this.pos.getY() + 0.5D,
                        this.pos.getZ() + 0.5D) <= range) {
                    p.connection.sendPacket(pkt);
                }
            }
        }
    }

    /** 关灯（控制台下降沿 / 拆除时的兜底） */
    public void turnOff() {
        this.applyConfig(this.cfg.withOn(false));
    }

    // ==================== 渲染用 ====================

    /**
     * 此刻灯芯转到第几度（0~360）。
     *
     * @param partialTicks 帧插值，避免 20Hz 的世界刻看起来一顿一顿
     */
    public float angleDeg(float partialTicks) {
        double degPerTick = this.cfg.degreesPerSecond() / 20.0D;
        if (degPerTick <= 0.0D) {
            return this.phaseOffset;
        }
        long t = this.world == null ? 0L : this.world.getTotalWorldTime();
        double deg = (t + partialTicks) * degPerTick + this.phaseOffset;
        return (float) MathHelper.positiveModulo(deg, 360.0D);
    }

    /** 坐标哈希 → 0~360 的固定相位（重进世界不变、相邻灯自然错开） */
    private float phaseFromPos() {
        if (this.pos == null) {
            return 0.0F;
        }
        int h = this.pos.getX() * 73856093 ^ this.pos.getY() * 19349663 ^ this.pos.getZ() * 83492791;
        return Math.abs(h % 360);
    }

    // ==================== ISpotLightSource（v5.8.0 开放 API） ====================

    /** 光源中心 = 方块几何中心。真正的光束起点由 {@code RenderAlarmLight.beamMouth} 另行内缩 */
    @Override
    public Vec3d getLightPos() {
        return new Vec3d(this.pos.getX() + 0.5D, this.pos.getY() + 0.5D, this.pos.getZ() + 0.5D);
    }

    /** 灯色（RGB；全 0 = 无可见光，收集器会跳过） */
    @Override
    public int getLightColor() {
        return this.cfg.color & 0xFFFFFF;
    }

    /** 射程按安装方式分档（立杆 8 / 挂壁 10 / 吊顶 10 格） */
    @Override
    public float getLightRange() {
        return lightType().range();
    }

    /** 安装方式（FLOOR / WALL / CEILING），由灯轴朝向判 */
    @Override
    public LightType getLightType() {
        return lightType();
    }

    /** 灯轴 → 安装方式；世界没加载 / 不是本方块时兜底为 WALL（最保守：窄锥、单束） */
    private LightType lightType() {
        if (this.world == null || this.pos == null) {
            return LightType.WALL;
        }
        IBlockState st = this.world.getBlockState(this.pos);
        if (!(st.getBlock() instanceof BlockAlarmLight)) {
            return LightType.WALL;
        }
        net.minecraft.util.math.Vec3i n = st.getValue(BlockAlarmLight.FACING).getDirectionVec();
        return LightType.classify(new Vec3d(n.getX(), n.getY(), n.getZ()));
    }

    @Override
    public void onLoad() {
        super.onLoad();
        this.phaseOffset = this.phaseFromPos();
    }

    @Override
    public void setPos(BlockPos posIn) {
        super.setPos(posIn);
        this.phaseOffset = this.phaseFromPos();
    }

    // ==================== NBT / 同步 ====================

    /**
     * ★★★ 只有方块被换成别的方块时才丢弃这个方块实体。
     *
     * <p>1.12.2 的 {@code TileEntity.shouldRefresh} 对**非原版类**默认是
     * {@code oldState != newState} —— 这里每改一次自己的方块状态
     * （开/关 ON 每变一次就写一次），默认实现就会把整个方块实体**销毁重建**，
     * 存在里面的配置全部回到默认值。方块还是同一个方块，只是属性位变了，
     * 不该换方块实体。</p>
     */
    @Override
    public boolean shouldRefresh(World world, BlockPos pos, IBlockState oldState, IBlockState newState) {
        return oldState.getBlock() != newState.getBlock();
    }

    @Override
    public void readFromNBT(NBTTagCompound compound) {
        super.readFromNBT(compound);
        this.cfg.readFromNBT(compound);
        this.phaseOffset = this.phaseFromPos();
        this.source = compound.hasKey("AlarmSrcX")
                ? new BlockPos(compound.getInteger("AlarmSrcX"),
                        compound.getInteger("AlarmSrcY"), compound.getInteger("AlarmSrcZ"))
                : null;
        // 旧存档只有 AColor（= 当时的颜色），把它当基础色，层栈为空
        this.baseColor = compound.hasKey("ABaseColor")
                ? (compound.getInteger("ABaseColor") & 0xFFFFFF)
                : (this.cfg.color & 0xFFFFFF);
        this.layers.clear();
        NBTTagList list = compound.getTagList("ALayers", 10);
        for (int i = 0; i < list.tagCount(); i++) {
            NBTTagCompound t = list.getCompoundTagAt(i);
            BlockPos p = new BlockPos(t.getInteger("X"), t.getInteger("Y"), t.getInteger("Z"));
            this.layers.add(new ColorLayer(p, t.getInteger("C")));
        }
        // AColor 存的是"当时生效的颜色"，层栈重放一遍才是当前该画的那一份
        this.cfg.color = this.effectiveColor();
        this.rpmExplicit = compound.getBoolean("ARpmCtrl");
        // 历史数据自愈：没有"控制器设过"的标记却存着 0 rpm ⇒ 那是旧报警代码写的，
        // 直接改回默认档（否则读档后这盏灯永远亮着不转）。
        if (!this.rpmExplicit && this.cfg.rpm <= 0) {
            this.cfg.rpm = AlertRules.RPM_DEFAULT;
        }
        // 等级不存盘：重载后 10 刻内会重新判一次，存了反而可能和现场不符
        this.alertLevel = -1;
        this.scanTimer = 0;
    }

    @Override
    public NBTTagCompound writeToNBT(NBTTagCompound compound) {
        super.writeToNBT(compound);
        this.cfg.writeToNBT(compound);
        compound.setInteger("ABaseColor", this.baseColor & 0xFFFFFF);
        compound.setBoolean("ARpmCtrl", this.rpmExplicit);
        NBTTagList list = new NBTTagList();
        for (ColorLayer l : this.layers) {
            if (l.pos == null) {
                continue;
            }
            NBTTagCompound t = new NBTTagCompound();
            t.setInteger("X", l.pos.getX());
            t.setInteger("Y", l.pos.getY());
            t.setInteger("Z", l.pos.getZ());
            t.setInteger("C", l.color & 0xFFFFFF);
            list.appendTag(t);
        }
        compound.setTag("ALayers", list);
        if (this.source != null) {
            compound.setInteger("AlarmSrcX", this.source.getX());
            compound.setInteger("AlarmSrcY", this.source.getY());
            compound.setInteger("AlarmSrcZ", this.source.getZ());
        }
        return compound;
    }

    @Override
    public NBTTagCompound getUpdateTag() {
        NBTTagCompound c = super.getUpdateTag();
        this.cfg.writeToNBT(c);
        // AColor 已经是"生效色"，客户端拿它画画面就够；ABaseColor 顺手带上，
        // 免得客户端那份 baseColor 一直停在默认值（将来若在客户端算色就会跳）。
        c.setInteger("ABaseColor", this.baseColor & 0xFFFFFF);
        c.setBoolean("ARpmCtrl", this.rpmExplicit);
        return c;
    }

    @Override
    public SPacketUpdateTileEntity getUpdatePacket() {
        return new SPacketUpdateTileEntity(this.pos, 1, this.getUpdateTag());
    }

    @Override
    public void onDataPacket(NetworkManager net, SPacketUpdateTileEntity pkt) {
        this.cfg.readFromNBT(pkt.getNbtCompound());
        if (pkt.getNbtCompound().hasKey("ABaseColor")) {
            this.baseColor = pkt.getNbtCompound().getInteger("ABaseColor") & 0xFFFFFF;
        }
        if (pkt.getNbtCompound().hasKey("ARpmCtrl")) {
            this.rpmExplicit = pkt.getNbtCompound().getBoolean("ARpmCtrl");
        }
        this.phaseOffset = this.phaseFromPos();
        if (this.world != null) {
            // 方块状态里的 ON 也要跟上，否则原版光照还是旧的那一档
            IBlockState state = this.world.getBlockState(this.pos);
            if (state.getBlock() instanceof BlockAlarmLight
                    && state.getValue(BlockAlarmLight.ON).booleanValue() != this.cfg.on) {
                this.world.setBlockState(this.pos,
                        state.withProperty(BlockAlarmLight.ON, Boolean.valueOf(this.cfg.on)), 2);
            }
        }
    }

    /** 渲染包围盒要放大：光锥扫出去好几十格，按 1 格算会被整块裁掉 */
    @Override
    public double getMaxRenderDistanceSquared() {
        return 128.0D * 128.0D;
    }

    @Override
    public net.minecraft.util.math.AxisAlignedBB getRenderBoundingBox() {
        // v4.7：光柱 8 格长、远端半径 3.5，几何最远伸到约 8.7 格，
        // 按 8 格框会在屏幕边缘把光柱尾部整段裁掉 —— 放大到 12
        return new net.minecraft.util.math.AxisAlignedBB(this.pos).grow(12.0D);
    }
}
