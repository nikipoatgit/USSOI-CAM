package com.github.nikipo.ussoi.shell;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;

import javax.net.SocketFactory;

/**
 * Sockets that give way to the others of this phone: marked as background traffic, with little waiting in Android.
 * {@code control.Session} gives them to OkHttp for the shell, for browsing and for downloads. OkHttp uses only
 * {@link #createSocket()}.
 */
public final class LowPrioritySocketFactory extends SocketFactory {

    /** Class selector 1, which Wi-Fi sends after everything else. */
    private static final int BACKGROUND = 0x20;
    /** In bytes. */
    private static final int SEND_BUFFER = 32 * 1024;

    private final int sendBuffer;

    /** With a small send buffer, for the shell and for browsing. */
    public LowPrioritySocketFactory() {
        this(SEND_BUFFER);
    }

    /**
     * @param sendBuffer in bytes; more is faster over a long way, but gives way later
     */
    public LowPrioritySocketFactory(int sendBuffer) {
        this.sendBuffer = sendBuffer;
    }

    @Override
    public Socket createSocket() throws IOException {
        Socket socket = new Socket();
        socket.setTrafficClass(BACKGROUND);
        socket.setSendBufferSize(sendBuffer);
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
