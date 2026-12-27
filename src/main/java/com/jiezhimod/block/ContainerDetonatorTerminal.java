package com.jiezhimod.block;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 引爆终端的容器（没有物品槽）。
 *
 * <p>1.12.2 的 GUI 必须由一个服务端容器"托底"，否则 {@code openGui} 直接失败；
 * 这里只做距离校验并把方块实体带出去，槽位为空。</p>
 */
public class ContainerDetonatorTerminal extends Container {

    private final TileDetonatorTerminal tile;
    private final BlockPos pos;

    public ContainerDetonatorTerminal(net.minecraft.entity.player.InventoryPlayer inv,
                                      TileDetonatorTerminal tile) {
        this.tile = tile;
        this.pos = tile == null ? BlockPos.ORIGIN : tile.getPos();
    }

    public TileDetonatorTerminal tile() {
        return this.tile;
    }

    @Override
    public boolean canInteractWith(EntityPlayer player) {
        if (this.tile == null || this.tile.getWorld() == null) {
            return false;
        }
        World w = this.tile.getWorld();
        return w.getTileEntity(this.pos) == this.tile
                && player.getDistanceSq(this.pos.getX() + 0.5D, this.pos.getY() + 0.5D,
                this.pos.getZ() + 0.5D) <= 64.0D;
    }
}
