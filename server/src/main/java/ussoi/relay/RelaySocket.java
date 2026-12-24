package ussoi.relay;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import ussoi.db.UserStore.Session;
import ussoi.device.Peer;
import ussoi.v1.Envelope;
import ussoi.ws.OpenLogins;
import ussoi.ws.SocketHandler;

/** One socket of a shell, of browsing, or of a download. */
public final class RelaySocket extends SocketHandler {
    /** What the socket belongs to. Called on the event loop of the socket. */
    public interface Target {
        void attach(Channel channel, boolean isPhone);

        /** The bytes are released after the call. */
        void received(Channel from, ByteBuf payload);

        void writabilityChanged();

        void detach(Channel channel);
    }

    /** Lets the end of a login close the socket. */
    private record Browser(Channel channel) implements Peer {
        @Override
        public void send(Envelope envelope) {}

        @Override
        public void close(int code, String reason) {
            SocketHandler.close(channel, code, reason);
        }
    }

    private final Target target;
    private final Session login;
    private final OpenLogins logins;

    private RelaySocket(Target target, Session login, OpenLogins logins) {
        this.target = target;
        this.login = login;
        this.logins = logins;
    }

    public static RelaySocket ofPhone(Target target) {
        return new RelaySocket(target, null, null);
    }

    public static RelaySocket ofBrowser(Target target, Session login, OpenLogins logins) {
        return new RelaySocket(target, login, logins);
    }

    @Override
    protected void opened(Channel channel) {
        answerUnreadPings(channel);
        if (login != null) logins.add(new Browser(channel), login);
        target.attach(channel, login == null);
    }

    @Override
    protected void received(Channel channel, ByteBuf payload) {
        target.received(channel, payload);
    }

    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) {
        target.writabilityChanged();
        ctx.fireChannelWritabilityChanged();
    }

    @Override
    protected void closed(Channel channel) {
        if (login != null) logins.remove(new Browser(channel));
        target.detach(channel);
    }
}
