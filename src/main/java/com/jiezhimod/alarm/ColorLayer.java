package com.jiezhimod.alarm;

import net.minecraft.util.math.BlockPos;

/**
 * 一层"颜色覆盖"：某台警报灯颜色控制器激活期间压在灯上的颜色。
 *
 * <h3>为什么要有"层"这回事</h3>
 * 玩家要的效果是可叠加的：
 * <pre>
 *   C1（黄）激活            → 灯黄
 *   C1 激活时 C2（橙）也激活 → 灯橙
 *   关掉 C2                 → 灯退回黄（继承 C1）
 * </pre>
 * 这就是一个栈：谁后激活谁在上层，关掉就把自己那一层弹掉，剩下的最上层说了算。
 * 所以层里必须记<b>是哪台控制器</b>压的（{@link #pos}），否则关闭时不知道该弹哪一层。
 *
 * <p>颜色存在层里（而不是每次去问控制器）是有意的：控制器被拆 / 区块没加载时，
 * 灯仍然能画出"上一次生效的颜色"，不会突然变回基础色闪一下。
 * 控制器真的没了以后由 {@code TileAlarmLight} 的轮询顺手把失效层清掉。</p>
 */
public final class ColorLayer {

    /** 压这一层的那台颜色控制器坐标（唯一标识，同一台重复激活只会更新不会叠两层） */
    public final BlockPos pos;
    /** 这一层要求的颜色 0xRRGGBB */
    public int color;

    public ColorLayer(BlockPos pos, int color) {
        this.pos = pos == null ? null : pos.toImmutable();
        this.color = color & 0xFFFFFF;
    }

    public boolean sameOwner(BlockPos other) {
        return this.pos != null && this.pos.equals(other);
    }
}
