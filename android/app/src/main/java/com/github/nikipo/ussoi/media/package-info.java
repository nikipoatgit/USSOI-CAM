/**
 * Camera, streaming and recording of the phone.
 * {@link com.github.nikipo.ussoi.media.MediaController} is all the rest of the app knows about it, and
 * {@link com.github.nikipo.ussoi.media.DefaultMediaController} implements it. Requests come in on the control thread
 * and run on the media thread. Answers, states and signals go back to the control thread. The work itself is in the
 * packages {@code camera}, {@code stream} and {@code record}.
 */
package com.github.nikipo.ussoi.media;
