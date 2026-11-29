package network.orion.app.voice

import java.text.Normalizer
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import network.orion.app.voice.OrionAmbientCommitment.Kind
import network.orion.app.voice.OrionCommitmentInterpretation.NeedsTime
import network.orion.app.voice.OrionCommitmentInterpretation.Ready
import network.orion.app.voice.OrionCommitmentInterpretation.Unrecognized

/** Each word must belong to the commitment, a civil date/time or a single named participant. */
internal object OrionCommitmentGrammar {
    enum class Source { ATTRIBUTED, OBSERVATION, INTERACTIVE }

    private val spaces = Regex(" +")
    private val accents = Regex("\\p{M}+")
    private val interjection = pattern("^(?:putz|nossa|caramba)[,!] ")
    private val correction = pattern(",? (?:quer dizer|melhor dizendo|na verdade),? |, n[ãa]o, ")
    private val noun = "(?:reuni[ãa]o|compromisso|consulta)"
    private val declaration = pattern("^(?:(?:eu )?tenho (?:um(?:a)? )?|(?:minha|meu) )($noun)(?= |$)")
    private val impersonal = pattern("^tem (?:um(?:a)? )?($noun)(?= |$)")
    private val shorthand = pattern("^($noun)(?= |$)")
    private val request = pattern("^(?:me lembr[ae]|lembre-me) (?:de participar |de ir )?d[ao] ($noun)(?= |$)")
    private val errandAction = "(?:(?:ir|passar) (?:ao|no) (?:super)?mercado|passar na farm[áa]cia|buscar (?:minha filha|meu filho) na escola)"
    private val errand = pattern("^(?:eu )?(?:(?:preciso|tenho (?:que|de)|vou) ($errandAction)|vou ((?:ao|no) (?:super)?mercado))(?= |$)")
    private val copula = pattern("[ée] ")
    private val rescheduled = pattern("ficou para ")
    private val meetingVerb = pattern("^(?:eu )?(?:me re[úu]no|participo (?:da|de uma) reuni[ãa]o)(?= |$)")
    private val meetingTopic = pattern(" de (?:planejamento|or[çc]amento|projeto|alinhamento)(?= |$)")
    private val weekdays = listOf("segunda", "terça", "quarta", "quinta", "sexta", "sábado", "domingo")
    private val weekday = "(?:(?:segunda|ter[çc]a|quarta|quinta|sexta)(?:[- ]feira)?|s[áa]bado|domingo)"
    private val day = pattern("(depois de amanh[ãa]|hoje|amanh[ãa]|(?:(?:na|no) )?$weekday)(?= |,|$)")
    private val participant = "((?:[ao] )?([\\p{L}]{2,32}))"
    private val person = pattern("com $participant(?= |$)")
    private val agreement = pattern("^(?:eu )?(?:fechei|combinei|acertei) com $participant[:,] vamos nos reunir(?= |$)")
    private val reserved = setOf("ninguem", "nao", "talvez", "se", "hoje", "amanha", "certeza", "sorte")
    private val departureWords = "(?:eu )?(?:saio(?: do trabalho)?|termino o expediente)"
    private val departure = pattern("^$departureWords ")
    private val ambiguousDeparture = pattern("^(?:saiam|sair) ")
    private val work = pattern("(?:(?:depois do|ap[óo]s o) (?:trabalho|expediente)|quando (?:eu )?sair do trabalho)(?= |,|$)")
    private val statedDeparture = pattern(",? $departureWords ")

    private class Subject(val kind: Kind, val title: String, val length: Int, val explicitRequest: Boolean = false,
        val participant: String? = null)
    private class Schedule(var day: String?) {
        var participant: String? = null
        var afterWork = false
        var time: LocalTime? = null
    }

    fun interpret(
        text: String,
        capturedAt: Instant,
        zone: ZoneId,
        source: Source,
        workEndsAt: LocalTime? = null,
    ): OrionCommitmentInterpretation {
        val clean = clean(text) ?: return Unrecognized
        val parts = clean.replaceFirst(interjection, "").split(correction, limit = 3)
        if (parts.size > 2) return Unrecognized
        val schedule = Schedule(null)
        val phrase = readPrefix(parts.first(), source, schedule)
        val subject = subject(phrase, source) ?: return Unrecognized
        schedule.participant = subject.participant
        val topic = if (source == Source.INTERACTIVE && subject.kind == Kind.MEETING)
            meetingTopic.matchAt(phrase, subject.length)?.value.orEmpty() else ""
        val possessive = phrase.startsWith("minha ", true) || phrase.startsWith("meu ", true)
        val strict = source == Source.ATTRIBUTED
        if (!readSchedule(phrase.substring(subject.length + topic.length), subject.kind, schedule, possessive, source)) return Unrecognized
        // The ambient grant binds only kind, event time and zone. Named commitments need exact user review.
        if (strict && (schedule.day == null || schedule.participant != null)) return Unrecognized

        if (parts.size == 2) {
            if (schedule.time == null) return Unrecognized
            val revised = clockToken.matchEntire(parts.last()) ?: return Unrecognized
            schedule.time = parseClock(revised, strict, standalone = false) ?: return Unrecognized
        }
        val date = resolveDate(schedule.day, capturedAt.atZone(zone).toLocalDate())
        val title = subject.title + topic + schedule.participant?.let { " com $it" }.orEmpty()
        val time = schedule.time ?: workEndsAt?.takeIf { schedule.afterWork }
        if (time != null) {
            val commitment = OrionAmbientCommitment.at(subject.kind, title, date, time, zone, capturedAt, subject.explicitRequest)
            return commitment?.let(::Ready) ?: Unrecognized
        }
        if (source != Source.INTERACTIVE) return Unrecognized
        val question = when {
            schedule.afterWork -> "Que horas você sai do trabalho?"
            subject.kind.advanceNotice -> "Qual é o horário desse compromisso?"
            else -> "A que horas você quer receber esse lembrete?"
        }
        return NeedsTime(question, subject.kind, title, date, zone, capturedAt, subject.explicitRequest, schedule.afterWork)
    }

    /** A fronted date and clock describe the same personal event as a trailing date and clock. */
    private fun readPrefix(text: String, source: Source, schedule: Schedule): String {
        var rest = text
        day.matchAt(rest, 0)?.let {
            schedule.day = it.value
            rest = rest.substring(it.value.length).removePrefix(",").trimStart()
        }
        if (source != Source.INTERACTIVE) return rest
        val clock = clockToken.matchAt(rest, 0) ?: return rest
        schedule.time = parseClock(clock, strict = false, standalone = false) ?: return rest
        rest = rest.substring(clock.value.length).removePrefix(",").trimStart()
        if (schedule.day == null) {
            val afterClock = rest.removePrefix("de ")
            day.matchAt(afterClock, 0)?.let {
                schedule.day = it.value
                rest = afterClock.substring(it.value.length).removePrefix(",").trimStart()
            }
        }
        return rest
    }

    private fun subject(phrase: String, source: Source): Subject? {
        if (source == Source.INTERACTIVE) {
            meetingVerb.find(phrase)?.let { return Subject(Kind.MEETING, Kind.MEETING.label, it.value.length) }
            agreement.find(phrase)?.let {
                if (fold(it.groupValues[2]) in reserved) return null
                return Subject(Kind.MEETING, Kind.MEETING.label, it.value.length, participant = it.groupValues[1])
            }
        }
        if (source != Source.ATTRIBUTED) {
            errand.find(phrase)?.let { match ->
                val action = fold(match.groupValues[1])
                val kind = when {
                    action.startsWith("buscar ") -> Kind.SCHOOL_PICKUP
                    action.endsWith("farmacia") -> Kind.PHARMACY
                    else -> Kind.GROCERIES
                }
                val title = if (kind == Kind.SCHOOL_PICKUP) action.replaceFirstChar(Char::uppercaseChar) else kind.label
                return Subject(kind, title, match.value.length)
            }
        }
        val direct = if (source == Source.INTERACTIVE) request.find(phrase) else null
        val header = direct ?: declaration.find(phrase)
            ?: impersonal.takeUnless { source == Source.ATTRIBUTED }?.find(phrase)
            ?: shorthand.takeIf { source == Source.INTERACTIVE }?.find(phrase)
            ?: return null
        val kind = when (fold(header.groupValues[1])) {
            "reuniao" -> Kind.MEETING
            "consulta" -> Kind.CONSULTATION
            "compromisso" -> Kind.APPOINTMENT
            else -> return null
        }
        return Subject(kind, kind.label, header.value.length, direct != null)
    }

    private fun readSchedule(text: String, kind: Kind, schedule: Schedule, possessive: Boolean, source: Source): Boolean {
        var rest = text.trimStart()
        var allowCopula = possessive
        while (rest.isNotEmpty()) {
            val date = day.matchAt(rest, 0)
            val who = person.matchAt(rest, 0)
            val workEnd = work.matchAt(rest, 0)
            val isVerb = copula.matchAt(rest, 0) ?: rescheduled.takeIf { source == Source.INTERACTIVE }?.matchAt(rest, 0)
            val length = when {
                date != null && schedule.day == null -> {
                    schedule.day = date.value
                    date.value.length
                }
                who != null && schedule.participant == null && kind.advanceNotice -> {
                    if (fold(who.groupValues[2]) in reserved) return false
                    schedule.participant = who.groupValues[1]
                    who.value.length
                }
                workEnd != null && !kind.advanceNotice && !schedule.afterWork -> {
                    schedule.afterWork = true
                    val leavesAt = statedDeparture.matchAt(rest, workEnd.value.length)
                    workEnd.value.length + (leavesAt?.value?.length ?: 0)
                }
                isVerb != null && allowCopula -> {
                    allowCopula = false
                    isVerb.value.length
                }
                else -> {
                    if (schedule.time != null) return false
                    val at = clockToken.matchAt(rest, 0) ?: return false
                    schedule.time = parseClock(at, strict = source == Source.ATTRIBUTED, standalone = false) ?: return false
                    at.value.length
                }
            }
            rest = rest.substring(length).trimStart()
        }
        return true
    }

    fun parseAnswer(answer: String, afterWork: Boolean): LocalTime? {
        val phrase = clean(answer) ?: return null
        val time = if (afterWork) phrase.replaceFirst(departure, "") else phrase
        val at = clockToken.matchEntire(time) ?: return null
        return parseClock(at, strict = false, standalone = true)
    }

    fun ambiguousDepartureTime(transcript: String): LocalTime? {
        val phrase = clean(transcript) ?: return null
        val verb = ambiguousDeparture.find(phrase) ?: return null
        val at = clockToken.matchEntire(phrase.substring(verb.value.length)) ?: return null
        return parseClock(at, strict = false, standalone = false)
    }

    private fun resolveDate(text: String?, today: LocalDate): LocalDate = when (val date = fold(text.orEmpty())) {
        "", "hoje" -> today
        "amanha" -> today.plusDays(1)
        "depois de amanha" -> today.plusDays(2)
        else -> {
            val name = date.removePrefix("na ").removePrefix("no ").substringBefore('-').substringBefore(' ')
            val weekdayIndex = weekdays.indexOfFirst { fold(it) == name }
            today.with(TemporalAdjusters.nextOrSame(DayOfWeek.of(weekdayIndex + 1)))
        }
    }

    private val hourPrepositions = setOf("a", "as")
    private val hours = listOf("zero", "uma", "duas", "três", "quatro", "cinco", "seis", "sete", "oito", "nove",
        "dez", "onze", "doze", "treze", "catorze", "quinze", "dezesseis", "dezessete", "dezoito", "dezenove",
        "vinte", "vinte e uma", "vinte e duas", "vinte e três")
    private val hourNumbers = hours.mapIndexed { index, hour -> fold(hour) to index }.toMap()
    private val words = hours.asReversed().joinToString("|").replace("três", "tr[eê]s")
    private val clockToken = pattern(
        "(?:([àa]s?|ao) )?(?:(meio[- ]dia)|([0-9]{1,2})(?:h([0-9]{2})?|:([0-9]{2}))?|($words))" +
            "( horas?)?(?: e (meia|quinze))?(?: da (manh[ãa]|tarde|noite))?(?= |,|$)",
    )

    private fun parseClock(match: MatchResult, strict: Boolean, standalone: Boolean): LocalTime? {
        val (prep, noon, digit, afterH, afterColon, word, unit, extra, period) = match.destructured
        if (noon.isNotEmpty()) {
            return LocalTime.NOON.takeIf { unit.isEmpty() && extra.isEmpty() && period.isEmpty() }
        }
        if ((!standalone || prep.isNotEmpty()) && fold(prep) !in hourPrepositions) return null
        val hour = digit.toIntOrNull() ?: hourNumbers[fold(word)] ?: return null
        val explicitDigital = afterColon.isNotEmpty() || 'h' in match.value.lowercase(Locale.ROOT).substringBefore(" da ")
        if (strict && period.isEmpty() && unit.isEmpty() && !explicitDigital) return null
        if ((afterH.isNotEmpty() || afterColon.isNotEmpty()) && (extra.isNotEmpty() || unit.isNotEmpty())) return null
        val minute = when (fold(extra)) {
            "meia" -> 30
            "quinze" -> 15
            else -> (afterH + afterColon).toIntOrNull() ?: 0
        }
        if (hour !in 0..23 || minute !in 0..59) return null
        val civilHour = when (fold(period)) {
            "" -> hour
            "manha" -> hour.takeIf { it in 1..11 } ?: return null
            "tarde", "noite" -> if (hour in 1..11) hour + 12 else return null
            else -> return null
        }
        return LocalTime.of(civilHour, minute)
    }

    private fun clean(text: String): String? {
        if (text.length !in 1..240 || text.any(Char::isISOControl)) return null
        return Normalizer.normalize(text, Normalizer.Form.NFC).trim().replace(spaces, " ").removeSuffix(".").removeSuffix("!")
    }

    private fun fold(value: String) = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(accents, "")
    private fun pattern(value: String) = Regex(value, RegexOption.IGNORE_CASE)
}
