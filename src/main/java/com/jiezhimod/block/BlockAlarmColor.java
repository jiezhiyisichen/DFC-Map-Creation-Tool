package com.jiezhimod.block;

import com.jiezhimod.JiezhiMod;
import com.jiezhimod.proxy.CommonProxy;
import net.minecraft.block.material.MapColor;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.world.World;

import javax.annotation.Nullable;

/**
 * 警报灯颜色控制器（v5.8.1）：右键打开界面设 RGB，红石通电把绑定的灯刷成这个颜色。
 *
 * <p>断电不"染回原色"，而是**弹掉自己那一层** —— 下面若还压着另一台控制器
 * （比如 C1 黄还在通电），灯就自动退回黄色。这就是玩家要的叠加语义。</p>
 *
 * <p>绑定同样用 {@link com.jiezhimod.item.ItemAlarmConnector}。
 * 一个控制器可以管多盏灯，一盏灯也能被多台控制器管（靠层栈排序）。</p>
 */
public class BlockAlarmColor extends BlockAlarmControl {

    public BlockAlarmColor() {
        super("alarm_color", MapColor.YELLOW);
    }

    @Nullable
    @Override
    public TileEntity createNewTileEntity(World world, int meta) {
        return new TileAlarmColor();
    }

    /**
     * ★ 两个入口都显式覆写（不依赖父类的委托）：1.12.2 调的是这个方法，
     * 父类虽然也做了委托，但自测哨兵盯的是"子类有没有自己写"——
     * 显式写一遍，将来父类改动也不会把方块实体换成别的类。
     */
    @Nullable
    @Override
    public TileEntity createTileEntity(World world, IBlockState state) {
        return new TileAlarmColor();
    }

    @Override
    protected boolean onUse(World world, BlockPos pos, IBlockState state, EntityPlayer player,
                            EnumHand hand, EnumFacing facing, float hitX, float hitY, float hitZ) {
        if (world.isRemote) {
            return true;
        }
        player.openGui(JiezhiMod.instance, CommonProxy.GUI_ALARM_COLOR, world,
                pos.getX(), pos.getY(), pos.getZ());
        return true;
    }

    @Override
    protected void onRemoved(World world, TileAlarmControl control) {
        if (!(control instanceof TileAlarmColor)) {
            return;
        }
        TileAlarmColor ctrl = (TileAlarmColor) control;
        // 弹掉自己压在每盏灯上的那层颜色（不碰别台控制器的层）
        for (BlockPos p : ctrl.members()) {
            TileEntity te = world.getTileEntity(p);
            if (te instanceof TileAlarmLight) {
                ((TileAlarmLight) te).popColorLayer(ctrl.getPos());
            }
        }
    }

    @Override
    public void addInformation(net.minecraft.item.ItemStack stack, @Nullable World worldIn,
                               java.util.List<String> tooltip, net.minecraft.client.util.ITooltipFlag flag) {
        tooltip.add(TextFormatting.GRAY
                + net.minecraft.client.resources.I18n.format("tooltip.jiezhimod.alarm_color.0"));
        tooltip.add(TextFormatting.AQUA
                + net.minecraft.client.resources.I18n.format("tooltip.jiezhimod.alarm_color.1"));
        tooltip.add(TextFormatting.AQUA
                + net.minecraft.client.resources.I18n.format("tooltip.jiezhimod.alarm_color.2"));
        tooltip.add(TextFormatting.DARK_GRAY
                + net.minecraft.client.resources.I18n.format("tooltip.jiezhimod.alarm_color.3"));
        tooltip.add(TextFormatting.DARK_GRAY
                + net.minecraft.client.resources.I18n.format("tooltip.jiezhimod.alarm_color.4"));
    }
}
