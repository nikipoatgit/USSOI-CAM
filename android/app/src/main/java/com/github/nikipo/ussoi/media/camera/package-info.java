/**
 * Cameras of the phone: what they can do, and running them for the stream and the recording.
 * {@link com.github.nikipo.ussoi.media.camera.CameraEngine} is the main class and the only one that opens a camera.
 * {@link com.github.nikipo.ussoi.media.camera.CameraCatalog} lists sizes and rates, and
 * {@link com.github.nikipo.ussoi.media.camera.CameraPlan} decides how both outputs share one camera. Frames go from the
 * camera straight to the surfaces that the outputs give.
 */
package com.github.nikipo.ussoi.media.camera;
