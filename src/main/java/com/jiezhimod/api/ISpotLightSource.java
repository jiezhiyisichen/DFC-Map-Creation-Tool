package com.jiezhimod.api;

import com.jiezhimod.client.render.LightType;
import net.minecraft.util.math.Vec3d;

/**
 * 通用「屏幕空间聚光灯（SSS）」光源接口（v5.8.0 起开放）。
 *
 * <p>任何方块实体（{@code TileEntity}）实现这个接口，就会被 {@code AlarmSpotlights}
 * 在每帧扫描 {@code Chunk#getTileEntityMap()} 时自动收集，变成着色器里的一路光源，
 * <b>无需改动本模组任何其它代码</b>。</p>
 *
 * <h3>最小实现示例</h3>
 * <pre>
 * public class TileNeonSign extends TileEntity implements ISpotLightSource {
 *     public Vec3d getLightPos()   { return new Vec3d(pos.getX()+0.5, pos.getY()+0.5, pos.getZ()+0.5); }
 *     public int   getLightColor() { return 0xFF8822; }
 *     public float getLightRange() { return 8.0F; }
 *     public LightType getLightType() { return LightType.SIGN; }
 * }
 * </pre>
 *
 * <h3>类型语义</h3>
 * <ul>
 *   <li>{@link LightType#SIGN} —— 点光源 / 泛光：不做锥体判定，光向所有方向按距离衰减，
 *       是第三方模组最常用的选择。</li>
 *   <li>{@code FLOOR / WALL / CEILING} —— 这三种是<b>本模组旋转警示灯</b>专用的定向光，
 *       需要灯轴朝向才能算出光束方向。第三方没有灯轴概念时不要返回它们，
 *       否则光束方向退化成占位向量、光会照歪。</li>
 * </ul>
 *
 * <p><b>注意</b>：本接口引用的 {@link LightType} 目前住在 {@code client.render} 包里
 * （历史遗留，但它本身只依赖 {@code Vec3d}，无渲染副作用），第三方 import 它即可。</p>
 */
public interface ISpotLightSource {

    /** 光源中心位置（世界坐标，通常是方块中心 +0.5） */
    Vec3d getLightPos();

    /** 光源颜色（0xRRGGBB，不含 alpha；全 0 = 无可见光，会被跳过） */
    int getLightColor();

    /** 光源射程（格） */
    float getLightRange();

    /** 光源类型：决定它是点光还是定向光（{@link LightType#SIGN} 即点光） */
    LightType getLightType();
}
