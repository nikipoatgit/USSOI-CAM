package ussoi.shell;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import ussoi.db.UserStore.Session;
import ussoi.device.Peer;
import ussoi.v1.Envelope;
import ussoi.ws.OpenLogins;
import ussoi.ws.SocketHandler;

/** One end of a remote shell. */
public final class ShellSocket extends SocketHandler {
    /** Lets the end of a login close the socket. */
    private record Browser(Channel channel) implements Peer {
        @Override
        public void send(Envelope envelope) {}

        @Override
        public void close(int code, String reason) {
            SocketHandler.close(channel, code, reason);
        }
    }

    private final Shell shell;
    private final Session login;
    private final OpenLogins logins;

    private ShellSocket(Shell shell, Session login, OpenLogins logins) {
        this.shell = shell;
        this.login = login;
        this.logins = logins;
    }

    public static ShellSocket ofPhone(Shell shell) {
        return new ShellSocket(shell, null, null);
    }

    public static ShellSocket ofBrowser(Shell shell, Session login, OpenLogins logins) {
        return new ShellSocket(shell, login, logins);
    }

    @Override
    protected void opened(Channel channel) {
        answerUnreadPings(channel);
        if (login != null) logins.add(new Browser(channel), login);
        shell.attach(channel, login == null);
    }

    @Override
    protected void received(Channel channel, ByteBuf payload) {
        shell.received(channel, ByteBufUtil.getBytes(payload));
    }

    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) {
        shell.writabilityChanged();
        ctx.fireChannelWritabilityChanged();
    }

    @Override
    protected void closed(Channel channel) {
        if (login != null) logins.remove(new Browser(channel));
        shell.detach(channel);
    }
}
