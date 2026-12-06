package com.jiezhimod.block;

import net.minecraft.block.state.IBlockState;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.play.server.SPacketUpdateTileEntity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 警报灯控制器的公共底座（v5.8.1）：一份"我管着哪几盏警示灯"的坐标表。
 *
 * <h3>为什么控制端存成员表，而不是让灯反过来找控制器</h3>
 * 灯圈能"按邻接现算一组"，是因为灯圈必须连成一片；警示灯可以东一个西一个，
 * 压根没有"组"这回事 —— 只能老老实实记一份坐标表。
 * 上限 {@link #MAX_MEMBERS} 是防止有人把整张地图的灯都绑到一台控制器上，
 * 那样一次红石上升沿就要改上千个方块实体。
 *
 * <h3>为什么成员表要发给客户端</h3>
 * 界面里要显示"已绑定 N / 64"。客户端那份方块实体是独立的一份，
 * 服务端不主动发，界面永远显示 0 —— 玩家会以为"怎么加都只加了一个"。
 * {@code SPacketUpdateTileEntity} 只在区块加载时随区块数据发一次，
 * 所以每次成员变化都要 {@link #syncToClient()} 自己补一包。
 */
public abstract class TileAlarmControl extends TileEntity {

    /** 一台控制器最多管多少盏灯 */
    public static final int MAX_MEMBERS = 64;

    private final List<BlockPos> members = new ArrayList<BlockPos>();

    /** 只读视图（界面 / 调试用），调用方不该改它 */
    public List<BlockPos> members() {
        return Collections.unmodifiableList(this.members);
    }

    public int memberCount() {
        return this.members.size();
    }

    /**
     * 加一盏灯进成员表。
     *
     * @return {@code false} 表示已经满了（调用方要如实告诉玩家，别静默失败）
     */
    public boolean addMember(BlockPos pos) {
        if (pos == null) {
            return false;
        }
        for (BlockPos p : this.members) {
            if (p.equals(pos)) {
                this.markDirty();
                return true;   // 重复绑定同一盏：当作成功，只是不涨数量
            }
        }
        if (this.members.size() >= MAX_MEMBERS) {
            return false;
        }
        this.members.add(pos.toImmutable());
        this.markDirty();
        return true;
    }

    /** 这盏灯已经在成员表里了吗（链接器要据此区分"新增 / 重复"，别让玩家以为加上了） */
    public boolean hasMember(BlockPos pos) {
        if (pos == null) {
            return false;
        }
        for (BlockPos p : this.members) {
            if (p.equals(pos)) {
                return true;
            }
        }
        return false;
    }

    public boolean removeMember(BlockPos pos) {
        if (this.members.remove(pos)) {
            this.markDirty();
            return true;
        }
        return false;
    }

    public void clearMembers() {
        if (!this.members.isEmpty()) {
            this.members.clear();
            this.markDirty();
        }
    }

    /** 取成员灯（没加载 / 已被换成别的方块时返回 null） */
    protected TileAlarmLight memberLight(BlockPos p) {
        if (this.world == null || this.world.isRemote || p == null || !this.world.isBlockLoaded(p)) {
            return null;
        }
        TileEntity te = this.world.getTileEntity(p);
        return te instanceof TileAlarmLight ? (TileAlarmLight) te : null;
    }

    /**
     * 把"我正被红石激活"写进方块状态（v5.8.6）。
     *
     * <p>外观（贴图 / 发光）是按方块状态选的，方块实体改不动它；
     * 而每刻无条件写一次 {@code setBlockState} 会不停标脏区块，
     * 所以这里只在**真的变了**的时候写。</p>
     *
     * <p>★ 依赖 {@link #shouldRefresh} 的覆写：不覆写的话，状态一变
     * 1.12.2 就会把这个方块实体销毁重建，成员表当场清空。</p>
     */
    protected void setActive(boolean active) {
        if (this.world == null || this.world.isRemote) {
            return;
        }
        IBlockState state = this.world.getBlockState(this.pos);
        if (!(state.getBlock() instanceof BlockAlarmControl)) {
            return;
        }
        if (state.getValue(BlockAlarmControl.ACTIVE).booleanValue() == active) {
            return;
        }
        this.world.setBlockState(this.pos,
                state.withProperty(BlockAlarmControl.ACTIVE, Boolean.valueOf(active)), 3);
    }

    // ==================== 同步 ====================

    /**
     * 把成员表推给附近客户端。
     *
     * <p>★ 必须自己发：{@code notifyBlockUpdate} 只同步方块状态，不带方块实体 NBT；
     * 而 {@code SPacketUpdateTileEntity} 平时只在区块加载时发一次（docs/踩坑记录 #15）。</p>
     */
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

    // ==================== NBT ====================

    @Override
    public void readFromNBT(NBTTagCompound c) {
        super.readFromNBT(c);
        this.members.clear();
        NBTTagList list = c.getTagList("AlarmMembers", 10);
        for (int i = 0; i < list.tagCount(); i++) {
            NBTTagCompound t = list.getCompoundTagAt(i);
            this.members.add(new BlockPos(t.getInteger("X"), t.getInteger("Y"), t.getInteger("Z")));
        }
    }

    @Override
    public NBTTagCompound writeToNBT(NBTTagCompound c) {
        super.writeToNBT(c);
        writeMembers(c);
        return c;
    }

    /** 子类写自己的字段时调它，别各写一份成员表序列化（迟早对不齐） */
    protected void writeMembers(NBTTagCompound c) {
        NBTTagList list = new NBTTagList();
        for (BlockPos p : this.members) {
            NBTTagCompound t = new NBTTagCompound();
            t.setInteger("X", p.getX());
            t.setInteger("Y", p.getY());
            t.setInteger("Z", p.getZ());
            list.appendTag(t);
        }
        c.setTag("AlarmMembers", list);
    }

    @Override
    public NBTTagCompound getUpdateTag() {
        NBTTagCompound c = super.getUpdateTag();
        // 成员表一起发：界面要显示真实数量，不发的话客户端永远是 0
        writeMembers(c);
        return c;
    }

    @Override
    public SPacketUpdateTileEntity getUpdatePacket() {
        return new SPacketUpdateTileEntity(this.pos, 1, this.getUpdateTag());
    }

    @Override
    public void onDataPacket(NetworkManager net, SPacketUpdateTileEntity pkt) {
        // 客户端只更新成员表（用来显示数量），不动服务端权威配置
        this.members.clear();
        NBTTagList list = pkt.getNbtCompound().getTagList("AlarmMembers", 10);
        for (int i = 0; i < list.tagCount(); i++) {
            NBTTagCompound t = list.getCompoundTagAt(i);
            this.members.add(new BlockPos(t.getInteger("X"), t.getInteger("Y"), t.getInteger("Z")));
        }
    }

    /**
     * ★★★ 只有方块被换成别的方块时才丢弃这个方块实体。
     *
     * <p>1.12.2 对**非原版类**的默认实现是 {@code oldState != newState}；
     * 这两台控制器虽然不改方块状态，但只要将来加一个 property 就会踩到
     * "红石一变、成员表清空"的坑（docs/踩坑记录 #28）。现在写好省事。</p>
     */
    @Override
    public boolean shouldRefresh(net.minecraft.world.World world, BlockPos pos,
                                 net.minecraft.block.state.IBlockState oldState,
                                 net.minecraft.block.state.IBlockState newState) {
        return oldState.getBlock() != newState.getBlock();
    }
}
