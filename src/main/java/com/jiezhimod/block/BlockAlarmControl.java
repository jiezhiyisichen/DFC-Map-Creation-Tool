package com.jiezhimod.block;

import net.minecraft.block.BlockContainer;
import net.minecraft.block.properties.PropertyBool;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.SoundType;
import net.minecraft.block.material.MapColor;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumBlockRenderType;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import javax.annotation.Nullable;

/**
 * 警报灯控制器的公共方块逻辑（v5.8.1）。
 *
 * <p>两台控制器长得像、接法一样、只有"右键之后干什么"不同：
 * 开关控制器只给一条提示，颜色控制器打开 GUI。公共部分都堆在这里，
 * 免得两边各写一份 {@code createTileEntity} —— 那种东西写漏一次就是
 * "方块放下去没有方块实体、零报错"（docs/踩坑记录 #17）。</p>
 */
public abstract class BlockAlarmControl extends BlockContainer {

    /**
     * 是否正被红石激活（v5.8.6）。
     *
     * <p>玩家要的是"一眼看出哪台控制器正在工作"。用方块状态而不是只靠方块实体：
     * 模型 / 贴图是按**方块状态**选的（{@code blockstates/*.json} 的 variant），
     * 光改方块实体的话世界里的外观不会变。</p>
     *
     * <p>★ 改它必须走 {@code setBlockState}，而 1.12.2 对非原版方块实体的默认
     * {@code shouldRefresh} 是 {@code oldState != newState} —— 状态变一位就会**销毁重建**
     * 方块实体，成员表 / 转速 / 颜色全回默认。{@link TileAlarmControl#shouldRefresh}
     * 已经按"方块没换就保留"覆写了，这里才敢用。</p>
     */
    public static final PropertyBool ACTIVE = PropertyBool.create("active");

    protected BlockAlarmControl(String registryName, MapColor mapColor) {
        super(Material.IRON, mapColor);
        // 用 getBlockState()（public）而不是字段：1.12.2 里那个字段是私有的
        this.setDefaultState(this.getBlockState().getBaseState()
                .withProperty(ACTIVE, Boolean.FALSE));
        this.setRegistryName("jiezhimod", registryName);
        this.setUnlocalizedName(registryName);
        this.setHardness(2.5F);
        this.setResistance(15.0F);
        this.setSoundType(SoundType.METAL);
        this.setHarvestLevel("pickaxe", 0);
        this.setCreativeTab(com.jiezhimod.item.ModItems.TAB);
    }

    /**
     * {@link BlockContainer} 默认 INVISIBLE（客户端整体跳过渲染）。
     * 这两块方块用普通 cube 模型，必须显式改回 MODEL，否则是个"能透视的洞"。
     */
    @Override
    public EnumBlockRenderType getRenderType(IBlockState state) {
        return EnumBlockRenderType.MODEL;
    }

    @Override
    protected BlockStateContainer createBlockState() {
        return new BlockStateContainer(this, ACTIVE);
    }

    @Override
    public IBlockState getStateFromMeta(int meta) {
        return this.getDefaultState().withProperty(ACTIVE, Boolean.valueOf((meta & 1) == 1));
    }

    @Override
    public int getMetaFromState(IBlockState state) {
        return state.getValue(ACTIVE).booleanValue() ? 1 : 0;
    }

    /**
     * 激活时自带一点光（8 级，和火把的一半差不多）。
     *
     * <p>贴图变亮只是"看起来亮"，在暗处还是要靠真实光照值 —— 两者一起给，
     * 玩家在昏暗的机房里也能一眼看到哪台控制器在通电。</p>
     */
    @Override
    public int getLightValue(IBlockState state) {
        return state.getValue(ACTIVE).booleanValue() ? 8 : 0;
    }

    @Nullable
    @Override
    public abstract TileEntity createNewTileEntity(World world, int meta);

    /**
     * ★ 两个都覆写：1.12.2 实际调的是 {@code createTileEntity(World, IBlockState)}，
     * 而 {@link BlockContainer} 的默认实现里才会走 {@code createNewTileEntity}。
     * 只写一个在某些继承链下会静默失效（docs/踩坑记录 #17）。
     */
    @Nullable
    @Override
    public TileEntity createTileEntity(World world, IBlockState state) {
        return this.createNewTileEntity(world, 0);
    }

    @Override
    public boolean onBlockActivated(World world, BlockPos pos, IBlockState state, EntityPlayer player,
                                    EnumHand hand, EnumFacing facing, float hitX, float hitY, float hitZ) {
        // 蹲下 + 警示灯链接器 = 绑定动作，把事件让给物品（否则链接器永远绑不上）
        if (player.getHeldItem(hand).getItem() instanceof com.jiezhimod.item.ItemAlarmConnector
                && player.isSneaking()) {
            return false;
        }
        return this.onUse(world, pos, state, player, hand, facing, hitX, hitY, hitZ);
    }

    /** 不蹲下右键时干什么（开界面 / 给提示） */
    protected abstract boolean onUse(World world, BlockPos pos, IBlockState state, EntityPlayer player,
                                     EnumHand hand, EnumFacing facing, float hitX, float hitY, float hitZ);

    /**
     * 控制器被拆：把它管着的灯**恢复原状**。
     *
     * <p>不处理的话，灯会一直按最后一份配置亮着 / 一直顶着一层没人能关掉的颜色。</p>
     */
    @Override
    public void breakBlock(World world, BlockPos pos, IBlockState state) {
        if (!world.isRemote) {
            TileEntity te = world.getTileEntity(pos);
            if (te instanceof TileAlarmControl) {
                this.onRemoved(world, (TileAlarmControl) te);
            }
        }
        super.breakBlock(world, pos, state);
    }

    /** 控制器拆除时对成员做的收尾（子类实现） */
    protected abstract void onRemoved(World world, TileAlarmControl control);
}
