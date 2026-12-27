package com.jiezhimod.network.msg;

import com.jiezhimod.block.TileDetonatorTerminal;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

/**
 * 引爆终端的上行指令 + 下行状态（v5.9.0）。
 *
 * <p>一个类两个方向：</p>
 * <ul>
 *   <li>客户端 → 服务端：{@code REQUEST / SET_CODE / AUTH / ARM / DISARM}</li>
 *   <li>服务端 → 客户端：{@code STATE}（密码是否已设、是否解锁、充能、倒计时…）</li>
 * </ul>
 *
 * <p>【为什么密码必须走服务端】任何"由客户端说'我解锁了'"的实现都等于没有锁：
 * 改个包就能跳过。这里客户端只发**输入的字符串**，比对、授权、起爆全在服务端做，
 * 客户端拿到的只是一份用于显示的状态。</p>
 */
public class MessageDetonatorTerminal implements IMessage {

    public static final byte REQUEST = 0;
    public static final byte SET_CODE = 1;
    public static final byte AUTH = 2;
    public static final byte ARM = 3;
    public static final byte DISARM = 4;
    public static final byte STATE = 10;

    private byte action;
    private BlockPos pos = BlockPos.ORIGIN;
    private String digits = "";

    // ---- STATE 负载 ----
    private boolean powered;
    private boolean codeSet;
    private boolean authorized;
    private boolean linked;
    private boolean armed;
    private boolean coreDetonating;
    private int chargePct;
    private int fuseSec;

    public MessageDetonatorTerminal() {
    }

    public MessageDetonatorTerminal(byte action, BlockPos pos, String digits) {
        this.action = action;
        this.pos = pos;
        this.digits = digits == null ? "" : digits;
    }

    public static MessageDetonatorTerminal state(BlockPos pos, TileDetonatorTerminal term,
                                                 boolean authorizedForViewer) {
        MessageDetonatorTerminal m = new MessageDetonatorTerminal(STATE, pos, "");
        m.powered = term.isPowered();
        m.codeSet = term.hasCode();
        m.authorized = authorizedForViewer;
        m.linked = term.linked();
        m.armed = term.armed();
        m.coreDetonating = term.coreDetonating();
        m.chargePct = (int) Math.round(Math.min(1.0D, term.charge()
                / (double) com.jiezhimod.terminal.DetonatorLink.REQUIRED_POWER) * 100.0D);
        m.fuseSec = term.fuseSec();
        return m;
    }

    public byte action() {
        return action;
    }

    public String digits() {
        return digits;
    }

    public boolean powered() {
        return powered;
    }

    public boolean codeSet() {
        return codeSet;
    }

    public boolean authorized() {
        return authorized;
    }

    public boolean linked() {
        return linked;
    }

    public boolean armed() {
        return armed;
    }

    public boolean coreDetonating() {
        return coreDetonating;
    }

    public int chargePct() {
        return chargePct;
    }

    public int fuseSec() {
        return fuseSec;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        this.action = buf.readByte();
        this.pos = new BlockPos(buf.readInt(), buf.readInt(), buf.readInt());
        this.digits = ByteBufUtils.readUTF8String(buf);
        this.powered = buf.readBoolean();
        this.codeSet = buf.readBoolean();
        this.authorized = buf.readBoolean();
        this.linked = buf.readBoolean();
        this.armed = buf.readBoolean();
        this.coreDetonating = buf.readBoolean();
        this.chargePct = buf.readInt();
        this.fuseSec = buf.readInt();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeByte(this.action);
        buf.writeInt(this.pos.getX());
        buf.writeInt(this.pos.getY());
        buf.writeInt(this.pos.getZ());
        ByteBufUtils.writeUTF8String(buf, this.digits == null ? "" : this.digits);
        buf.writeBoolean(this.powered);
        buf.writeBoolean(this.codeSet);
        buf.writeBoolean(this.authorized);
        buf.writeBoolean(this.linked);
        buf.writeBoolean(this.armed);
        buf.writeBoolean(this.coreDetonating);
        buf.writeInt(this.chargePct);
        buf.writeInt(this.fuseSec);
    }

    // ==================== 服务端 ====================

    public static class ServerHandler implements IMessageHandler<MessageDetonatorTerminal, IMessage> {
        @Override
        public IMessage onMessage(MessageDetonatorTerminal m, MessageContext ctx) {
            EntityPlayerMP player = ctx.getServerHandler().player;
            player.getServerWorld().addScheduledTask(() -> handle(m, player));
            return null;
        }

        private static void handle(MessageDetonatorTerminal m, EntityPlayerMP player) {
            if (player.getDistanceSq(m.pos.getX() + 0.5D, m.pos.getY() + 0.5D,
                    m.pos.getZ() + 0.5D) > 64.0D * 64.0D) {
                return;
            }
            TileEntity te = player.world.getTileEntity(m.pos);
            if (!(te instanceof TileDetonatorTerminal)) {
                return;
            }
            TileDetonatorTerminal term = (TileDetonatorTerminal) te;
            TextComponentString msg = null;
            switch (m.action) {
                case REQUEST:
                    break;
                case SET_CODE:
                    // 设的密码就是**引爆器自己的 code**（与引爆器 GUI 完全同一套）
                    if (term.setCode(player, m.digits)) {
                        msg = line(TextFormatting.GREEN
                                + "已为引爆器设置密码。请牢记 —— 忘记就只能拆机重放。");
                    } else {
                        msg = line(TextFormatting.RED + (term.linked() && term.hasCode()
                                ? "引爆器已经设过密码了，请输入它的密码解锁。"
                                : "密码必须是非空数字（位数不限，与引爆器一致），且必须已接入引爆器。"));
                    }
                    break;
                case AUTH:
                    if (term.tryAuth(player, m.digits)) {
                        msg = line(TextFormatting.GREEN + "解锁成功，5 分钟内可操作起爆。");
                    } else {
                        msg = line(TextFormatting.RED + (term.linked()
                                ? "密码错误（以引爆器的密码为准）。"
                                : "未接入引爆器，无法校验密码。"));
                    }
                    break;
                case ARM: {
                    TileDetonatorTerminal.Result r = term.arm(player);
                    msg = line(TextFormatting.RED + "" + TextFormatting.BOLD
                            + (r == TileDetonatorTerminal.Result.OK ? "" : reason(r))
                            + (r == TileDetonatorTerminal.Result.OK ? "起爆指令已下达" : ""));
                    break;
                }
                case DISARM: {
                    TileDetonatorTerminal.Result r = term.disarm(player);
                    msg = line(r == TileDetonatorTerminal.Result.OK
                            ? TextFormatting.YELLOW + "引爆器已关闭"
                            : TextFormatting.RED + reason(r));
                    break;
                }
                default:
                    return;
            }
            if (msg != null) {
                player.sendMessage(msg);
            }
            com.jiezhimod.network.ModNetwork.CHANNEL.sendTo(
                    state(m.pos, term, term.isAuthorized(player)), player);
        }

        private static TextComponentString line(String s) {
            return new TextComponentString(TextFormatting.AQUA + "[JDFTS] "
                    + TextFormatting.RESET + s);
        }

        private static String reason(TileDetonatorTerminal.Result r) {
            switch (r) {
                case OFF:
                    return "终端未开机。";
                case LOCKED:
                    return "未解锁：先输入密码。";
                case NO_LINK:
                    return "未接入引爆器（用激光链接器绑定）。";
                case NO_CORE:
                    return "引爆器没有对准 DFC 核心（先用激光起爆器设定目标）。";
                case NO_POWER:
                    return "引爆器能量不足（需充满 5×10¹²）。";
                default:
                    return "";
            }
        }
    }

    // ==================== 客户端 ====================

    public static class ClientHandler implements IMessageHandler<MessageDetonatorTerminal, IMessage> {
        @Override
        public IMessage onMessage(MessageDetonatorTerminal m, MessageContext ctx) {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
            mc.addScheduledTask(() -> {
                if (mc.currentScreen instanceof com.jiezhimod.client.gui.GuiDetonatorTerminal) {
                    ((com.jiezhimod.client.gui.GuiDetonatorTerminal) mc.currentScreen).applyState(m);
                }
            });
            return null;
        }
    }
}
