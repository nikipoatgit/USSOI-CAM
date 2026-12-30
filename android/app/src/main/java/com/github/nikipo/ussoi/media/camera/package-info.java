/**
 * Cameras of the phone and USB ones: what they can do, and running them for the stream and the recordings.
 * {@link com.github.nikipo.ussoi.media.camera.Cameras} is the main class. It has one
 * {@link com.github.nikipo.ussoi.media.camera.CameraEngine} for each camera, the only class that opens one, and
 * {@link com.github.nikipo.ussoi.media.camera.CameraScheduler} decides which cameras close for others.
 * {@link com.github.nikipo.ussoi.media.camera.CameraCatalog} lists cameras with sizes and rates, and follows those that
 * come and go. {@link com.github.nikipo.ussoi.media.camera.CameraPlan} decides how the stream and the recording share
 * one camera. {@link com.github.nikipo.ussoi.media.camera.CameraInfo} is what the stream and the recordings ask about
 * cameras, so that tests need no real ones. Frames go from the camera straight to the surfaces that the outputs give.
 */
package com.github.nikipo.ussoi.media.camera;
