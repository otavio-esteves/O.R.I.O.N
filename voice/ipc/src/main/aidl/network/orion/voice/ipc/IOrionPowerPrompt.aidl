package network.orion.voice.ipc;

import network.orion.voice.ipc.IOrionPowerAnswer;

interface IOrionPowerPrompt {
    void present(int version, String promptId, int battery, int thermal, int saver, boolean listen, IOrionPowerAnswer callback);
    void listen(int version, String promptId);
    void close(int version, String promptId);
}
