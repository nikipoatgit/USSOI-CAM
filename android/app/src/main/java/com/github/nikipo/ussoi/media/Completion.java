package com.github.nikipo.ussoi.media;

import ussoi.v1.Error;

/** The end of one piece of work. Called exactly once; {@code error} is null on success. */
public interface Completion {
    void done(Error error);
}
