package com.jiezhimod.block;

import net.minecraft.util.ITickable;
import net.minecraft.util.math.BlockPos;

/**
 * 警报灯开关控制器（v5.8.1）：**只看红石**，通电开灯、断电关灯。
 *
 * <h3>为什么红石在这里判，而不是在灯上</h3>
 * 灯本身不吃红石（它要能贴天花板、贴墙、离地十米），把"信号"和"灯"解耦之后，
 * 一根红石线就能同时开关半张车间里的所有警示灯，而不用每个灯脚底下都拉线。
 * 控制器只有一个入口，用 {@link #update()} 每刻读一次电平就够，
 * 上升沿 / 下降沿各处理一次比"邻居变化时乱猜"稳。
 *
 * <h3>和颜色控制器的分工</h3>
 * 开关只管 {@code on}，颜色只管颜色 ——
 * 所以"先通电再改颜色"和"先改颜色再通电"看到的都是同一个结果。
 */
public class TileAlarmSwitch extends TileAlarmControl implements ITickable {

    /** 可选转速（转/分）。0 = 只亮不转；上限见 {@code AlarmConfig.MAX_RPM}（120） */
    public static final int[] RPM_CHOICES = {0, 10, 30, 60, 90, 120};

    /** 默认转速：与报警联动用的默认档同一个数（`AlertRules.RPM_DEFAULT`），只此一处定义 */
    public static final int DEFAULT_RPM = com.jiezhimod.alarm.AlertRules.RPM_DEFAULT;

    private boolean lastRedstone;
    private boolean redstoneSeen;

    /** 当前是否在给灯通电（界面 / 提示用） */
    private boolean powered;

    /**
     * 通电时给灯推的转速（v5.8.5）。
     *
     * <p>以前开关只管"亮 / 灭"，转速沿用灯上一次被谁写成什么样 ——
     * 结果一盏从未被颜色控制器碰过的灯通电后**只亮不转**，看起来像坏了。
     * 现在转速归开关控制器管，通电时连转速一起推下去。</p>
     */
    private int rpm = DEFAULT_RPM;

    public boolean isPowered() {
        return this.powered;
    }

    public int rpm() {
        return this.rpm;
    }

    /**
     * 设置转速并立刻生效（通电中会马上推给所有成员灯）。
     *
     * @return 是否真的变了（界面据此决定要不要刷新）
     */
    public boolean setRpm(int value) {
        int v = com.jiezhimod.alarm.AlarmConfig.clampRpm(value);
        if (v == this.rpm) {
            return false;
        }
        this.rpm = v;
        this.markDirty();
        if (this.world != null && !this.world.isRemote) {
            if (this.powered) {
                this.apply(true);
            }
            // 转速要发给客户端：界面里要显示当前值，而 SPacketUpdateTileEntity
            // 只在区块加载时发一次，不自己补一包界面会永远显示默认值。
            this.syncToClient();
        }
        return true;
    }

    @Override
    public void update() {
        if (this.world == null || this.world.isRemote) {
            return;
        }
        boolean now = this.world.isBlockIndirectlyGettingPowered(this.pos) > 0;
        if (!this.redstoneSeen) {
            // 加载后的第一次读数不算"边沿"，但**必须按现场状态无条件推一遍**。
            // ★ 以前写成"只有和存档值不同才推"，于是：存档时控制器是通电态、
            //   而每盏灯自己的 NBT 还停在 off（比如上次退出时刚断电），
            //   读档后灯就再也不会被点亮 —— 玩家看到的就是"通电了但不转"（v5.8.6 实机）。
            //   推一遍是幂等的（最多 64 盏灯，各写一次自己的配置），代价可以忽略。
            this.redstoneSeen = true;
            this.lastRedstone = now;
            this.powered = now;
            this.apply(now);
            this.setActive(now);
            this.markDirty();
            this.syncToClient();
            return;
        }
        if (now == this.lastRedstone) {
            return;
        }
        this.lastRedstone = now;
        this.powered = now;
        this.apply(now);
        this.setActive(now);
        this.markDirty();
        this.syncToClient();
    }

    @Override
    public boolean addMember(BlockPos pos) {
        boolean ok = super.addMember(pos);
        // 控制器此刻就通着电：新绑定的灯立刻亮，不用等下一次红石边沿
        if (ok && this.powered && this.world != null && !this.world.isRemote) {
            TileAlarmLight light = memberLight(pos);
            if (light != null) {
                light.applySwitch(true, this.rpm);
            }
        }
        return ok;
    }

    /** 立刻按给定状态推一遍（放方块 / 调试用），不等红石边沿 */
    public void apply(boolean on) {
        if (this.world == null || this.world.isRemote) {
            return;
        }
        for (BlockPos p : this.members()) {
            TileAlarmLight light = memberLight(p);
            if (light != null) {
                light.applySwitch(on, this.rpm);
            }
        }
    }

    // ==================== NBT ====================

    @Override
    public void readFromNBT(net.minecraft.nbt.NBTTagCompound c) {
        super.readFromNBT(c);
        this.powered = c.getBoolean("AlarmPowered");
        // 没有键 = 老存档：用默认转速（不是 0，否则读档后灯"亮着不转"）
        this.rpm = c.hasKey("AlarmRpm")
                ? com.jiezhimod.alarm.AlarmConfig.clampRpm(c.getInteger("AlarmRpm"))
                : DEFAULT_RPM;
        // 重载后第一次 update 会重新读电平，这里先按存下来的值对齐，
        // 免得"读档瞬间红灯线已经通着"的那一帧被判成边沿
        this.lastRedstone = this.powered;
        this.redstoneSeen = false;
    }

    @Override
    public net.minecraft.nbt.NBTTagCompound writeToNBT(net.minecraft.nbt.NBTTagCompound c) {
        super.writeToNBT(c);
        c.setBoolean("AlarmPowered", this.powered);
        c.setInteger("AlarmRpm", this.rpm);
        return c;
    }
}
