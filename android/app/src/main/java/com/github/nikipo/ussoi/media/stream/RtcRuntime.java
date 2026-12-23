package com.github.nikipo.ussoi.media.stream;

import android.content.Context;

import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.audio.JavaAudioDeviceModule;

/** The WebRTC library objects that outlive one stream. Created on first use, on the media thread. */
public final class RtcRuntime {
    private final Context context;
    private EglBase egl;
    private JavaAudioDeviceModule audio;
    private PeerConnectionFactory factory;

    public RtcRuntime(Context context) {
        this.context = context;
    }

    PeerConnectionFactory factory() {
        if (factory != null) return factory;
        PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions());
        egl = EglBase.create();
        audio = JavaAudioDeviceModule.builder(context).createAudioDeviceModule();
        factory = PeerConnectionFactory.builder()
                .setAudioDeviceModule(audio)
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(egl.getEglBaseContext(), true, true))
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(egl.getEglBaseContext()))
                .createPeerConnectionFactory();
        return factory;
    }

    EglBase.Context egl() {
        factory();
        return egl.getEglBaseContext();
    }

    public void release() {
        if (factory == null) return;
        factory.dispose();
        audio.release();
        egl.release();
        factory = null;
    }
}
