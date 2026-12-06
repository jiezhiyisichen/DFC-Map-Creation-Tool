package com.jiezhimod.block;

import net.minecraft.block.material.MapColor;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.world.World;

import javax.annotation.Nullable;

/**
 * 警报灯开关控制器（v5.8.1，v5.8.5 加转速）：一格工业风格的控制器。
 *
 * <p>它管两件事：通电打开所有绑定的警示灯、断电关掉；以及<b>通电时用哪一档转速</b>转。
 * 右键开界面选转速（0 / 10 / 30 / 60 / 90 / 120 rpm），顶部同时显示通电状态与已绑定数量。</p>
 *
 * <p>绑定用 {@link com.jiezhimod.item.ItemAlarmConnector}：
 * 蹲下右键一盏警示灯记录，再蹲下右键本方块加入成员表。</p>
 */
public class BlockAlarmSwitch extends BlockAlarmControl {

    public BlockAlarmSwitch() {
        super("alarm_switch", MapColor.RED);
    }

    @Nullable
    @Override
    public TileEntity createNewTileEntity(World world, int meta) {
        return new TileAlarmSwitch();
    }

    /**
     * ★ 两个入口都显式覆写（不依赖父类的委托）：1.12.2 调的是这个方法，
     * 父类虽然也做了委托，但自测哨兵盯的是"子类有没有自己写"——
     * 显式写一遍，将来父类改动也不会把方块实体换成别的类。
     */
    @Nullable
    @Override
    public TileEntity createTileEntity(World world, IBlockState state) {
        return new TileAlarmSwitch();
    }

    @Override
    protected boolean onUse(World world, BlockPos pos, IBlockState state, EntityPlayer player,
                            EnumHand hand, EnumFacing facing, float hitX, float hitY, float hitZ) {
        if (world.isRemote) {
            return true;
        }
        TileEntity te = world.getTileEntity(pos);
        if (!(te instanceof TileAlarmSwitch)) {
            return false;
        }
        // v5.8.5：右键开界面调转速（顺带显示通电状态与已绑定数量）。
        // 以前只回一条聊天栏提示 —— 那时它确实只有"通没通电"一个信息；
        // 现在多了转速可调，就值得一个界面了。
        player.openGui(com.jiezhimod.JiezhiMod.instance, com.jiezhimod.proxy.CommonProxy.GUI_ALARM_SWITCH,
                world, pos.getX(), pos.getY(), pos.getZ());
        return true;
    }

    @Override
    protected void onRemoved(World world, TileAlarmControl control) {
        // 控制器没了，它开的灯不能一直亮着转下去
        for (BlockPos p : control.members()) {
            TileEntity te = world.getTileEntity(p);
            if (te instanceof TileAlarmLight) {
                ((TileAlarmLight) te).applySwitch(false);
            }
        }
    }

    @Override
    public void addInformation(net.minecraft.item.ItemStack stack, @Nullable World worldIn,
                               java.util.List<String> tooltip, net.minecraft.client.util.ITooltipFlag flag) {
        tooltip.add(TextFormatting.GRAY
                + net.minecraft.client.resources.I18n.format("tooltip.jiezhimod.alarm_switch.0"));
        tooltip.add(TextFormatting.AQUA
                + net.minecraft.client.resources.I18n.format("tooltip.jiezhimod.alarm_switch.1"));
        tooltip.add(TextFormatting.AQUA
                + net.minecraft.client.resources.I18n.format("tooltip.jiezhimod.alarm_switch.2"));
        tooltip.add(TextFormatting.DARK_GRAY
                + net.minecraft.client.resources.I18n.format("tooltip.jiezhimod.alarm_switch.3"));
    }
}
