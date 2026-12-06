package com.jiezhimod.block;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ITickable;
import net.minecraft.util.math.BlockPos;

/**
 * 警报灯颜色控制器（v5.8.1）：GUI 里设一个 RGB，红石通电就把绑定的灯刷成这个颜色。
 *
 * <h3>可叠加是怎么做出来的</h3>
 * 通电 = 在自己的每盏灯上**压一层**颜色（{@link TileAlarmLight#pushColorLayer}），
 * 断电 = 把自己那一层**弹掉**。灯取"最上面那层"，于是：
 * <pre>
 *   C1(黄) 通电            → 灯黄
 *   C1 仍通电，C2(橙) 通电  → 灯橙      （C1 那层还在下面）
 *   C2 断电                → 灯退回黄    （继承 C1）
 *   C1 断电                → 灯回到基础色
 * </pre>
 * 层里记的是**控制器的坐标**，所以关掉的一定是"自己那一层"，
 * 不会误伤别的控制器，也不会同一台控制器叠出两层。
 *
 * <h3>灯没亮也能改色</h3>
 * 改色只改控制器自己的配置，并对"已经压上去的层"做同步更新；
 * 没通电的灯没有任何层，等下次通电才压栈 —— 也就是"改的是设定色"。
 */
public class TileAlarmColor extends TileAlarmControl implements ITickable {

    /** 出厂默认：琥珀黄（工控面板上最常见的那种） */
    public static final int DEFAULT_COLOR = 0xFFC400;

    private int color = DEFAULT_COLOR;
    private boolean powered;
    private boolean lastRedstone;
    private boolean redstoneSeen;

    public int color() {
        return this.color & 0xFFFFFF;
    }

    public boolean isPowered() {
        return this.powered;
    }

    /**
     * 改设定色。
     *
     * @param rgb 0xRRGGBB
     */
    public void setColor(int rgb) {
        int next = rgb & 0xFFFFFF;
        if (next == this.color) {
            return;
        }
        this.color = next;
        this.markDirty();
        if (this.world != null && !this.world.isRemote) {
            // 已经压在灯上的那层立刻跟着变（灯灭着时这里什么都不会发生，正是预期）
            for (BlockPos p : this.members()) {
                TileAlarmLight light = memberLight(p);
                if (light != null) {
                    light.updateColorLayer(this.pos, next);
                }
            }
            this.syncToClient();
        }
    }

    /**
     * 客户端专用：只更新界面显示用的颜色，不触发任何同步。
     *
     * <p>服务端推下来的权威值走这里 —— 客户端没有权威，反过来再推给灯就会打架。</p>
     */
    public void setClientColor(int rgb) {
        this.color = rgb & 0xFFFFFF;
    }

    @Override
    public boolean addMember(BlockPos pos) {
        boolean ok = super.addMember(pos);
        // 控电制器此刻就通着电：新绑定的灯要立刻吃到颜色，不用等下一次边沿
        if (ok && this.powered && this.world != null && !this.world.isRemote) {
            TileAlarmLight light = memberLight(pos);
            if (light != null) {
                light.pushColorLayer(this.pos, this.color);
            }
        }
        return ok;
    }

    @Override
    public boolean removeMember(BlockPos pos) {
        boolean ok = super.removeMember(pos);
        if (ok && this.world != null && !this.world.isRemote) {
            TileAlarmLight light = memberLight(pos);
            if (light != null) {
                light.popColorLayer(this.pos);
            }
        }
        return ok;
    }

    // ==================== 红石 ====================

    @Override
    public void update() {
        if (this.world == null || this.world.isRemote) {
            return;
        }
        boolean now = this.world.isBlockIndirectlyGettingPowered(this.pos) > 0;
        if (!this.redstoneSeen) {
            this.redstoneSeen = true;
            this.lastRedstone = now;
            // 读档时红线可能本来就通着：**无条件补推一次**（和开关控制器同一条规则）。
            // pushColorLayer / popColorLayer 都是幂等的（先按控制器坐标去重再压），
            // 所以重复推不会叠出第二层。
            this.powered = now;
            this.apply(now);
            this.setActive(now);
            this.markDirty();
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

    /** 立刻压 / 弹自己那一层（红石边沿与读档兜底共用） */
    public void apply(boolean on) {
        if (this.world == null || this.world.isRemote) {
            return;
        }
        for (BlockPos p : this.members()) {
            TileAlarmLight light = memberLight(p);
            if (light == null) {
                continue;
            }
            if (on) {
                light.pushColorLayer(this.pos, this.color);
            } else {
                light.popColorLayer(this.pos);
            }
        }
    }

    // ==================== NBT ====================

    @Override
    public void readFromNBT(NBTTagCompound c) {
        super.readFromNBT(c);
        this.color = c.hasKey("AlarmColor") ? (c.getInteger("AlarmColor") & 0xFFFFFF) : DEFAULT_COLOR;
        this.powered = c.getBoolean("AlarmPowered");
        this.lastRedstone = this.powered;
        this.redstoneSeen = false;
    }

    @Override
    public NBTTagCompound writeToNBT(NBTTagCompound c) {
        super.writeToNBT(c);
        c.setInteger("AlarmColor", this.color & 0xFFFFFF);
        c.setBoolean("AlarmPowered", this.powered);
        return c;
    }

    @Override
    public NBTTagCompound getUpdateTag() {
        NBTTagCompound c = super.getUpdateTag();
        c.setInteger("AlarmColor", this.color & 0xFFFFFF);
        c.setBoolean("AlarmPowered", this.powered);
        return c;
    }

    @Override
    public void onDataPacket(net.minecraft.network.NetworkManager net,
                             net.minecraft.network.play.server.SPacketUpdateTileEntity pkt) {
        super.onDataPacket(net, pkt);
        NBTTagCompound c = pkt.getNbtCompound();
        if (c.hasKey("AlarmColor")) {
            this.color = c.getInteger("AlarmColor") & 0xFFFFFF;
        }
        this.powered = c.getBoolean("AlarmPowered");
    }
}
