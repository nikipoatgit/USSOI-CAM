package com.github.nikipo.ussoi.shell;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;

import javax.net.SocketFactory;

/** Sockets that give way to the others of this phone: marked as background traffic, with little waiting in Android. */
public final class QuietSockets extends SocketFactory {

    /** Class selector 1, which Wi-Fi sends after everything else. */
    private static final int BACKGROUND = 0x20;
    private static final int SEND_BUFFER = 32 * 1024;

    @Override
    public Socket createSocket() throws IOException {
        Socket socket = new Socket();
        socket.setTrafficClass(BACKGROUND);
        socket.setSendBufferSize(SEND_BUFFER);
        return socket;
    }

    @Override
    public Socket createSocket(String host, int port) {
        throw new UnsupportedOperationException("OkHttp connects by itself");
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress local, int localPort) {
        throw new UnsupportedOperationException("OkHttp connects by itself");
    }

    @Override
    public Socket createSocket(InetAddress host, int port) {
        throw new UnsupportedOperationException("OkHttp connects by itself");
    }

    @Override
    public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort) {
        throw new UnsupportedOperationException("OkHttp connects by itself");
    }
}
