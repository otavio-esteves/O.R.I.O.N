package network.orion.voice.ipc

import java.util.Locale

object OrionPowerNotice {
    const val ASSISTANT_TALK_COMPONENT = "network.orion.app.OrionAssistantTalk"
    const val VERSION = 1
    const val ACCEPT = 1
    const val DECLINE = 2
    const val LISTENING = 3
    const val UNRECOGNIZED = 4
    const val READY = 5
    const val CLOSED = 6
    fun valid(battery: Int, thermal: Int, saver: Int) = battery in -1..100 && thermal in -1..6 && saver in -1..1

    fun message(battery: Int, thermal: Int, saver: Int, offerInApp: Boolean = false): String {
        require(valid(battery, thermal, saver))
        return buildList {
            if (battery == -1) add("A leitura da bateria está indisponível.")
            else if (battery <= 20) add("A bateria está em $battery%.")
            when (thermal) {
                -1 -> add("A temperatura está indisponível.")
                2 -> add("O aparelho está aquecendo.")
                3 -> add("O aparelho está muito quente.")
                4 -> add("O aparelho atingiu uma temperatura crítica.")
                5, 6 -> add("O Android indica risco de desligamento por temperatura.")
            }
            if (saver == 1) add("A economia de energia está ativa.")
            if (saver == -1) add("O estado da economia de energia está indisponível.")
            add(if (offerInApp) "Toque em Falar para confirmar e repetir o pedido." else "Quer continuar com este pedido?")
        }.joinToString(" ")
    }

    fun clips(battery: Int, thermal: Int, saver: Int): List<String> = buildList {
        require(valid(battery, thermal, saver))
        when (battery) { -1 -> add("power_battery_unknown"); in 0..20 -> add("battery/$battery") }
        when (thermal) { -1 -> add("power_thermal_unknown"); 2 -> add("power_warm"); 3 -> add("power_hot"); 4 -> add("power_critical"); 5, 6 -> add("power_shutdown") }
        when (saver) { -1 -> add("power_saver_unknown"); 1 -> add("power_saver") }
        add("power_question")
    }

    fun classify(text: String): Int {
        if (text.length > 96) return UNRECOGNIZED
        val phrase = text.trim().lowercase(Locale.ROOT).trimEnd('.', '?', '!', ' ').replace(",", "")
            .replace(Regex("\\s+"), " ").removeSuffix(" por favor").removeSuffix(" mesmo assim")
        return when (phrase) {
            "sim", "sim quero", "sim continuar", "sim pode continuar", "sim quero continuar", "quero", "continuar",
            "quero sim", "sim desejo continuar", "sim eu desejo continuar", "sim eu quero continuar", "eu quero continuar", "eu desejo continuar",
            "quero continuar", "desejo continuar", "pode continuar", "pode seguir", "pode prosseguir", "continue" -> ACCEPT
            "não", "nao", "não quero", "não continuar", "não quero continuar", "não desejo continuar", "não continue",
            "não obrigado", "não obrigada", "cancelar", "cancele" -> DECLINE
            else -> UNRECOGNIZED
        }
    }
}
