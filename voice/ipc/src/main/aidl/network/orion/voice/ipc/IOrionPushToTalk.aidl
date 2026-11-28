package network.orion.voice.ipc;

import network.orion.voice.ipc.IOrionPushToTalkCallback;
import network.orion.voice.ipc.IOrionVoiceIntensity;

interface IOrionPushToTalk {
    void begin(int protocolMajor, String sessionId, IOrionPushToTalkCallback callback);
    void finishCapture(int protocolMajor, String sessionId);
    void cancel(int protocolMajor, String sessionId);
    // Append-only. True recognises the extension; delivery requires the active owner.
    boolean observeIntensity(int protocolMajor, int extensionVersion, String sessionId,
        IOrionPushToTalkCallback owner, @nullable IOrionVoiceIntensity observer);
}
