package com.jiezhimod.item;

import com.jiezhimod.block.BlockAlarmLight;
import com.jiezhimod.block.TileAlarmControl;
import com.jiezhimod.block.TileAlarmLight;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.util.ITooltipFlag;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ActionResult;
import net.minecraft.util.EnumActionResult;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.world.World;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * 警示灯链接器（v4.5，v5.8.1 改造，v5.8.3 支持多盏）。
 *
 * <h3>A. 接控制器（开关控制器 / 颜色控制器）</h3>
 * <ol>
 *   <li><b>蹲下右键</b>警示灯，一盏一盏挑 —— <b>可以连挑好几盏</b>，重复挑同一盏会提醒；</li>
 *   <li><b>蹲下右键</b>控制器方块 → 把记录里的<b>全部</b>灯一次加进那台控制器。</li>
 * </ol>
 *
 * <h3>B. 接显示屏（报警联动）</h3>
 * <ol>
 *   <li><b>蹲下右键</b>任意一块 DFC 显示屏 → 记下它当<b>数据源</b>；</li>
 *   <li><b>蹲下右键</b>一盏或多盏警示灯 → 这些灯从此跟着那块屏的报警等级走。</li>
 * </ol>
 *
 * <h3>v5.8.3 修掉的 bug：一次只能记一盏</h3>
 * 5.8.1 把"记录被提前 return 吃掉"修好之后，记录仍然只有一个坐标槽 ——
 * 挑第二盏就把第一盏覆盖掉了，玩家看到的还是"只能加一个"。
 * 现在记录换成<b>坐标列表</b>（上限 {@link #LINK_MAX} 盏），
 * 挑到重复的会<b>明确提示"已经记过了"</b>，不静默覆盖、也不重复入表。
 * 绑定成功后列表<b>故意保留</b>：同一批灯常常要连着绑开关控制器和颜色控制器。
 *
 * <h3>C. 清空</h3>
 * <b>蹲下右键空气</b> → 灯列表（和数据源）一起清掉。
 *
 * <p>【不蹲下必须 PASS】{@code onItemUse} 返回 SUCCESS 会让
 * {@code Block.onBlockActivated} 整个不执行 —— 拿着链接器就再也打不开控制器界面了。
 * 这是四支链接器都踩过的坑（docs/踩坑记录 #16）。</p>
 */
public class ItemAlarmConnector extends Item {

    /** 一次最多攒多少盏灯（和控制器成员上限对齐，避免"记了却绑不进"） */
    public static final int LINK_MAX = TileAlarmControl.MAX_MEMBERS;

    /** 记录结果 */
    public static final int REC_ADDED = 0;
    public static final int REC_DUP = 1;
    public static final int REC_FULL = 2;

    private static final String K_LIST = "AlarmLights";
    // 旧存档（≤5.8.2）的单条记录字段，读的时候迁移
    private static final String K_X = "AlarmX";
    private static final String K_Y = "AlarmY";
    private static final String K_Z = "AlarmZ";
    private static final String K_HAS = "AlarmHas";
    /** 数据源（显示屏）坐标：与上面那组**分开存**，两种接法可以先后操作，不互相覆盖 */
    private static final String K_SX = "AlarmSrcX";
    private static final String K_SY = "AlarmSrcY";
    private static final String K_SZ = "AlarmSrcZ";
    private static final String K_SHAS = "AlarmSrcHas";

    public ItemAlarmConnector() {
        this.setRegistryName("jiezhimod", "alarm_connector");
        this.setUnlocalizedName("alarm_connector");
        this.setMaxStackSize(1);
    }

    @Override
    public EnumActionResult onItemUse(EntityPlayer player, World world, BlockPos pos, EnumHand hand,
                                      EnumFacing facing, float hitX, float hitY, float hitZ) {
        if (!player.isSneaking()) {
            return EnumActionResult.PASS;
        }
        if (world.isRemote) {
            return EnumActionResult.SUCCESS;
        }
        ItemStack stack = player.getHeldItem(hand);
        IBlockState state = world.getBlockState(pos);
        TileEntity anyTe = world.getTileEntity(pos);

        // A. 蹲下右键控制器 = 把记录里的全部灯加进成员表
        if (anyTe instanceof TileAlarmControl) {
            TileAlarmControl ctrl = (TileAlarmControl) anyTe;
            List<BlockPos> lamps = readRecords(stack);
            if (lamps.isEmpty()) {
                player.sendStatusMessage(new TextComponentString(
                        TextFormatting.AQUA + "[jiezhimod] " + TextFormatting.RESET
                                + TextFormatting.YELLOW + "链接器里还没有记录警示灯。先蹲下右键警示灯。"), false);
                return EnumActionResult.SUCCESS;
            }
            int added = 0;
            int dup = 0;
            int full = 0;
            for (BlockPos lamp : lamps) {
                if (ctrl.hasMember(lamp)) {
                    dup++;
                } else if (ctrl.addMember(lamp)) {
                    added++;
                } else {
                    full++;
                }
            }
            if (added > 0) {
                ctrl.syncToClient();
            }
            StringBuilder msg = new StringBuilder();
            msg.append(TextFormatting.AQUA).append("[jiezhimod] ").append(TextFormatting.RESET);
            if (added > 0) {
                msg.append(TextFormatting.GREEN).append("已绑定 ").append(added).append(" 盏警示灯");
            } else if (dup == lamps.size()) {
                msg.append(TextFormatting.YELLOW).append("这些灯早就在这台控制器里了");
            } else {
                msg.append(TextFormatting.YELLOW).append("没有新的灯加进去");
            }
            msg.append(TextFormatting.GRAY).append("  (本控制器共 ")
                    .append(ctrl.memberCount()).append(" / ").append(TileAlarmControl.MAX_MEMBERS).append(" 盏)");
            if (dup > 0) {
                msg.append(TextFormatting.GRAY).append("，其中 ").append(dup).append(" 盏原就在表中");
            }
            if (full > 0) {
                msg.append(TextFormatting.RED).append("，").append(full).append(" 盏因已绑满没加进去");
            }
            player.sendStatusMessage(new TextComponentString(msg.toString()), false);
            // ★ 记录**故意保留**：同一批灯往往要同时绑到开关控制器和颜色控制器，
            //   绑完就清会逼玩家每次都重新选灯 —— 那正是"怎么加都只有一个"的观感来源。
            return EnumActionResult.SUCCESS;
        }

        // B. 蹲下右键**显示屏** = 记录报警数据源
        //    ★ 显示器是 4×3 多方块，**只有控制器那一格有方块实体**。
        //    以前只认"点到的这一格有 TileDfcScreen"，于是戳到其余 11 格就报
        //    "这不是警示灯 / 控制器 / 显示屏"，联动根本绑不上（5.8.4 前的实机问题）。
        BlockPos screenPos = resolveScreen(world, pos, anyTe);
        if (screenPos != null) {
            writeSource(stack, screenPos);
            player.sendStatusMessage(new TextComponentString(
                    TextFormatting.AQUA + "[jiezhimod] " + TextFormatting.RESET
                            + TextFormatting.GREEN + "已记录报警数据源 " + screenPos.getX() + " "
                            + screenPos.getY() + " " + screenPos.getZ() + TextFormatting.GRAY
                            + "  (蹲下右键警示灯完成联动)"), false);
            return EnumActionResult.SUCCESS;
        }

        // C. 蹲下右键警示灯：记进列表（可连挑多盏）+ 有数据源就顺带联动
        if (state.getBlock() instanceof BlockAlarmLight && anyTe instanceof TileAlarmLight) {
            TileAlarmLight light = (TileAlarmLight) anyTe;
            // C1. 手上记着数据源 → 顺手把灯接上去（**不影响下面的记录**）
            BlockPos src = readSource(stack);
            if (src != null) {
                light.bindSource(src);
                int lv = Math.max(0, light.alertLevel());
                player.sendStatusMessage(new TextComponentString(
                        TextFormatting.AQUA + "[jiezhimod] " + TextFormatting.RESET
                                + TextFormatting.GREEN + "警示灯已联动到显示屏 "
                                + src.getX() + " " + src.getY() + " " + src.getZ()
                                + TextFormatting.GRAY + "  当前状态："
                                + TextFormatting.RESET + levelName(lv)), false);
            }
            // C2. 无论如何都记进列表 —— 旧版在这里 return，后面的灯永远记不上
            int rc = addRecord(stack, pos);
            int total = readRecords(stack).size();
            if (rc == REC_DUP) {
                player.sendStatusMessage(new TextComponentString(
                        TextFormatting.AQUA + "[jiezhimod] " + TextFormatting.RESET
                                + TextFormatting.YELLOW + "这盏警示灯已经记过了 (共 " + total + " 盏)"
                                + TextFormatting.GRAY + "  蹲下右键空气可清空"), false);
            } else if (rc == REC_FULL) {
                player.sendStatusMessage(new TextComponentString(
                        TextFormatting.AQUA + "[jiezhimod] " + TextFormatting.RESET
                                + TextFormatting.RED + "记录已满 " + LINK_MAX + " 盏，先蹲下右键空气清空"), false);
            } else {
                player.sendStatusMessage(new TextComponentString(
                        TextFormatting.AQUA + "[jiezhimod] " + TextFormatting.RESET
                                + TextFormatting.GREEN + "已记录警示灯 " + pos.getX() + " " + pos.getY()
                                + " " + pos.getZ() + TextFormatting.GRAY
                                + "  (共 " + total + " 盏；蹲下右键控制器一次全部绑定)"), false);
            }
            return EnumActionResult.SUCCESS;
        }

        // D. 点到别的方块：明说，别让玩家以为没反应
        player.sendStatusMessage(new TextComponentString(
                TextFormatting.AQUA + "[jiezhimod] " + TextFormatting.RESET
                        + TextFormatting.YELLOW + "这不是警示灯 / 控制器 / 显示屏"), true);
        return EnumActionResult.SUCCESS;
    }

    /**
     * 把"点到的这一格"换算成**显示器控制器**的坐标。
     *
     * <p>显示器占 4×3 格，方块实体只挂在控制器那一格；玩家却习惯戳屏幕中间随便一块。
     * 戳到非控制器格时以前会一律回"这不是…"，联动永远绑不上。</p>
     *
     * @return 控制器坐标；不是本模组显示器时返回 {@code null}
     */
    @Nullable
    public static BlockPos resolveScreen(World world, BlockPos pos, @Nullable TileEntity anyTe) {
        if (anyTe instanceof com.jiezhimod.block.TileDfcScreen) {
            return pos;
        }
        net.minecraft.block.Block block = world.getBlockState(pos).getBlock();
        if (!com.jiezhimod.block.ScreenMultiblock.isPart(block)) {
            return null;
        }
        BlockPos ctrl = com.jiezhimod.block.ScreenMultiblock.findController(world, pos);
        if (ctrl != null && world.getTileEntity(ctrl) instanceof com.jiezhimod.block.TileDfcScreen) {
            return ctrl;
        }
        return null;
    }

    /** 等级 → 可翻译文案（聊天栏里给玩家看"现在到底什么状态"） */    private static net.minecraft.util.text.ITextComponent levelName(int level) {
        return new net.minecraft.util.text.TextComponentTranslation(
                "alert.jiezhimod.level." + Math.max(0, Math.min(3, level)));
    }

    /** 蹲下右键空气 = 清空记录 */
    @Override
    public ActionResult<ItemStack> onItemRightClick(World world, EntityPlayer player, EnumHand hand) {
        ItemStack stack = player.getHeldItem(hand);
        if (!player.isSneaking()) {
            return new ActionResult<ItemStack>(EnumActionResult.PASS, stack);
        }
        if (!world.isRemote) {
            clearRecord(stack);
            player.sendStatusMessage(new TextComponentString(
                    TextFormatting.AQUA + "[jiezhimod] " + TextFormatting.RESET
                            + TextFormatting.YELLOW + "警示灯链接器已清空。"), true);
        }
        return new ActionResult<ItemStack>(EnumActionResult.SUCCESS, stack);
    }

    // ==================== NBT：灯列表 ====================

    /**
     * 记一盏灯进列表。
     *
     * @return {@link #REC_ADDED} 新增 / {@link #REC_DUP} 已在列表里 / {@link #REC_FULL} 列表已满
     */
    private static int addRecord(ItemStack stack, BlockPos pos) {
        List<BlockPos> list = readRecords(stack);
        if (list.contains(pos)) {
            return REC_DUP;
        }
        if (list.size() >= LINK_MAX) {
            return REC_FULL;
        }
        list.add(pos.toImmutable());
        writeRecords(stack, list);
        return REC_ADDED;
    }

    private static void writeRecords(ItemStack stack, List<BlockPos> list) {
        NBTTagCompound tag = stack.getTagCompound();
        if (tag == null) {
            tag = new NBTTagCompound();
            stack.setTagCompound(tag);
        }
        NBTTagList arr = new NBTTagList();
        for (BlockPos p : list) {
            NBTTagCompound e = new NBTTagCompound();
            e.setInteger("X", p.getX());
            e.setInteger("Y", p.getY());
            e.setInteger("Z", p.getZ());
            arr.appendTag(e);
        }
        tag.setTag(K_LIST, arr);
        // 旧单条字段一并清掉，免得下次读又把它迁移回来
        tag.removeTag(K_HAS);
        tag.removeTag(K_X);
        tag.removeTag(K_Y);
        tag.removeTag(K_Z);
    }

    /** 读回记录的全部灯（旧存档的单条记录会自动迁移进来） */
    public static List<BlockPos> readRecords(ItemStack stack) {
        List<BlockPos> out = new ArrayList<BlockPos>();
        NBTTagCompound t = stack == null ? null : stack.getTagCompound();
        if (t == null) {
            return out;
        }
        NBTTagList arr = t.getTagList(K_LIST, 10);
        for (int i = 0; i < arr.tagCount(); i++) {
            NBTTagCompound e = arr.getCompoundTagAt(i);
            BlockPos p = new BlockPos(e.getInteger("X"), e.getInteger("Y"), e.getInteger("Z"));
            if (!out.contains(p)) {
                out.add(p);
            }
        }
        if (out.isEmpty() && t.getBoolean(K_HAS)) {
            // ≤5.8.2 的存档只存一盏，迁移成一条记录
            out.add(new BlockPos(t.getInteger(K_X), t.getInteger(K_Y), t.getInteger(K_Z)));
        }
        return out;
    }

    /** 记录里的第一盏灯（兼容旧调用方；新代码请用 {@link #readRecords}） */
    @Nullable
    public static BlockPos readRecord(ItemStack stack) {
        List<BlockPos> list = readRecords(stack);
        return list.isEmpty() ? null : list.get(0);
    }

    // ==================== NBT：数据源 ====================

    /** 记下报警数据源（一块显示屏） */
    private static void writeSource(ItemStack stack, BlockPos pos) {
        NBTTagCompound tag = stack.getTagCompound();
        if (tag == null) {
            tag = new NBTTagCompound();
            stack.setTagCompound(tag);
        }
        tag.setBoolean(K_SHAS, true);
        tag.setInteger(K_SX, pos.getX());
        tag.setInteger(K_SY, pos.getY());
        tag.setInteger(K_SZ, pos.getZ());
    }

    @Nullable
    public static BlockPos readSource(ItemStack stack) {
        if (stack == null || !stack.hasTagCompound() || !stack.getTagCompound().getBoolean(K_SHAS)) {
            return null;
        }
        NBTTagCompound t = stack.getTagCompound();
        return new BlockPos(t.getInteger(K_SX), t.getInteger(K_SY), t.getInteger(K_SZ));
    }

    public static void clearRecord(ItemStack stack) {
        NBTTagCompound tag = stack == null ? null : stack.getTagCompound();
        if (tag == null) {
            return;
        }
        tag.removeTag(K_LIST);
        tag.removeTag(K_HAS);
        tag.removeTag(K_X);
        tag.removeTag(K_Y);
        tag.removeTag(K_Z);
        tag.removeTag(K_SHAS);
        tag.removeTag(K_SX);
        tag.removeTag(K_SY);
        tag.removeTag(K_SZ);
    }

    // ==================== 提示 ====================

    @SideOnly(Side.CLIENT)
    @Override
    public void addInformation(ItemStack stack, @Nullable World world, List<String> tooltip,
                               ITooltipFlag flag) {
        tooltip.add(TextFormatting.GRAY + I18n.format("tooltip.jiezhimod.alarm_connector.0"));
        tooltip.add(TextFormatting.AQUA + I18n.format("tooltip.jiezhimod.alarm_connector.1"));
        tooltip.add(TextFormatting.AQUA + I18n.format("tooltip.jiezhimod.alarm_connector.2"));
        tooltip.add(TextFormatting.AQUA + I18n.format("tooltip.jiezhimod.alarm_connector.3"));
        tooltip.add(TextFormatting.DARK_GRAY + I18n.format("tooltip.jiezhimod.alarm_connector.4"));
        tooltip.add(TextFormatting.DARK_GRAY + I18n.format("tooltip.jiezhimod.alarm_connector.5"));
        int n = readRecords(stack).size();
        if (n > 0) {
            tooltip.add(TextFormatting.GREEN
                    + I18n.format("tooltip.jiezhimod.alarm_connector.6", n, LINK_MAX));
        }
    }
}
