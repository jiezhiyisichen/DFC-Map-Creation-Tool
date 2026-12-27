package com.jiezhimod.block;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.util.ITooltipFlag;
import net.minecraft.world.World;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import javax.annotation.Nullable;
import java.util.List;

/**
 * 吊挂式**引爆显示器**（v5.9.0）。
 *
 * <p>与核心屏 / 部件屏 / 曲线屏是同一台硬件、同一套 4×3 吊装外壳，
 * 唯一区别是主界面画 {@link com.jiezhimod.dfc.ScreenLayout#PAGE_DETON}：
 * 大字倒计时 + 危险斜纹 + 引信条。这块屏只回答一个问题 ——
 * "还差几秒爆"，所以它不放温度 / 稳定度那些读数。</p>
 *
 * <p>【为什么复用外壳而不是另做一套】吊装结构、倾斜、多方块拆装、远端同步、
 * 画面转场这些东西已经在一处写全了；再复制一份只会让"两块屏行为不一致"
 * 变成新的 bug 来源。差异只保留在**画哪一页**与**默认怎么绑定**。</p>
 */
public class BlockDfcDetonator extends BlockDfcScreen {

    public BlockDfcDetonator() {
        super("detonator_display", "detonator_display");
    }

    /** 破坏 / 放不下时掉的是它自己，不是核心屏 */
    @Override
    protected Item displayItem() {
        return ModBlocks.ITEM_DETONATOR_DISPLAY;
    }

    @SideOnly(Side.CLIENT)
    @Override
    public void addInformation(ItemStack stack, @Nullable World world, List<String> tooltip,
                               ITooltipFlag flag) {
        tooltip.add(TextFormatting.GRAY + I18n.format("tooltip.jiezhimod.detonator_display.0",
                com.jiezhimod.dfc.ScreenStructure.PARTS));
        tooltip.add(TextFormatting.GRAY + I18n.format("tooltip.jiezhimod.detonator_display.1"));
        tooltip.add(TextFormatting.RED + I18n.format("tooltip.jiezhimod.detonator_display.2"));
        tooltip.add(TextFormatting.AQUA + I18n.format("tooltip.jiezhimod.detonator_display.3"));
    }
}
