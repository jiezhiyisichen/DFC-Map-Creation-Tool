package com.jiezhimod.block;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.item.Item;
import net.minecraft.util.EnumBlockRenderType;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.Random;

/**
 * 引爆终端的占位块（2×2 结构里除控制器之外的 3 格）。
 *
 * <p>和显示器的占位块一样：**不注册 ItemBlock**，玩家拿不到；拆任意一格都交给
 * 控制器去把整个结构收掉并掉 1 个终端本体。外观完全由 TESR 画，
 * 方块本身不参与渲染。</p>
 */
public class BlockTerminalPanel extends Block {

    public BlockTerminalPanel() {
        super(Material.IRON);
        this.setRegistryName("jiezhimod", "detonator_terminal_panel");
        this.setUnlocalizedName("detonator_terminal_panel");
        this.setHardness(2.0F);
        this.setResistance(12.0F);
        this.setSoundType(net.minecraft.block.SoundType.METAL);
        this.setHarvestLevel("pickaxe", 0);
    }

    @Override
    public EnumBlockRenderType getRenderType(IBlockState state) {
        return EnumBlockRenderType.INVISIBLE;
    }

    @Override
    public boolean isOpaqueCube(IBlockState state) {
        return false;
    }

    @Override
    public boolean isFullCube(IBlockState state) {
        return false;
    }

    /**
     * 点占位块与点控制器是同一件事。
     *
     * <p>2×2 的设备里只有一格有方块实体，玩家可不知道是哪一格 ——
     * 点到旁边三格没反应，观感就是"这机器一半是坏的"。这里直接换算到控制器再转发。</p>
     */
    @Override
    public boolean onBlockActivated(World world, BlockPos pos, IBlockState state,
                                    net.minecraft.entity.player.EntityPlayer player,
                                    net.minecraft.util.EnumHand hand,
                                    net.minecraft.util.EnumFacing facing,
                                    float hitX, float hitY, float hitZ) {
        BlockPos ctrl = BlockDetonatorTerminal.findController(world, pos);
        if (ctrl == null) {
            return false;
        }
        return world.getBlockState(ctrl).getBlock().onBlockActivated(world, ctrl,
                world.getBlockState(ctrl), player, hand, facing, hitX, hitY, hitZ);
    }

    @Override
    public void breakBlock(World world, BlockPos pos, IBlockState state) {
        super.breakBlock(world, pos, state);
        if (world.isRemote || BlockDetonatorTerminal.removing) {
            return;
        }
        BlockDetonatorTerminal.removing = true;
        try {
            BlockPos ctrl = BlockDetonatorTerminal.findController(world, pos);
            if (ctrl != null) {
                IBlockState cs = world.getBlockState(ctrl);
                BlockDetonatorTerminal.removeStructure(world, ctrl,
                        cs.getValue(BlockDetonatorTerminal.FACING), pos);
            }
        } finally {
            BlockDetonatorTerminal.removing = false;
        }
    }

    /** 占位块不掉东西（整台设备由控制器掉） */
    @Override
    public Item getItemDropped(IBlockState state, Random rand, int fortune) {
        return null;
    }

    @Override
    public int quantityDropped(Random random) {
        return 0;
    }
}
