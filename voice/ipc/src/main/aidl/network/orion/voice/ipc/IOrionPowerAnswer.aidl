package network.orion.voice.ipc;

oneway interface IOrionPowerAnswer {
    void answer(int version, String promptId, int choice);
}
