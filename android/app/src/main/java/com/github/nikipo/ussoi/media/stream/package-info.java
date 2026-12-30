/**
 * Live video from the phone to one browser, over UDP and never through the server.
 * {@link com.github.nikipo.ussoi.media.stream.StreamService} is the main class. It asks
 * {@link com.github.nikipo.ussoi.media.stream.StreamFsm} what is allowed, and builds one {@code PeerSession} and one
 * {@code VideoPath} for each stream, that of the chosen mode: {@code WebRtcPath} or {@code H264UdpPath}.
 * Frames of a direct stream go from its camera through the path to the peer connection. For a stream with a view,
 * {@code ViewCameras} keeps the cameras running and {@code PictureComposer} joins them into one picture for the path;
 * {@code PictureLayout} says where each camera is, and {@code StreamRules} what is allowed.
 */
package com.github.nikipo.ussoi.media.stream;
