package com.jiezhimod.network;

import com.jiezhimod.JiezhiMod;
import com.jiezhimod.network.msg.MessageCameraShake;
import com.jiezhimod.network.msg.MessageCountdownSync;
import com.jiezhimod.network.msg.MessageCustomScreenAction;
import com.jiezhimod.network.msg.MessageDfcScreen;
import com.jiezhimod.network.msg.MessageJetExhaust;
import com.jiezhimod.network.msg.MessageNotice;
import com.jiezhimod.network.msg.MessageSubtitle;
import com.jiezhimod.network.msg.MessageSubtitleClear;
import com.jiezhimod.network.msg.MessageWhiteScreen;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraftforge.fml.relauncher.Side;

public class ModNetwork {
    public static final SimpleNetworkWrapper CHANNEL = NetworkRegistry.INSTANCE.newSimpleChannel(JiezhiMod.MODID);

    public static void init() {
        int id = 0;
        CHANNEL.registerMessage(MessageCameraShake.Handler.class, MessageCameraShake.class, id++, Side.CLIENT);
        CHANNEL.registerMessage(MessageWhiteScreen.Handler.class, MessageWhiteScreen.class, id++, Side.CLIENT);
        CHANNEL.registerMessage(MessageSubtitle.Handler.class, MessageSubtitle.class, id++, Side.CLIENT);
        CHANNEL.registerMessage(MessageSubtitleClear.Handler.class, MessageSubtitleClear.class, id++, Side.CLIENT);
        CHANNEL.registerMessage(MessageCountdownSync.Handler.class, MessageCountdownSync.class, id++, Side.CLIENT);
        CHANNEL.registerMessage(MessageNotice.Handler.class, MessageNotice.class, id++, Side.CLIENT);
        CHANNEL.registerMessage(MessageJetExhaust.Handler.class, MessageJetExhaust.class, id++, Side.CLIENT);
        CHANNEL.registerMessage(MessageDfcScreen.Handler.class, MessageDfcScreen.class, id++, Side.CLIENT);
        // 自定义显示屏 GUI 的操作包（开机 / 删除某条 / 清空），客户端 -> 服务端
        CHANNEL.registerMessage(MessageCustomScreenAction.Handler.class,
                MessageCustomScreenAction.class, id++, Side.SERVER);
        // 密码控制台的设置包（红石动作 / 是否输出），客户端 -> 服务端
        CHANNEL.registerMessage(com.jiezhimod.network.msg.MessageConsoleConfig.Handler.class,
                com.jiezhimod.network.msg.MessageConsoleConfig.class, id++, Side.SERVER);
        // 调试界面的设置包（目前只有屏幕刷新率），客户端 -> 服务端
        CHANNEL.registerMessage(com.jiezhimod.network.msg.MessageDebugConfig.Handler.class,
                com.jiezhimod.network.msg.MessageDebugConfig.class, id++, Side.SERVER);
        // 调试界面的温度报警阈值（黄 / 红，摄氏度），客户端 -> 服务端
        CHANNEL.registerMessage(com.jiezhimod.network.msg.MessageScreenTemp.Handler.class,
                com.jiezhimod.network.msg.MessageScreenTemp.class, id++, Side.SERVER);
        // 调试界面的密码盘设置包（密码模式 / 固定密码 / 便签文字），客户端 -> 服务端
        CHANNEL.registerMessage(com.jiezhimod.network.msg.MessageKeypadConfig.Handler.class,
                com.jiezhimod.network.msg.MessageKeypadConfig.class, id++, Side.SERVER);
        // 引爆终端：上行指令 + 下行状态，一个类两个方向
        CHANNEL.registerMessage(com.jiezhimod.network.msg.MessageDetonatorTerminal.ClientHandler.class,
                com.jiezhimod.network.msg.MessageDetonatorTerminal.class, id++, Side.CLIENT);
        CHANNEL.registerMessage(com.jiezhimod.network.msg.MessageDetonatorTerminal.ServerHandler.class,
                com.jiezhimod.network.msg.MessageDetonatorTerminal.class, id++, Side.SERVER);
        // 警报灯开关控制器的转速设置包（0~120 rpm），客户端 -> 服务端
        CHANNEL.registerMessage(com.jiezhimod.network.msg.MessageAlarmSwitch.Handler.class,
                com.jiezhimod.network.msg.MessageAlarmSwitch.class, id++, Side.SERVER);
        // 高级红石中继器的延迟设置包（单位永远是 tick），客户端 -> 服务端
        CHANNEL.registerMessage(com.jiezhimod.network.msg.MessageRepeaterDelay.Handler.class,
                com.jiezhimod.network.msg.MessageRepeaterDelay.class, id++, Side.SERVER);
        // 标注显示器的单格指标切换（客户端 -> 服务端）
        CHANNEL.registerMessage(com.jiezhimod.network.msg.MessageLabelConfig.Handler.class,
                com.jiezhimod.network.msg.MessageLabelConfig.class, id++, Side.SERVER);
        // 灯圈控制台的配置包（整份动作配置），客户端 -> 服务端
        CHANNEL.registerMessage(com.jiezhimod.network.msg.MessageRingConsoleConfig.Handler.class,
                com.jiezhimod.network.msg.MessageRingConsoleConfig.class, id++, Side.SERVER);
        // 灯圈组状态广播，服务端 -> 客户端（**必须自己发**：notifyBlockUpdate 只同步方块状态，
        // 方块实体包只在区块加载时随 SPacketChunkData 发一次，运行期没人替你发）
        CHANNEL.registerMessage(com.jiezhimod.network.msg.MessageRingState.Handler.class,
                com.jiezhimod.network.msg.MessageRingState.class, id++, Side.CLIENT);
        // 灯圈控制台的整份状态回推，服务端 -> 客户端（配置 / 绑定 / 上次触发都要能回到界面）
        CHANNEL.registerMessage(com.jiezhimod.network.msg.MessageRingConsoleSync.Handler.class,
                com.jiezhimod.network.msg.MessageRingConsoleSync.class, id++, Side.CLIENT);
        // 警报灯颜色控制器（v5.8.1）：同一个包两个方向
        //   CLIENT: 服务端推权威颜色给客户端界面
        //   SERVER: 客户端点一下就保存，服务端再把颜色压给所有绑定的灯
        CHANNEL.registerMessage(com.jiezhimod.network.msg.MessageAlarmColor.ClientHandler.class,
                com.jiezhimod.network.msg.MessageAlarmColor.class, id++, Side.CLIENT);
        CHANNEL.registerMessage(com.jiezhimod.network.msg.MessageAlarmColor.ServerHandler.class,
                com.jiezhimod.network.msg.MessageAlarmColor.class, id++, Side.SERVER);
    }
}
