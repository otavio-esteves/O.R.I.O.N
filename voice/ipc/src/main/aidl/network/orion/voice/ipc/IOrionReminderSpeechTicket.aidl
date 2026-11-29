package network.orion.voice.ipc;

/** One short-lived MAIN-owned capability, bound to an already claimed delivery. */
interface IOrionReminderSpeechTicket {
    String takeText(int major, int minor, String actionId);
    void finish(int major, int minor, String actionId, int result);
}
