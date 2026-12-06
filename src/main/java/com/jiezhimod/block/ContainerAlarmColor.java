package com.jiezhimod.block;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;

/**
 * 警报灯颜色控制器的容器（v5.8.1）—— 没有槽位，纯粹是"打开一个界面"的载体。
 *
 * <p>{@code openGui} 必须给一个 Container，哪怕里面什么都不放。
 * 真正的数据在 {@link TileAlarmColor} 里，界面读写都走它。</p>
 */
public class ContainerAlarmColor extends Container {

    private final TileAlarmColor tile;

    public ContainerAlarmColor(InventoryPlayer inv, TileAlarmColor tile) {
        this.tile = tile;
    }

    public TileAlarmColor tile() {
        return this.tile;
    }

    @Override
    public boolean canInteractWith(EntityPlayer player) {
        return this.tile != null && this.tile.getWorld() != null
                && player.getDistanceSq(this.tile.getPos().getX() + 0.5D,
                this.tile.getPos().getY() + 0.5D, this.tile.getPos().getZ() + 0.5D) <= 64.0D;
    }
}
