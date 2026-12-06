package com.jiezhimod.network.msg;

import com.jiezhimod.block.TileDfcScreen;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

/**
 * 客户端 → 服务端：设置某块显示器的**温度报警阈值**（调试棒界面里改）。
 *
 * <p>两个值都是**摄氏度**，{@code <= 0} 表示"恢复按熔点比例算"。
 * 服务端用 {@link TileDfcScreen#setTempThresholds} 校验（黄必须小于红），
 * 不合法时直接回一句提示 —— 静默丢弃会让玩家以为"填了没反应"。</p>
 *
 * <p>为什么单独一个包而不是塞进 {@code MessageDebugConfig}：那个包只有一个 int
 * （刷新率），多塞两个 double 会让它的语义变成"改一种东西的某个字段"，
 * 以后再加可调项就越发说不清。一个可调项一个包，读起来最省事。</p>
 */
public class MessageScreenTemp implements IMessage {

    private BlockPos pos = BlockPos.ORIGIN;
    private double warn;
    private double crit;

    public MessageScreenTemp() {
    }

    public MessageScreenTemp(BlockPos pos, double warn, double crit) {
        this.pos = pos;
        this.warn = warn;
        this.crit = crit;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        this.pos = new BlockPos(buf.readInt(), buf.readInt(), buf.readInt());
        this.warn = buf.readDouble();
        this.crit = buf.readDouble();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeInt(this.pos.getX());
        buf.writeInt(this.pos.getY());
        buf.writeInt(this.pos.getZ());
        buf.writeDouble(this.warn);
        buf.writeDouble(this.crit);
    }

    public static class Handler implements IMessageHandler<MessageScreenTemp, IMessage> {
        @Override
        public IMessage onMessage(MessageScreenTemp msg, MessageContext ctx) {
            EntityPlayerMP player = ctx.getServerHandler().player;
            player.getServerWorld().addScheduledTask(() -> {
                // 8 格以内才允许调（和刷新率 / 箱子同款判定）
                if (player.getDistanceSq(msg.pos.getX() + 0.5D, msg.pos.getY() + 0.5D,
                        msg.pos.getZ() + 0.5D) > 64.0D) {
                    return;
                }
                TileEntity te = player.world.getTileEntity(msg.pos);
                if (!(te instanceof TileDfcScreen)) {
                    return;
                }
                TileDfcScreen screen = (TileDfcScreen) te;
                if (!screen.setTempThresholds(msg.warn, msg.crit)) {
                    player.sendStatusMessage(new TextComponentString(
                            TextFormatting.AQUA + "[jiezhimod] " + TextFormatting.RESET
                                    + TextFormatting.RED + "阈值不合法：黄必须小于红，且都要 >= 0"), true);
                    return;
                }
                screen.refresh();
                player.sendStatusMessage(new TextComponentString(
                        TextFormatting.AQUA + "[jiezhimod] " + TextFormatting.RESET
                                + TextFormatting.GREEN + "温度报警阈值已保存"), true);
            });
            return null;
        }
    }
}
