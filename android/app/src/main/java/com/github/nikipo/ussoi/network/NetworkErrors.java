package com.github.nikipo.ussoi.network;

import java.io.EOFException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;

import javax.net.ssl.SSLException;

/** Network failures in words a user can act on. */
public final class NetworkErrors {

    private NetworkErrors() {
    }

    /** Returns one or two sentences for the user. An unknown error gets a general one with its class name. */
    public static String describe(Throwable error) {
        if (error instanceof UnknownHostException) {
            return "The server name was not found. Check the address and the phone's internet connection.";
        }
        // Socket timeouts, and the time limit for a whole call.
        if (error instanceof InterruptedIOException) return "The server did not answer in time.";
        if (error instanceof NoRouteToHostException) return "The phone has no route to the server.";
        if (error instanceof ConnectException) {
            return "Could not reach the server. Check that it is running and that the port is right.";
        }
        if (error instanceof SSLException) {
            return "A secure connection failed. The server may use http://, or a certificate this phone does not trust.";
        }
        if (error instanceof EOFException) return "The server closed the connection.";
        return "The network connection failed (" + error.getClass().getSimpleName() + ").";
    }
}
