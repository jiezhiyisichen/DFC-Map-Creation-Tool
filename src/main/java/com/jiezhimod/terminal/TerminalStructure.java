package com.jiezhimod.terminal;

import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;

/**
 * 引爆终端（2×2×1）的多方块几何（纯函数）。
 *
 * <p>与 4×3 显示器同一套约定：**part 0 = 左下角**（贴着地面 / 桌面那一行的最左格），
 * 先向右铺 2 列、再向上铺 2 行。控制器永远是 part 0，其余三格是占位块。</p>
 *
 * <p>为什么不复用 {@link com.jiezhimod.dfc.ScreenStructure}：那个是 4×3、而且是
 * **吊装向下**铺（part 0 在左上角）。终端是立在台面上的 2×2，原点方向相反 ——
 * 把两套几何混在一个类里，以后调任何一种摆放都会顺手改坏另一种。</p>
 */
public final class TerminalStructure {

    public static final int COLS = 2;
    public static final int ROWS = 2;
    public static final int PARTS = COLS * ROWS;

    private TerminalStructure() {
    }

    /** 面板的"右"方向（与显示器同一套：facing.rotateY()） */
    public static EnumFacing rightOf(EnumFacing facing) {
        if (facing == null || facing.getAxis() == EnumFacing.Axis.Y) {
            return EnumFacing.EAST;
        }
        return facing.rotateY();
    }

    public static int part(int col, int row) {
        return row * COLS + col;
    }

    public static int colOf(int part) {
        return part % COLS;
    }

    public static int rowOf(int part) {
        return part / COLS;
    }

    /** 世界坐标：右 col 格、上 row 格（part 0 在左下角） */
    public static BlockPos partPos(BlockPos origin, int part, EnumFacing facing) {
        if (origin == null || part < 0 || part >= PARTS) {
            return null;
        }
        EnumFacing right = rightOf(facing);
        return origin.offset(right, colOf(part)).offset(EnumFacing.UP, rowOf(part));
    }

    /** 由任意一格 + 它的 part 编号反推原点（part 0） */
    public static BlockPos originOf(BlockPos pos, int part, EnumFacing facing) {
        if (pos == null || part < 0 || part >= PARTS) {
            return null;
        }
        return pos.offset(rightOf(facing), -colOf(part)).offset(EnumFacing.DOWN, rowOf(part));
    }

    /** 几何覆盖：origin 的 2×2 范围内是否包含 target（不检查方块类型，拆除时要用） */
    public static boolean covers(BlockPos origin, EnumFacing facing, BlockPos target) {
        for (int part = 0; part < PARTS; part++) {
            BlockPos p = partPos(origin, part, facing);
            if (p != null && p.equals(target)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 由玩家所在位置决定终端正面朝向：正面指向玩家那一侧。
     * 2×2 的面板中心随 right(facing) 偏移 0.5 格（part0 在左下角），逐个候选算中心再比点积。
     */
    public static EnumFacing facingTowardPlayer(BlockPos origin, double playerX, double playerZ,
                                                EnumFacing fallback) {
        EnumFacing[] all = {EnumFacing.NORTH, EnumFacing.SOUTH, EnumFacing.WEST, EnumFacing.EAST};
        EnumFacing best = fallback == null ? EnumFacing.NORTH : fallback;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (EnumFacing f : all) {
            EnumFacing right = rightOf(f);
            double cx = origin.getX() + 0.5D + right.getFrontOffsetX() * 0.5D;
            double cz = origin.getZ() + 0.5D + right.getFrontOffsetZ() * 0.5D;
            double dx = playerX - cx;
            double dz = playerZ - cz;
            double len = Math.sqrt(dx * dx + dz * dz);
            if (len < 1e-4D) {
                continue;
            }
            double score = (f.getFrontOffsetX() * dx + f.getFrontOffsetZ() * dz) / len;
            if (score > bestScore) {
                bestScore = score;
                best = f;
            }
        }
        return best;
    }

    /** facing -> 渲染绕 Y 轴的角度（本地 -z 为正面，与显示器一致） */
    public static float yawOf(EnumFacing facing) {
        if (facing == null) {
            return 0.0F;
        }
        switch (facing) {
            case SOUTH:
                return 180.0F;
            case EAST:
                return 270.0F;
            case WEST:
                return 90.0F;
            case NORTH:
            default:
                return 0.0F;
        }
    }
}
