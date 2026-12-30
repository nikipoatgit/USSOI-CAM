/**
 * Recording video to files on the phone, independent of the stream and the network.
 * {@link com.github.nikipo.ussoi.media.record.RecordingService} is the main class. It takes the requests and has one
 * recording for each camera. For each, {@link com.github.nikipo.ussoi.media.record.RecordingFsm} decides, and a
 * {@link com.github.nikipo.ussoi.media.record.Recorder} writes MP4 files to the videos folder. A recording whose camera
 * was unplugged waits for it and goes on in a new file.
 */
package com.github.nikipo.ussoi.media.record;
