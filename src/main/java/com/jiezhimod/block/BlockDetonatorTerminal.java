package com.jiezhimod.block;

import com.jiezhimod.terminal.TerminalStructure;
import net.minecraft.block.BlockContainer;
import net.minecraft.block.material.Material;
import net.minecraft.block.properties.PropertyEnum;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.util.ITooltipFlag;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumBlockRenderType;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.world.World;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Random;

/**
 * 引爆终端 —— 2×2×1 的台机式液晶终端（v5.9.0）。
 *
 * <p>外形按"桌面显示器"来做：2 宽 × 2 高 × 1 厚，屏幕 1.5×1.5 居前，后面那一截是支架。
 * 蹲下右键开关机（关机后屏幕全黑、界面也打不开），
 * 普通右键打开界面：倒计时 / 充能 / 密码盘 / 起爆按钮。</p>
 *
 * <p>【为什么门是蹲下】这台设备有两个常用动作 —— 开关机、开界面。
 * 开关机是低频且"有后果"的（关着就不能起爆），用蹲下把它和开界面分开，
 * 和显示器 / 灯圈 / 中继器的既有手感一致。</p>
 */
public class BlockDetonatorTerminal extends BlockContainer {

    public static final PropertyEnum<EnumFacing> FACING = PropertyEnum.create("facing",
            EnumFacing.class, EnumFacing.NORTH, EnumFacing.SOUTH, EnumFacing.WEST, EnumFacing.EAST);

    /** 递归保护：整体拆除时每一格都会再进 breakBlock */
    static boolean removing = false;

    public BlockDetonatorTerminal() {
        super(Material.IRON);
        this.setRegistryName("jiezhimod", "detonator_terminal");
        this.setUnlocalizedName("detonator_terminal");
        this.setHardness(2.5F);
        this.setResistance(15.0F);
        this.setSoundType(net.minecraft.block.SoundType.METAL);
        this.setHarvestLevel("pickaxe", 0);
        this.setCreativeTab(ModBlocks.TAB_SCREEN);
        this.setLightLevel(0.25F);
        this.setDefaultState(this.blockState.getBaseState().withProperty(FACING, EnumFacing.NORTH));
    }

    // ==================== 状态 ====================

    @Override
    protected BlockStateContainer createBlockState() {
        return new BlockStateContainer(this, FACING);
    }

    @Override
    public int getMetaFromState(IBlockState state) {
        return state.getValue(FACING).getHorizontalIndex();
    }

    @Override
    public IBlockState getStateFromMeta(int meta) {
        return this.getDefaultState().withProperty(FACING, EnumFacing.getHorizontal(meta & 3));
    }

    @Override
    public IBlockState getStateForPlacement(World world, BlockPos pos, EnumFacing facing,
                                            float hitX, float hitY, float hitZ, int meta,
                                            EntityLivingBase placer, EnumHand hand) {
        // 正面朝向玩家站的位置（与 4×3 显示器同一口径，不再看玩家视线）
        EnumFacing f = TerminalStructure.facingTowardPlayer(pos, placer.posX, placer.posZ,
                placer.getHorizontalFacing().getOpposite());
        if (f.getAxis() == EnumFacing.Axis.Y) {
            f = EnumFacing.NORTH;
        }
        return this.getDefaultState().withProperty(FACING, f);
    }

    // ==================== 放置 / 拆除 ====================

    @Override
    public void onBlockPlacedBy(World world, BlockPos pos, IBlockState state,
                                EntityLivingBase placer, ItemStack stack) {
        if (world.isRemote) {
            return;
        }
        EnumFacing f = state.getValue(FACING);
        for (int part = 1; part < TerminalStructure.PARTS; part++) {
            BlockPos bp = TerminalStructure.partPos(pos, part, f);
            if (bp == null || !world.getBlockState(bp).getBlock().isReplaceable(world, bp)) {
                cancelPlacement(world, pos, placer);
                return;
            }
        }
        IBlockState partState = ModBlocks.DETONATOR_TERMINAL_PANEL.getDefaultState();
        for (int part = 1; part < TerminalStructure.PARTS; part++) {
            BlockPos bp = TerminalStructure.partPos(pos, part, f);
            world.setBlockState(bp, partState, 3);
        }
        TileEntity te = world.getTileEntity(pos);
        if (te instanceof TileDetonatorTerminal) {
            ((TileDetonatorTerminal) te).setPowered(true);
        }
        if (placer instanceof EntityPlayer) {
            ((EntityPlayer) placer).sendStatusMessage(new TextComponentString(
                    TextFormatting.AQUA + "[JDFTS] " + TextFormatting.RESET
                            + "引爆终端已就位。蹲下右键开关机，右键开界面；"
                            + "用激光链接器把引爆器接进来。"), false);
        }
    }

    private void cancelPlacement(World world, BlockPos pos, EntityLivingBase placer) {
        world.setBlockToAir(pos);
        if (placer instanceof EntityPlayer) {
            EntityPlayer p = (EntityPlayer) placer;
            ItemStack give = new ItemStack(ModBlocks.ITEM_DETONATOR_TERMINAL);
            if (!p.inventory.addItemStackToInventory(give)) {
                p.dropItem(give, false);
            }
            p.sendStatusMessage(new TextComponentString(
                    TextFormatting.RED + "[JDFTS] 空间不足：引爆终端需要 2×2 的空位。"), false);
        }
    }

    @Override
    public void breakBlock(World world, BlockPos pos, IBlockState state) {
        super.breakBlock(world, pos, state);
        if (world.isRemote || removing) {
            return;
        }
        removing = true;
        try {
            removeStructure(world, pos, state.getValue(FACING), pos);
        } finally {
            removing = false;
        }
    }

    @Override
    public Item getItemDropped(IBlockState state, Random rand, int fortune) {
        return ModBlocks.ITEM_DETONATOR_TERMINAL;
    }

    @Override
    public int quantityDropped(Random random) {
        return 1;
    }

    // ==================== 交互 ====================

    @Override
    public boolean onBlockActivated(World world, BlockPos pos, IBlockState state, EntityPlayer player,
                                    EnumHand hand, EnumFacing facing, float hitX, float hitY, float hitZ) {
        TileEntity te = world.getTileEntity(pos);
        if (!(te instanceof TileDetonatorTerminal)) {
            return false;
        }
        TileDetonatorTerminal term = (TileDetonatorTerminal) te;
        if (world.isRemote) {
            return true;
        }
        if (player.isSneaking()) {
            boolean on = term.togglePowered();
            player.sendStatusMessage(new TextComponentString(
                    TextFormatting.AQUA + "[JDFTS] " + TextFormatting.RESET
                            + (on ? TextFormatting.GREEN + "终端已开机"
                            : TextFormatting.GRAY + "终端已关机（屏幕熄灭，界面不可用）")), true);
            return true;
        }
        if (!term.isPowered()) {
            player.sendStatusMessage(new TextComponentString(
                    TextFormatting.AQUA + "[JDFTS] " + TextFormatting.RESET
                            + TextFormatting.YELLOW + "终端未开机：蹲下右键开机。"), true);
            return true;
        }
        player.openGui(com.jiezhimod.JiezhiMod.instance,
                com.jiezhimod.proxy.CommonProxy.GUI_DETONATOR_TERMINAL,
                world, pos.getX(), pos.getY(), pos.getZ());
        return true;
    }

    // ==================== 方块实体 ====================

    @Override
    public boolean hasTileEntity(IBlockState state) {
        return true;
    }

    /** ★ 1.12.2 实际调的是这个（见 docs/踩坑记录 #17） */
    @Override
    public TileEntity createTileEntity(World world, IBlockState state) {
        return new TileDetonatorTerminal();
    }

    @Override
    public TileEntity createNewTileEntity(World worldIn, int meta) {
        return new TileDetonatorTerminal();
    }

    // ==================== 渲染 ====================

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

    @Override
    public void onBlockAdded(World world, BlockPos pos, IBlockState state) {
        super.onBlockAdded(world, pos, state);
        world.notifyBlockUpdate(pos, state, state, 3);
    }

    // ==================== 多方块辅助 ====================

    static boolean isPart(net.minecraft.block.Block b) {
        return b instanceof BlockDetonatorTerminal || b instanceof BlockTerminalPanel;
    }

    /** 从任意一格找到控制器 */
    @Nullable
    public static BlockPos findController(World world, BlockPos pos) {
        if (world.getBlockState(pos).getBlock() instanceof BlockDetonatorTerminal) {
            return pos;
        }
        for (int dy = -1; dy <= 1; dy++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dx = -2; dx <= 2; dx++) {
                    BlockPos p = pos.add(dx, dy, dz);
                    IBlockState s = world.getBlockState(p);
                    if (!(s.getBlock() instanceof BlockDetonatorTerminal)) {
                        continue;
                    }
                    if (TerminalStructure.covers(p, s.getValue(FACING), pos)) {
                        return p;
                    }
                }
            }
        }
        return null;
    }

    /** 拆掉整个 4 格结构（except 那一格交给 MC 自己处理） */
    public static void removeStructure(World world, BlockPos origin, EnumFacing facing, BlockPos except) {
        for (int part = 0; part < TerminalStructure.PARTS; part++) {
            BlockPos p = TerminalStructure.partPos(origin, part, facing);
            if (p == null || p.equals(except)) {
                continue;
            }
            if (isPart(world.getBlockState(p).getBlock())) {
                world.setBlockToAir(p);
            }
        }
    }

    // ==================== 提示 ====================

    @SideOnly(Side.CLIENT)
    @Override
    public void addInformation(ItemStack stack, @Nullable World world, List<String> tooltip,
                               ITooltipFlag flag) {
        tooltip.add(TextFormatting.GRAY + I18n.format("tooltip.jiezhimod.detonator_terminal.0"));
        tooltip.add(TextFormatting.GRAY + I18n.format("tooltip.jiezhimod.detonator_terminal.1"));
        tooltip.add(TextFormatting.RED + I18n.format("tooltip.jiezhimod.detonator_terminal.2"));
        tooltip.add(TextFormatting.AQUA + I18n.format("tooltip.jiezhimod.detonator_terminal.3"));
    }
}
