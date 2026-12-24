package com.github.nikipo.ussoi.media;

import ussoi.v1.Error;

/** The end of one piece of work. Called exactly once, on the thread that did the work. */
public interface Completion {
    /** @param error why the work failed, or {@code null} on success */
    void done(Error error);
}
