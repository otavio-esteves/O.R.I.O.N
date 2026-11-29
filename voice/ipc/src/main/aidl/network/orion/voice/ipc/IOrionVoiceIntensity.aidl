package network.orion.voice.ipc;

// Optional foreground presentation only. No audio or text crosses this callback.
oneway interface IOrionVoiceIntensity {
    void onIntensity(int extensionVersion, String sessionId, int level);
}
