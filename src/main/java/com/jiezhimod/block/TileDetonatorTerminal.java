package com.jiezhimod.block;

import com.jiezhimod.terminal.DetonatorLink;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.play.server.SPacketUpdateTileEntity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ITickable;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 引爆终端（2×2×1 液晶台机）的方块实体。
 *
 * <h3>它自己不引爆：直接控制引爆器</h3>
 * 真正的起爆由**引爆器**（诅咒版 addon 的 {@code CoreDetonatorTE}）执行：
 * 终端通过激光链接器绑定引爆器后，起爆按钮做的正是作者 GUI 里那个 TNT 按钮的事 ——
 * 把引爆器的 {@code isOn} 打开，并调用核心的 {@code setDetonation(true)}
 * （同时保留"引爆器能量 ≥ 5×10¹² 才能起爆"的原始规则）。
 * v5.9.0 只设了 {@code isOn}，核心根本没进入倒计时 —— 这就是"引爆装置没起作用"的根因。
 *
 * <h3>密码跟着引爆器走（不自己造密码）</h3>
 * 密码就是引爆器 TE 里的 {@code code} 字段：
 * <ul>
 *   <li>引爆器**已经设过密码**：终端只能输入同样的密码解锁（OK 发送校验）；</li>
 *   <li>引爆器**还没设密码**：终端第一次输入的非空数字串就是给**引爆器**设密码；</li>
 *   <li>终端不再自己落盘任何密码字段（旧存档里的 "Code" 直接作废）。</li>
 * </ul>
 * 解锁后按玩家记 5 分钟操作权，这只是会话授权，不是第二套密码。
 */
public class TileDetonatorTerminal extends TileEntity implements ITickable {

    /** 解锁有效期（毫秒）：5 分钟 */
    public static final long AUTH_MS = 5L * 60L * 1000L;
    /**
     * 密码长度：**与引爆器一致，位数不限**（作者 keypad 只是把按键 0~9 依次拼接，
     * 只要求非空，没有任何上限；v5.9.3 前终端擅自限制 4~6 位，导致长密码永远对不上）。
     */
    public static final int CODE_MIN = 1;

    private boolean powered = true;
    private BlockPos detonator;

    /** 玩家 -> 解锁到期时刻（本地时钟毫秒） */
    private final Map<UUID, Long> authorized = new HashMap<UUID, Long>();

    // ---- 从引爆器读回来的实时状态（服务端算，客户端靠 TE 包同步）----
    private boolean linked;
    private boolean codeSet;
    /** 起爆指令已下达（核心正在倒计时） */
    private boolean armed;
    /** 引爆器的脉冲源开关 isOn（作者默认就是 true，只表示"参与充能/上报"，不等于起爆） */
    private boolean pulserOn;
    private long charge;
    private boolean coreDetonating;
    private int fuseSec = -1;
    /** 剩余倒计时毫秒（-1 = 未在倒计时）；给客户端屏幕做平滑插值 */
    private int fuseMs = -1;

    private int scanTimer;
    /** 周期性补发状态包的计数器：防止玩家进服瞬间错过一次变更后再也收不到 */
    private int resyncTimer;
    private int prevTimer;
    private long prevTimerAtMs;
    private double unitsPerSec = 20.0D;

    // ---- 客户端显示用 ----
    /** 客户端开机时刻（只用于方屏的开机命令行时间轴） */
    private long clientBootMs;
    /** 客户端最近一次收到状态包的时刻 */
    private long clientStateAtMs;

    public boolean isPowered() {
        return this.powered;
    }

    public void setPowered(boolean on) {
        if (this.powered == on) {
            return;
        }
        this.powered = on;
        this.markDirty();
        this.syncToClient();
    }

    public boolean togglePowered() {
        this.setPowered(!this.powered);
        return this.powered;
    }

    public BlockPos detonatorPos() {
        return this.detonator;
    }

    public void bindDetonator(BlockPos pos) {
        this.detonator = pos == null ? null : pos.toImmutable();
        this.scanTimer = 0;
        this.markDirty();
        this.syncToClient();
    }

    // ==================== 密码（代理到引爆器） ====================

    /** 引爆器是否设了密码（未接引爆器时视为没有） */
    public boolean hasCode() {
        return this.codeSet;
    }

    public static boolean validDigits(String digits) {
        if (digits == null || digits.length() < CODE_MIN) {
            return false;
        }
        for (int i = 0; i < digits.length(); i++) {
            char c = digits.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    /**
     * 给**引爆器**设密码（仅当引爆器还没有密码时）。设置成功后自动给操作者解锁 ——
     * 与作者 GUI 的 key=30 行为一致（设码即解锁）。
     */
    public boolean setCode(EntityPlayer player, String digits) {
        if (player == null || !validDigits(digits)) {
            return false;
        }
        TileEntity det = this.detonatorTE();
        if (det == null || DetonatorLink.hasCode(det)) {
            return false;
        }
        if (!DetonatorLink.setCodeIfEmpty(det, digits)) {
            return false;
        }
        this.codeSet = true;
        this.authorized.put(player.getUniqueID(), System.currentTimeMillis() + AUTH_MS);
        this.markDirty();
        this.syncToClient();
        return true;
    }

    /** 校验密码（以引爆器里的 code 为准）；正确则给这名玩家 5 分钟操作权 */
    public boolean tryAuth(EntityPlayer player, String digits) {
        if (player == null) {
            return false;
        }
        TileEntity det = this.detonatorTE();
        if (det == null || !DetonatorLink.checkCode(det, digits)) {
            return false;
        }
        this.authorized.put(player.getUniqueID(), System.currentTimeMillis() + AUTH_MS);
        return true;
    }

    public boolean isAuthorized(EntityPlayer player) {
        if (player == null) {
            return false;
        }
        Long until = this.authorized.get(player.getUniqueID());
        if (until == null) {
            return false;
        }
        if (until.longValue() < System.currentTimeMillis()) {
            this.authorized.remove(player.getUniqueID());
            return false;
        }
        return true;
    }

    // ==================== 起爆 / 中止 ====================

    /**
     * 起爆按钮：与作者 GUI 的 TNT 按钮等价 —— 打开引爆器脉冲源（isOn）并
     * 让核心进入倒计时（setDetonation(true)）。能量不足 / 未对准核心时拒绝。
     */
    public Result arm(EntityPlayer player) {
        if (!this.powered) {
            return Result.OFF;
        }
        if (!this.isAuthorized(player)) {
            return Result.LOCKED;
        }
        TileEntity det = this.detonatorTE();
        if (det == null) {
            return Result.NO_LINK;
        }
        TileEntity core = DetonatorLink.coreOf(det);
        if (core == null) {
            return Result.NO_CORE;
        }
        if (DetonatorLink.power(det) < DetonatorLink.REQUIRED_POWER) {
            return Result.NO_POWER;
        }
        if (!DetonatorLink.setOn(det, true)) {
            return Result.NO_LINK;
        }
        if (!DetonatorLink.setDetonationOnCore(core, true)) {
            return Result.NO_CORE;
        }
        this.pulserOn = true;
        this.armed = true;
        this.coreDetonating = true;
        this.markDirty();
        this.syncToClient();
        return Result.OK;
    }

    /** 中止 / 关闭引爆器（同样要解锁）：核心退出倒计时 + 关闭脉冲源 */
    public Result disarm(EntityPlayer player) {
        if (!this.isAuthorized(player)) {
            return Result.LOCKED;
        }
        TileEntity det = this.detonatorTE();
        if (det == null) {
            return Result.NO_LINK;
        }
        TileEntity core = DetonatorLink.coreOf(det);
        if (core != null) {
            DetonatorLink.setDetonationOnCore(core, false);
        }
        DetonatorLink.setOn(det, false);
        this.pulserOn = false;
        this.armed = false;
        this.coreDetonating = false;
        this.fuseSec = -1;
        this.fuseMs = -1;
        this.markDirty();
        this.syncToClient();
        return Result.OK;
    }

    public enum Result {
        OK, OFF, LOCKED, NO_LINK, NO_CORE, NO_POWER
    }

    // ==================== 读数 ====================

    private TileEntity detonatorTE() {
        if (this.world == null || this.detonator == null || !this.world.isBlockLoaded(this.detonator)) {
            return null;
        }
        TileEntity te = this.world.getTileEntity(this.detonator);
        return DetonatorLink.isDetonator(te) ? te : null;
    }

    @Override
    public void update() {
        if (this.world == null || this.world.isRemote) {
            return;
        }
        if (--this.scanTimer > 0) {
            return;
        }
        this.scanTimer = 5;

        TileEntity det = this.detonatorTE();
        boolean linkNow = det != null;
        boolean codeNow = linkNow && DetonatorLink.hasCode(det);
        boolean pulserNow = linkNow && DetonatorLink.isOn(det);
        long powerNow = linkNow ? DetonatorLink.power(det) : 0L;

        boolean coreNow = false;
        int fuseNow = -1;
        int fuseMsNow = -1;
        if (linkNow) {
            TileEntity core = DetonatorLink.coreOf(det);
            if (core != null) {
                coreNow = DetonatorLink.detonating(core);
                int raw = DetonatorLink.detonationTimer(core);
                // 校准 timer 单位：作者原文 timeRemaining = 30 - timer/20，
                // 但不同版本 tick 率可能不同，用相邻两次增量反推更稳。
                long nowMs = System.currentTimeMillis();
                if (raw > 0 && this.prevTimer > 0 && raw > this.prevTimer
                        && nowMs > this.prevTimerAtMs) {
                    double perMs = (raw - this.prevTimer) / (double) (nowMs - this.prevTimerAtMs);
                    if (perMs > 0.0D) {
                        this.unitsPerSec = Math.max(1.0D, Math.min(400.0D, perMs * 1000.0D));
                    }
                }
                if (raw > 0) {
                    this.prevTimer = raw;
                    this.prevTimerAtMs = nowMs;
                }
                if (coreNow) {
                    double remain = com.jiezhimod.dfc.OverlayBanner.DETONATE_FUSE_SECONDS
                            - raw / this.unitsPerSec;
                    remain = Math.max(0.0D, Math.min(
                            com.jiezhimod.dfc.OverlayBanner.DETONATE_FUSE_SECONDS, remain));
                    fuseNow = (int) Math.ceil(remain);
                    fuseMsNow = (int) Math.round(remain * 1000.0D);
                }
            }
        }

        boolean changed = linkNow != this.linked || codeNow != this.codeSet
                || coreNow != this.armed || pulserNow != this.pulserOn
                || powerNow != this.charge || coreNow != this.coreDetonating
                || fuseNow != this.fuseSec || fuseMsNow != this.fuseMs;
        this.linked = linkNow;
        this.codeSet = codeNow;
        this.armed = coreNow;
        this.pulserOn = pulserNow;
        this.charge = powerNow;
        this.coreDetonating = coreNow;
        this.fuseSec = fuseNow;
        this.fuseMs = fuseMsNow;
        if (changed) {
            this.markDirty();
            this.syncToClient();
        }
        // 兜底：即使状态没变，也每 2 秒给附近玩家补一份完整状态（含 linked/charge）。
        if (++this.resyncTimer >= 40) {
            this.resyncTimer = 0;
            this.syncToClient();
        }
    }

    // ==================== 同步 ====================

    public void syncToClient() {
        if (this.world == null || this.world.isRemote) {
            return;
        }
        SPacketUpdateTileEntity pkt = this.getUpdatePacket();
        if (pkt == null) {
            return;
        }
        double range = 64.0D * 64.0D;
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

    @Override
    public NBTTagCompound getUpdateTag() {
        NBTTagCompound c = super.getUpdateTag();
        c.setBoolean("Powered", this.powered);
        c.setBoolean("Linked", this.linked);
        c.setBoolean("Armed", this.armed);
        c.setBoolean("PulserOn", this.pulserOn);
        c.setLong("Charge", this.charge);
        c.setBoolean("CoreDet", this.coreDetonating);
        c.setInteger("Fuse", this.fuseSec);
        c.setInteger("FuseMs", this.fuseMs);
        c.setBoolean("CodeSet", this.codeSet);
        return c;
    }

    @Override
    public SPacketUpdateTileEntity getUpdatePacket() {
        return new SPacketUpdateTileEntity(this.pos, 2, this.getUpdateTag());
    }

    @Override
    public void onDataPacket(NetworkManager net, SPacketUpdateTileEntity pkt) {
        NBTTagCompound c = pkt.getNbtCompound();
        boolean wasPowered = this.powered;
        this.powered = c.getBoolean("Powered");
        this.linked = c.getBoolean("Linked");
        this.armed = c.getBoolean("Armed");
        this.pulserOn = c.getBoolean("PulserOn");
        this.charge = c.getLong("Charge");
        this.coreDetonating = c.getBoolean("CoreDet");
        this.fuseSec = c.hasKey("Fuse") ? c.getInteger("Fuse") : -1;
        this.fuseMs = c.hasKey("FuseMs") ? c.getInteger("FuseMs") : -1;
        this.codeSet = c.getBoolean("CodeSet");
        this.clientStateAtMs = System.currentTimeMillis();
        // 开机时间轴：与 4×3 显示器同一套规则 —— 开机瞬间 / 区块重载后的第一包都重走启动流程
        if (this.powered) {
            if (!wasPowered || this.clientBootMs <= 0L) {
                this.clientBootMs = System.currentTimeMillis();
            }
        } else {
            this.clientBootMs = 0L;
        }
    }

    public boolean linked() {
        return this.linked;
    }

    public boolean armed() {
        return this.armed;
    }

    public boolean pulserOn() {
        return this.pulserOn;
    }

    public long charge() {
        return this.charge;
    }

    public boolean coreDetonating() {
        return this.coreDetonating;
    }

    public int fuseSec() {
        return this.fuseSec;
    }

    public int fuseMs() {
        return this.fuseMs;
    }

    public boolean codeSet() {
        return this.codeSet;
    }

    // ==================== 客户端显示（开机时间轴 + 屏幕插值） ====================

    /** 客户端开机已过毫秒；未收到过包时返回 Long.MAX_VALUE（直接显示主界面） */
    @SideOnly(Side.CLIENT)
    public long clientBootElapsedMs() {
        if (this.clientBootMs <= 0L) {
            return Long.MAX_VALUE;
        }
        return System.currentTimeMillis() - this.clientBootMs;
    }

    /**
     * 客户端屏幕用的倒计时秒数（含小数）。状态包 5 刻才来一次，
     * 两次之间按本地时钟往下扣，屏幕上才是连续跳动的读数。
     *
     * @return &lt; 0 表示当前没有在倒计时
     */
    @SideOnly(Side.CLIENT)
    public double clientFuseSeconds() {
        if (!this.coreDetonating || this.fuseMs < 0) {
            return -1.0D;
        }
        long dt = System.currentTimeMillis() - this.clientStateAtMs;
        double rem = (this.fuseMs - dt) / 1000.0D;
        return Math.max(0.0D, rem);
    }

    // ==================== 存档 ====================

    @Override
    public void readFromNBT(NBTTagCompound c) {
        super.readFromNBT(c);
        this.powered = !c.hasKey("Powered") || c.getBoolean("Powered");
        // 旧版终端自带密码，现在一律以引爆器的 code 为准：旧字段读出即丢弃
        c.removeTag("Code");
        this.scanTimer = 0;
        // 【v5.9.5 修】这里原先无条件把这些同步字段清成 false/-1。
        // 但客户端进服时，区块数据包里的方块实体正是 getUpdateTag() 的这份 NBT ——
        // 服务端此时 linked=true，客户端读完却被清回 false，而服务端状态没再变过
        // （changed=false 不再发包），于是"退出重进永远显示未接入"。
        // 有键就照读；服务端读盘时 writeToNBT 没写这些键，自然回落到默认值再由 update() 重算。
        this.linked = c.getBoolean("Linked");
        this.codeSet = c.getBoolean("CodeSet");
        this.armed = c.getBoolean("Armed");
        this.pulserOn = c.getBoolean("PulserOn");
        this.charge = c.getLong("Charge");
        this.coreDetonating = c.getBoolean("CoreDet");
        this.fuseSec = c.hasKey("Fuse") ? c.getInteger("Fuse") : -1;
        this.fuseMs = c.hasKey("FuseMs") ? c.getInteger("FuseMs") : -1;
        if (c.hasKey("DetX")) {
            this.detonator = new BlockPos(c.getInteger("DetX"), c.getInteger("DetY"),
                    c.getInteger("DetZ"));
        } else {
            this.detonator = null;
        }
    }

    @Override
    public NBTTagCompound writeToNBT(NBTTagCompound c) {
        super.writeToNBT(c);
        c.setBoolean("Powered", this.powered);
        if (this.detonator != null) {
            c.setInteger("DetX", this.detonator.getX());
            c.setInteger("DetY", this.detonator.getY());
            c.setInteger("DetZ", this.detonator.getZ());
        }
        return c;
    }

    @Override
    public AxisAlignedBB getRenderBoundingBox() {
        return new AxisAlignedBB(this.pos).grow(2.0D).expand(0.0D, 1.0D, 0.0D);
    }

    /** 方块状态没变就保留本实体（终端不写自己的方块状态，但这条覆写是习惯性保险） */
    @Override
    public boolean shouldRefresh(World world, BlockPos pos,
                                 net.minecraft.block.state.IBlockState oldState,
                                 net.minecraft.block.state.IBlockState newState) {
        return oldState.getBlock() != newState.getBlock();
    }

    // ==================== 客户端渲染缓存 ====================

    /**
     * 屏幕画布（字段类型是 Object 是刻意的：服务端用不到客户端类，避免类加载问题）。
     * 与 4×3 显示器一样，方屏现在是一块**动态液晶屏**，不再是一张静态贴图。
     */
    private Object canvasHolder;

    @SideOnly(Side.CLIENT)
    public com.jiezhimod.client.render.TerminalCanvas canvas() {
        if (this.canvasHolder == null) {
            com.jiezhimod.client.render.TerminalCanvas c =
                    new com.jiezhimod.client.render.TerminalCanvas();
            c.setLocation(new net.minecraft.util.ResourceLocation("jiezhimod",
                    "detterm_" + this.pos.getX() + "_" + this.pos.getY() + "_" + this.pos.getZ()
                            + "_" + Integer.toHexString(System.identityHashCode(this))));
            this.canvasHolder = c;
        }
        return (com.jiezhimod.client.render.TerminalCanvas) this.canvasHolder;
    }

    @Override
    public void invalidate() {
        super.invalidate();
        if (this.world != null && this.world.isRemote
                && this.canvasHolder instanceof com.jiezhimod.client.render.TerminalCanvas) {
            ((com.jiezhimod.client.render.TerminalCanvas) this.canvasHolder).dispose();
            this.canvasHolder = null;
        }
    }
}
