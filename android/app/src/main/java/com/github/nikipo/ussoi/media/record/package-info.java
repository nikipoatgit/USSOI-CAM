/**
 * Recording video to files on the phone, independent of the stream and the network.
 * {@link com.github.nikipo.ussoi.media.record.RecordingService} is the main class. It takes the requests, lets
 * {@link com.github.nikipo.ussoi.media.record.RecordingFsm} decide, and connects the camera to a
 * {@link com.github.nikipo.ussoi.media.record.Recorder}, which writes MP4 files to the videos folder.
 */
package com.github.nikipo.ussoi.media.record;
