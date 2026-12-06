package com.jiezhimod.network.msg;

import com.jiezhimod.block.TileAlarmSwitch;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

/**
 * 客户端 → 服务端：设置警报灯开关控制器的**转速**（v5.8.5）。
 *
 * <p>服务端用 {@link TileAlarmSwitch#setRpm} 校验并 clamp（0~120），
 * 通电中会立刻推给所有成员灯 —— 玩家在界面里点一下就应看到现场灯变快 / 变慢。</p>
 */
public class MessageAlarmSwitch implements IMessage {

    private BlockPos pos = BlockPos.ORIGIN;
    private int rpm;

    public MessageAlarmSwitch() {
    }

    public MessageAlarmSwitch(BlockPos pos, int rpm) {
        this.pos = pos;
        this.rpm = rpm;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        this.pos = new BlockPos(buf.readInt(), buf.readInt(), buf.readInt());
        this.rpm = buf.readInt();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeInt(this.pos.getX());
        buf.writeInt(this.pos.getY());
        buf.writeInt(this.pos.getZ());
        buf.writeInt(this.rpm);
    }

    public static class Handler implements IMessageHandler<MessageAlarmSwitch, IMessage> {
        @Override
        public IMessage onMessage(MessageAlarmSwitch msg, MessageContext ctx) {
            EntityPlayerMP player = ctx.getServerHandler().player;
            player.getServerWorld().addScheduledTask(() -> {
                // 8 格以内才允许调（和控制器的其它界面同一套判定）
                if (player.getDistanceSq(msg.pos.getX() + 0.5D, msg.pos.getY() + 0.5D,
                        msg.pos.getZ() + 0.5D) > 64.0D) {
                    return;
                }
                TileEntity te = player.world.getTileEntity(msg.pos);
                if (!(te instanceof TileAlarmSwitch)) {
                    return;
                }
                ((TileAlarmSwitch) te).setRpm(msg.rpm);
            });
            return null;
        }
    }
}
