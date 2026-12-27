package com.jiezhimod.terminal;

import net.minecraft.tileentity.TileEntity;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 引爆器 / DFC 核心的反射读写口（v5.9.0；v5.9.2 起真正接管起爆与密码）。
 *
 * <p>诅咒版 addon 的引爆器是 {@code CoreDetonatorTE}（反编译见 tools/dfcprobe）：</p>
 * <ul>
 *   <li>字段 {@code power}（long）、{@code isOn}（boolean，是否作为"脉冲源"参与）、
 *       {@code code}（String，**引爆器自己的密码**，空串 = 未设密码）、
 *       {@code lastGetCore}（每 tick 射线对准的核心）；</li>
 *   <li>真正的起爆**不是** {@code isOn}：核心 {@code TileEntityCore} 上有 mixin 方法
 *       {@code setDetonation(boolean)} / {@code getDetonation()} / {@code getDetonationTimer()}；
 *       只有 {@code isOn == true} 且 {@code core.detonation == true} 且 {@code power >= 5e12}
 *       时，引爆器才会每 tick 往核心的 pulser 列表里登记并推进倒计时。
 *       （原作者 GUI 的"起爆按钮"走的就是 key=2：toggle {@code setDetonation}；</li>
 *   <li>所以 5.9.0 只把 {@code isOn} 设成 true 根本不会起爆 —— 这是"引爆装置没起作用"的根因。</li>
 * </ul>
 *
 * <p>★ 一切失败都**安静地退回默认值**：没装 addon 时这块屏只是显示"未接入"，
 * 绝不能因为一次反射失败崩掉服务端 tick。</p>
 */
public final class DetonatorLink {

    /** 起爆一次需要的能量（addon 里 {@code isConditionMet()} 的阈值：5×10¹²） */
    public static final long REQUIRED_POWER = 5000000000000L;

    private DetonatorLink() {
    }

    /** 这台方块实体是不是引爆器 */
    public static boolean isDetonator(TileEntity te) {
        if (te == null) {
            return false;
        }
        if (te.getClass().getName().endsWith("CoreDetonatorTE")) {
            return true;
        }
        // 兜底：类名变了也按字段认（code + power + lastGetCore 三件套只有引爆器有）
        Class<?> c = te.getClass();
        return findField(c, "lastGetCore") != null && findField(c, "code") != null
                && findField(c, "power") != null;
    }

    public static boolean isOn(TileEntity te) {
        Object v = field(te, "isOn");
        return v instanceof Boolean && (Boolean) v;
    }

    public static long power(TileEntity te) {
        Object v = field(te, "power");
        return v instanceof Number ? ((Number) v).longValue() : 0L;
    }

    /** 充能进度 0~1（用于界面上的充能条） */
    public static double chargeRatio(TileEntity te) {
        return Math.max(0.0D, Math.min(1.0D, power(te) / (double) REQUIRED_POWER));
    }

    /** 开 / 关引爆器的"脉冲源"开关（isOn）；**不等于起爆**，起爆见 {@link #setDetonation} */
    public static boolean setOn(TileEntity te, boolean on) {
        return setField(te, "isOn", Boolean.valueOf(on));
    }

    // ==================== 密码（与引爆器同一套，终端不再自己造） ====================

    /** 引爆器自己的密码（空串 = 还没设过） */
    public static String code(TileEntity detonator) {
        Object v = field(detonator, "code");
        return v instanceof String ? (String) v : "";
    }

    /** 引爆器是否已经设有密码 */
    public static boolean hasCode(TileEntity detonator) {
        return !code(detonator).isEmpty();
    }

    /**
     * 设置引爆器密码：**只在引爆器还没有密码时生效**（与作者 GUI 的 key=30 完全一致：
     * 空 code 时第一次输入即设为密码，已有密码则只能校验不能覆盖）。
     */
    public static boolean setCodeIfEmpty(TileEntity detonator, String digits) {
        if (detonator == null || digits == null || digits.isEmpty()) {
            return false;
        }
        if (hasCode(detonator)) {
            return false;
        }
        return setField(detonator, "code", digits);
    }

    /** 校验密码是否与引爆器一致 */
    public static boolean checkCode(TileEntity detonator, String digits) {
        if (detonator == null || digits == null) {
            return false;
        }
        String c = code(detonator);
        return !c.isEmpty() && c.equals(digits);
    }

    // ==================== 核心与起爆 ====================

    /** 引爆器当前对准的那颗核心（可能为 null） */
    public static TileEntity coreOf(TileEntity detonator) {
        if (detonator == null) {
            return null;
        }
        Object v = field(detonator, "lastGetCore");
        if (v instanceof TileEntity) {
            return (TileEntity) v;
        }
        // lastGetCore 还没被引爆器自己的 tick 刷新过（刚绑定的瞬间）：
        // 调一次作者自己的 leafia$getCore(range) 做同样的射线解析，拿到就缓存。
        try {
            Object r = callIntParam(detonator, "leafia$getCore", addonRange());
            if (r instanceof TileEntity) {
                return (TileEntity) r;
            }
        } catch (Throwable ignored) {
            // 没有 addon 或方法名变了：返回 null，调用方按"未对准核心"处理
        }
        return null;
    }

    /** 读取 AddonConfig.dfcComponentRange（addon 的默认部件作用距离）；拿不到就用 64 */
    private static int addonRange() {
        try {
            Class<?> cfg = Class.forName("com.leafia.settings.AddonConfig");
            Field f = cfg.getField("dfcComponentRange");
            Object v = f.get(null);
            if (v instanceof Number) {
                int n = ((Number) v).intValue();
                if (n > 0) {
                    return n;
                }
            }
        } catch (Throwable ignored) {
            // 退回默认值
        }
        return 64;
    }

    /** 核心是否已经在倒计时 */
    public static boolean detonating(TileEntity core) {
        Object v = call(core, "getDetonation");
        return v instanceof Boolean && (Boolean) v;
    }

    /** 核心的原始引爆计时值（单位不明，交给调用方按校准系数换算） */
    public static int detonationTimer(TileEntity core) {
        Object v = call(core, "getDetonationTimer");
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }

    /**
     * 真正的起爆 / 中止开关：调用核心的 {@code setDetonation(boolean)}（addon mixin）。
     *
     * @return 是否调用成功（没绑定核心 / 没装 addon 返回 false）
     */
    public static boolean setDetonation(TileEntity detonator, boolean on) {
        if (!isDetonator(detonator)) {
            return false;
        }
        TileEntity core = coreOf(detonator);
        if (core == null) {
            return false;
        }
        return setDetonationOnCore(core, on);
    }

    /** 直接对核心调用 setDetonation(boolean) */
    public static boolean setDetonationOnCore(TileEntity core, boolean on) {
        if (core == null) {
            return false;
        }
        try {
            return callWithBoolean(core, "setDetonation", on);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 引爆器是否满足起爆条件（能量 >= 5e12），与作者 isConditionMet 一致 */
    public static boolean conditionMet(TileEntity detonator) {
        return power(detonator) >= REQUIRED_POWER;
    }

    // ==================== 反射底座 ====================

    private static Field findField(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                // 继续往父类找
            }
        }
        return null;
    }

    private static Object field(Object target, String name) {
        if (target == null) {
            return null;
        }
        try {
            Field f = findField(target.getClass(), name);
            return f == null ? null : f.get(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean setField(Object target, String name, Object value) {
        if (target == null) {
            return false;
        }
        try {
            Field f = findField(target.getClass(), name);
            if (f == null) {
                return false;
            }
            f.set(target, value);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Object call(Object target, String method) {
        if (target == null) {
            return null;
        }
        try {
            Method m = target.getClass().getMethod(method);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object callIntParam(Object target, String method, int arg) throws Exception {
        Method m = target.getClass().getMethod(method, int.class);
        m.setAccessible(true);
        return m.invoke(target, Integer.valueOf(arg));
    }

    private static boolean callWithBoolean(Object target, String method, boolean arg) throws Exception {
        Method m = target.getClass().getMethod(method, boolean.class);
        m.setAccessible(true);
        // setDetonation 返回 void：调到不抛异常就算成功
        m.invoke(target, Boolean.valueOf(arg));
        return true;
    }
}
