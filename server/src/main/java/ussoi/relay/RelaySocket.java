package ussoi.relay;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import ussoi.db.UserStore.Session;
import ussoi.device.Peer;
import ussoi.ws.LoginSocketRegistry;
import ussoi.ws.SocketHandler;

/**
 * One WebSocket of a shell, of browsing, or of a download. {@link ussoi.http.WebSocketUpgradeHandler} creates it after
 * its checks. The work is done by its {@link Target}.
 */
public final class RelaySocket extends SocketHandler {
    /**
     * What the socket belongs to: a {@link Relay} or a {@link ussoi.browse.Download}. Called on the event loop of the
     * socket, so an implementation hands over to its own.
     */
    public interface Target {
        /**
         * The socket is open.
         *
         * @param isPhone true for the socket of the phone, false for that of the browser
         */
        void attach(Channel channel, boolean isPhone);

        /**
         * One whole message came.
         *
         * @param payload released after the call
         */
        void received(Channel from, ByteBuf payload);

        /** The socket can take more bytes again, or no longer. Used to stop and start the reading of the other side. */
        void writabilityChanged();

        /** The socket is closed. Called once for each {@link #attach}. */
        void detach(Channel channel);
    }

    /** Lets the end of a login close the socket. It sends nothing. */
    private record Browser(Channel channel) implements Peer {
        @Override
        public void send(byte[] envelope) {}

        @Override
        public void close(int code, String reason) {
            SocketHandler.close(channel, code, reason);
        }
    }

    private final Target target;
    /** The login of the admin, or {@code null} for the socket of a phone. */
    private final Session login;
    private final LoginSocketRegistry logins;

    private RelaySocket(Target target, Session login, LoginSocketRegistry logins) {
        this.target = target;
        this.login = login;
        this.logins = logins;
    }

    /** Makes the socket of a phone, whose token is already checked. */
    public static RelaySocket ofPhone(Target target) {
        return new RelaySocket(target, null, null);
    }

    /**
     * Makes the socket of an admin.
     *
     * @param logins closes the socket when this login ends
     */
    public static RelaySocket ofBrowser(Target target, Session login, LoginSocketRegistry logins) {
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
