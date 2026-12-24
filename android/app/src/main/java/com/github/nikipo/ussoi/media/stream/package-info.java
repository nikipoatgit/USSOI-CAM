/**
 * Live video from the phone to one browser, over UDP and never through the server.
 * {@link com.github.nikipo.ussoi.media.stream.StreamService} is the main class. It asks
 * {@link com.github.nikipo.ussoi.media.stream.StreamFsm} what is allowed, and builds one {@code PeerSession} and one
 * {@code VideoPath} for each stream. Frames go from the camera engine through the path of the chosen mode,
 * {@code WebRtcPath} or {@code H264UdpPath}, to the peer connection.
 */
package com.github.nikipo.ussoi.media.stream;
