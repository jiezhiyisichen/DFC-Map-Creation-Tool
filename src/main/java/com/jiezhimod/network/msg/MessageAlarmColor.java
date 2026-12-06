package com.jiezhimod.network.msg;

import com.jiezhimod.block.TileAlarmColor;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldServer;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

/**
 * 警报灯颜色控制器的配置包（v5.8.1，**双向**）。
 *
 * <h3>为什么一个包干两件事</h3>
 * 客户端点一下就要保存，服务端保存完还要把"真正的结果"告诉客户端
 * （红石可能同时把通电状态改掉了，客户端本地那份不能算数）。
 * 与其写两个字段几乎一样的包，不如加一个 {@link #request} 标记：
 * <ul>
 *   <li>{@code request = true}（客户端 → 服务端）：请把这份颜色存下来并同步给已绑定的灯；</li>
 *   <li>{@code request = false}（服务端 → 客户端）：这是权威颜色，照抄到本地方块实体。</li>
 * </ul>
 *
 * <p>【为什么要自己发包】{@code notifyBlockUpdate} 只同步<b>方块状态</b>，
 * 不带方块实体 NBT —— 运行期改配置客户端根本收不到（docs/踩坑记录 #15）。</p>
 */
public class MessageAlarmColor implements IMessage {

    private BlockPos pos;
    private int color;
    private boolean request;

    public MessageAlarmColor() {
    }

    public MessageAlarmColor(BlockPos pos, int color, boolean request) {
        this.pos = pos;
        this.color = color & 0xFFFFFF;
        this.request = request;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        this.pos = new BlockPos(buf.readInt(), buf.readInt(), buf.readInt());
        this.color = buf.readInt() & 0xFFFFFF;
        this.request = buf.readBoolean();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeInt(this.pos.getX());
        buf.writeInt(this.pos.getY());
        buf.writeInt(this.pos.getZ());
        buf.writeInt(this.color & 0xFFFFFF);
        buf.writeBoolean(this.request);
    }

    /** 客户端收到权威颜色 */
    public static class ClientHandler implements IMessageHandler<MessageAlarmColor, IMessage> {
        @Override
        public IMessage onMessage(MessageAlarmColor msg, MessageContext ctx) {
            net.minecraft.client.Minecraft.getMinecraft().addScheduledTask(() -> {
                net.minecraft.client.multiplayer.WorldClient world =
                        net.minecraft.client.Minecraft.getMinecraft().world;
                if (world == null || msg.pos == null) {
                    return;
                }
                TileEntity te = world.getTileEntity(msg.pos);
                if (te instanceof TileAlarmColor) {
                    // 只改本地那份显示用数值，不要反过来再推给灯（客户端没有权威）
                    ((TileAlarmColor) te).setClientColor(msg.color);
                }
            });
            return null;
        }
    }

    /** 服务端保存并立即同步给所有已绑定的灯 */
    public static class ServerHandler implements IMessageHandler<MessageAlarmColor, IMessage> {
        @Override
        public IMessage onMessage(MessageAlarmColor msg, MessageContext ctx) {
            EntityPlayerMP player = ctx.getServerHandler().player;
            player.getServerWorld().addScheduledTask(() -> {
                WorldServer world = player.getServerWorld();
                if (msg.pos == null || !world.isBlockLoaded(msg.pos)) {
                    return;
                }
                TileEntity te = world.getTileEntity(msg.pos);
                if (te instanceof TileAlarmColor) {
                    ((TileAlarmColor) te).setColor(msg.color);
                }
            });
            return null;
        }
    }
}
