package network.orion.app.voice

import java.text.Normalizer
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import network.orion.app.voice.OrionAmbientCommitment.Kind
import network.orion.app.voice.OrionCommitmentInterpretation.NeedsTime
import network.orion.app.voice.OrionCommitmentInterpretation.Ready
import network.orion.app.voice.OrionCommitmentInterpretation.Unrecognized
import network.orion.core.orchestrator.routing.withoutConversationalOpening

/** Each word must belong to the commitment, a civil date/time or a single named participant. */
internal object OrionCommitmentGrammar {
    enum class Source { ATTRIBUTED, OBSERVATION, INTERACTIVE }

    private val spaces = Regex(" +")
    private val accents = Regex("\\p{M}+")
    private val interjection = pattern("^(?:putz|nossa|caramba)[,!] ")
    private val pauseBeforeTime = pattern("""[.,] +(?=[àa]s? |(?:ao )?meio[- ]dia\b|\d{1,2}(?:h(?:\d{2})?|:\d{2})\b)""")
    private val correction = pattern(",? (?:quer dizer|melhor dizendo|na verdade),? |, n[ãa]o, ")
    private val noun = "(?:reuni[ãa]o|compromisso|consulta)"
    private val aside = pattern(
        """(?<!\bcom)(?<!\bcom [ao])[,!.…]* (?:ah|ahn|hum|p[oô]|poxa|putz|caramba|cara|mano|meu deus|""" +
            """tipo assim|porra|caralho|cacete|merda|droga|puta merda|puta que pariu)[,.!…]*(?= |$)""",
    )
    private val restart = pattern("""\b(eu|tenho|uma?|[àa]s)[,…]? +\1\b""")
    private val emphaticArticle = pattern("""\b(?:(?:a|uma) (?:porra|merda|droga) d(?:e uma|e|a)|uma puta) (?=$noun\b)""")
    private val emphasis = pattern("""\b($noun) (?:do caralho|de merda)\b""")
    private val future = pattern("""\bvou ter (?=(?:uma? )?$noun\b)""")
    private val midDate = pattern("""\b((?:eu )?(?:tenho|vou ter)) (hoje|amanh[ãa]) (?=(?:uma? )?$noun\b)""")
    private val scheduled = pattern("""\b($noun) (?:(?:est[áa]|t[áa]) )?marcad[ao] (?:(?:para|pra) |(pras) )?""")
    private val spacedClock = pattern("""\b(\d{1,2}) *([h:]) *(\d{2})\b""")

    /** A reading for the closed interactive grammar only. Keep the original for display,
     * literal titles, yes/no answers and every ambient source. Unknown words still block a match. */
    fun interactivePhrase(text: String): String? {
        val phrase = withoutConversationalOpening(clean(text) ?: return null)
        return phrase.replace(emphaticArticle, "uma ")
            .replace(emphasis, "$1")
            .replace(aside, "")
            .replace(restart, "$1")
            .replace(midDate, "$2 $1 ")
            .replace(future, "tenho ")
            .replace(scheduled) { it.groupValues[1] + if (it.groups[2] == null) " " else " às " }
            .replace(spacedClock, "$1$2$3")
            .replace(alternateFourteen, "catorze")
            .replace(minutePhrase, ::numericMinutes)
    }

    private val declaration = pattern("^(?:(?:eu )?tenho (?:um(?:a)? )?|(?:minha|meu) )($noun)(?= |$)")
    private val impersonal = pattern("^tem (?:um(?:a)? )?($noun)(?= |$)")
    private val shorthand = pattern("^($noun)(?= |$)")
    private val request = pattern("^(?:me lembr[ae]|lembre-me) (?:de participar |de ir )?d[ao] ($noun)(?= |$)")
    private val errandAction = "(?:(?:ir|passar) (?:ao|no) (?:super)?mercado|(?:ir|passar) (?:ao|no) banco|passar na farm[áa]cia|buscar (?:minha filha|meu filho) na escola)"
    private val errand = pattern("^(?:eu )?(?:(?:devo|preciso|tenho (?:que|de)|vou) ($errandAction)|vou ((?:ao|no) (?:super)?mercado))(?= |$)")
    private val bankPurpose = pattern("(?:,? (?:para )?pagar o aluguel)$")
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
    private val ambiguousDeparture = pattern("^(?:saiam|sair|saiu) ")
    private val work = pattern("(?:(?:depois do|na volta do|ap[óo]s o) (?:trabalho|expediente)|quando (?:eu )?sair do trabalho)(?= |,|$)")
    private val lead = pattern(",? +(?:me (?:avise|avisa|lembre|lembra) +)?(10|11|12|13|14|15|dez|onze|doze|treze|catorze|quatorze|quinze) minutos antes$")
    fun splitLead(text: String): Pair<String, Int?> {
        val match = lead.find(text.trim().trimEnd('.', '!')) ?: return text to null
        val value = match.groupValues[1].lowercase(Locale.ROOT)
        val minutes = value.toIntOrNull() ?: when (value) {
            "dez" -> 10
            "onze" -> 11
            "doze" -> 12
            "treze" -> 13
            "quinze" -> 15
            else -> 14
        }
        return text.trim().substring(0, match.range.first) to minutes
    }
    private val statedDeparture = pattern(",? $departureWords ")

    private class Subject(val kind: Kind, val title: String, val length: Int, val explicitRequest: Boolean = false,
        val participant: String? = null)
    private class Schedule(var day: String?, val spoken: Boolean) {
        var participant: String? = null
        var afterWork = false
        var time: LocalTime? = null
        var colloquialClock = false
        var needsPeriod = false
        var reminderNeedsPeriod = false
        var malformedClock = false

        fun readClock(at: MatchResult, source: Source, allowBare: Boolean = false): Boolean {
            val colloquial = source == Source.INTERACTIVE && isColloquialClock(at, spoken)
            val parsed = parseClock(at, strict = source == Source.ATTRIBUTED, standalone = colloquial && allowBare) ?: return false
            time = parsed
            colloquialClock = colloquial
            needsPeriod = colloquial && at.groups[9] == null && parsed.hour in 1..11
            reminderNeedsPeriod = source == Source.INTERACTIVE && reminderNeedsPeriod(at, parsed, spoken)
            return true
        }
    }

    fun interpret(
        text: String,
        capturedAt: Instant,
        zone: ZoneId,
        source: Source,
        workEndsAt: LocalTime? = null,
        spoken: Boolean = false,
        clarifyPersonalAppointment: Boolean = false,
    ): OrionCommitmentInterpretation {
        val (clean, minutes) = if (source == Source.INTERACTIVE) {
            splitLead(interactivePhrase(text) ?: return Unrecognized)
        } else (clean(text) ?: return Unrecognized) to null
        // ASR can punctuate a pause before the time within one final observation.
        val phraseText = if (source != Source.ATTRIBUTED) clean.replace(pauseBeforeTime, " ") else clean
        val statement = if (source == Source.INTERACTIVE) phraseText else phraseText.replaceFirst(interjection, "")
        val parts = statement.split(correction, limit = 3)
        if (parts.size > 2) return Unrecognized
        val schedule = Schedule(null, spoken)
        var phrase = readPrefix(parts.first(), source, schedule)
        if (source == Source.INTERACTIVE) work.matchAt(phrase, 0)?.let { prefix ->
            schedule.afterWork = true
            phrase = phrase.substring(prefix.value.length).trimStart(',', ' ')
        }
        // A recognizer can put a pause between "reunião" and "duas e meia".
        if (source == Source.INTERACTIVE) phrase = phrase.replaceFirst(personalMeetingPause, "$1 ")
        var subject = subject(phrase, source) ?: return Unrecognized
        if (subject.kind == Kind.BANK && source == Source.INTERACTIVE) bankPurpose.find(phrase)?.let {
            phrase = phrase.substring(0, it.range.first)
            subject = Subject(Kind.BANK_RENT, Kind.BANK_RENT.label, subject.length)
        }
        schedule.participant = subject.participant
        val topic = if (source != Source.ATTRIBUTED && subject.kind == Kind.MEETING)
            meetingTopic.matchAt(phrase, subject.length)?.value.orEmpty() else ""
        val possessive = phrase.startsWith("minha ", true) || phrase.startsWith("meu ", true)
        val strict = source == Source.ATTRIBUTED
        val declaredMeeting = source == Source.INTERACTIVE && subject.kind == Kind.MEETING && declaration.containsMatchIn(phrase)
        if (!readSchedule(phrase.substring(subject.length + topic.length), subject.kind, schedule, possessive, source, declaredMeeting)) return Unrecognized
        // The ambient grant binds only kind, event time and zone. Named commitments need exact user review.
        if (strict && (schedule.day == null || schedule.participant != null)) return Unrecognized

        if (parts.size == 2) {
            if (schedule.time == null) return Unrecognized
            val revised = clockToken.matchEntire(parts.last()) ?: return Unrecognized
            if (!schedule.readClock(revised, source, allowBare = declaredMeeting)) return Unrecognized
        }
        val personalMeeting = declaredMeeting && topic.isEmpty() && schedule.participant == null
        if (schedule.malformedClock && !personalMeeting) return Unrecognized
        val automaticErrand = source == Source.INTERACTIVE && schedule.afterWork && subject.kind in OrionAmbientCommitment.workdayKinds
        val leadMinutes = if (personalMeeting || automaticErrand) minutes ?: 10 else null
        if (minutes != null && leadMinutes == null || schedule.afterWork && subject.kind.advanceNotice) return Unrecognized
        val date = if (personalMeeting && schedule.day == null) null
            else resolveDate(schedule.day, capturedAt.atZone(zone).toLocalDate())
        val title = subject.title + topic + schedule.participant?.let { " com $it" }.orEmpty()
        val time = schedule.time ?: workEndsAt?.takeIf { schedule.afterWork }
        val clarifyPeriod = clarifyPersonalAppointment && schedule.participant == null &&
            (subject.kind == Kind.CONSULTATION || subject.kind == Kind.APPOINTMENT)
        if (time != null && clarifyPeriod && schedule.reminderNeedsPeriod) {
            return NeedsTime(reminderPeriodQuestion(time), subject.kind, title, date, zone, capturedAt,
                subject.explicitRequest, false, null, time, heardClock = true, clarifyPeriod = true)
        }
        if (time != null && personalMeeting && schedule.colloquialClock) {
            return colloquialMeeting(time, schedule.needsPeriod, date, capturedAt, zone, checkNotNull(leadMinutes))
        }
        if (time != null) {
            val commitment = OrionAmbientCommitment.at(subject.kind, title, date, time, zone, capturedAt, subject.explicitRequest, leadMinutes)
            return commitment?.let(::Ready) ?: Unrecognized
        }
        if (source != Source.INTERACTIVE) return Unrecognized
        val question = when {
            schedule.afterWork -> "Que horas você sai do trabalho?"
            subject.kind.advanceNotice -> "Qual é o horário desse compromisso?"
            else -> "A que horas você quer receber esse lembrete?"
        }
        return NeedsTime(question, subject.kind, title, date, zone, capturedAt, subject.explicitRequest, schedule.afterWork, leadMinutes,
            heardClock = schedule.malformedClock, clarifyPeriod = clarifyPeriod)
    }

    private fun colloquialMeeting(time: LocalTime, needsPeriod: Boolean, date: LocalDate?, capturedAt: Instant,
        zone: ZoneId, leadMinutes: Int): OrionCommitmentInterpretation {
        val kind = Kind.MEETING
        val now = capturedAt.atZone(zone).toLocalDateTime()
        val candidates = if (needsPeriod) listOf(time, time.plusHours(12)) else listOf(time)
        fun futureOn(day: LocalDate) = candidates.filter { timeOfDay ->
            val local = day.atTime(timeOfDay)
            val offsets = zone.rules.getValidOffsets(local)
            // During an overlap the second occurrence can still be ahead of us after the first has passed.
            if (offsets.isEmpty()) local > now else offsets.any { local.toInstant(it) > capturedAt }
        }
        var eventDate = date ?: now.toLocalDate()
        var future = futureOn(eventDate)
        if (date == null && future.isEmpty()) {
            eventDate = eventDate.plusDays(1)
            future = futureOn(eventDate)
        }
        val first = future.firstOrNull() ?: return Unrecognized
        if (date != null && future.size > 1) {
            val question = "Sua reunião é às ${CLOCK_DISPLAY.format(first)} ou às ${CLOCK_DISPLAY.format(future.last())}?"
            return NeedsTime(question, kind, kind.label, eventDate, zone, capturedAt, false, false, leadMinutes, first, heardClock = true)
        }
        if (zone.rules.getValidOffsets(eventDate.atTime(first)).size != 1) {
            return NeedsTime(NeedsTime.CLOCK_CHANGE_QUESTION,
                kind, kind.label, eventDate, zone, capturedAt, false, false, leadMinutes, heardClock = true)
        }
        return OrionAmbientCommitment.at(kind, kind.label, eventDate, first, zone, capturedAt, false, leadMinutes)
            ?.let(::Ready) ?: Unrecognized
    }

    /** A fronted date and clock describe the same personal event as a trailing date and clock. */
    private fun readPrefix(text: String, source: Source, schedule: Schedule): String {
        var rest = text
        day.matchAt(rest, 0)?.let {
            schedule.day = it.value
            rest = rest.substring(it.value.length).removePrefix(",").trimStart()
        }
        if (source == Source.ATTRIBUTED) return rest
        val clock = clockToken.matchAt(rest, 0) ?: return rest
        if (!schedule.readClock(clock, source)) return rest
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
        if (source != Source.ATTRIBUTED) {
            meetingVerb.find(phrase)?.let { return Subject(Kind.MEETING, Kind.MEETING.label, it.value.length) }
            agreement.find(phrase)?.let {
                if (fold(it.groupValues[2]) in reserved) return null
                return Subject(Kind.MEETING, Kind.MEETING.label, it.value.length, participant = it.groupValues[1])
            }
            errand.find(phrase)?.let { match ->
                val action = fold(match.groupValues[1])
                val kind = when {
                    action.endsWith("banco") -> Kind.BANK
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

    private fun readSchedule(text: String, kind: Kind, schedule: Schedule, possessive: Boolean, source: Source,
        declaredMeeting: Boolean): Boolean {
        var rest = text.trimStart()
        var allowCopula = possessive
        while (rest.isNotEmpty()) {
            val date = day.matchAt(rest, 0)
            val who = person.matchAt(rest, 0)
            val workEnd = work.matchAt(rest, 0)
            val isVerb = copula.matchAt(rest, 0) ?: rescheduled.takeUnless { source == Source.ATTRIBUTED }?.matchAt(rest, 0)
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
                    if (schedule.time != null || schedule.malformedClock) return false
                    val malformed = if (declaredMeeting && schedule.spoken) malformedDigitalClock(rest) else null
                    if (malformed != null) {
                        schedule.malformedClock = true
                        malformed.value.length
                    } else {
                        val at = clockToken.matchAt(rest, 0) ?: return false
                        if (!schedule.readClock(at, source, allowBare = declaredMeeting)) return false
                        at.value.length
                    }
                }
            }
            rest = rest.substring(length).trimStart()
        }
        return true
    }

    private val approximateTimePrefix = pattern("^por volta (?:das?|de umas?) ")
    private val decimalClockAnswer = pattern("^([àa]s? )([0-9]{1,2}),([0-9]{2})( da (?:manh[ãa]|tarde|noite))?$")
    private val numericClock = pattern("""(?:[àa]s? )?(\d{1,2})[h:](\d{1,2})(?: da (?:manh[ãa]|tarde|noite))?(?= |$)""")

    private fun malformedDigitalClock(text: String): MatchResult? = numericClock.matchAt(text, 0)?.takeIf {
        val (hour, minute) = it.destructured
        minute.length != 2 || hour.toInt() > 23 || minute.toInt() > 59
    }

    fun spokenMeetingClockAnswer(answer: String, date: LocalDate?, now: Instant, zone: ZoneId, lead: Int): OrionCommitmentInterpretation? {
        val clock = clockToken.matchEntire(clean(answer) ?: return null) ?: return null
        if (!isColloquialClock(clock, spoken = true)) return null
        val time = parseClock(clock, strict = false, standalone = true) ?: return null
        return colloquialMeeting(time, clock.groups[9] == null && time.hour in 1..11, date, now, zone, lead)
    }

    class ClockAnswer(val time: LocalTime, val needsPeriod: Boolean)

    fun reminderPeriodQuestion(morning: LocalTime): String =
        "Você quis dizer ${CLOCK_DISPLAY.format(morning)} ou ${CLOCK_DISPLAY.format(morning.plusHours(12))}?"

    fun parseAnswer(answer: String, afterWork: Boolean): LocalTime? = readClockAnswer(answer, afterWork)?.time

    fun readClockAnswer(answer: String, afterWork: Boolean = false, spoken: Boolean = false): ClockAnswer? {
        val phrase = clean(answer) ?: return null
        val time = if (afterWork) phrase.replaceFirst(departure, "") else phrase
        val parts = time.split(correction, limit = 3)
        if (parts.size > 2) return null
        return parts.map { part ->
            // A comma can be a price. Only interpret it as a time after an explicit clock phrase.
            val clockPhrase = part.replaceFirst(approximateTimePrefix, "às ")
            val normalized = decimalClockAnswer.replace(clockPhrase) { match ->
                val (prefix, hour, minute, period) = match.destructured
                "$prefix$hour:$minute$period"
            }
            val at = clockToken.matchEntire(normalized) ?: return null
            val parsed = parseClock(at, strict = false, standalone = true) ?: return null
            ClockAnswer(parsed, reminderNeedsPeriod(at, parsed, spoken))
        }.last()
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
    private val attributedMinutes = setOf("", "meia", "quinze")
    private val hours = listOf("zero", "uma", "duas", "três", "quatro", "cinco", "seis", "sete", "oito", "nove",
        "dez", "onze", "doze", "treze", "catorze", "quinze", "dezesseis", "dezessete", "dezoito", "dezenove",
        "vinte", "vinte e uma", "vinte e duas", "vinte e três")
    private val hourNumbers = hours.mapIndexed { index, hour -> fold(hour) to index }.toMap()
    private val words = hours.asReversed().joinToString("|").replace("três", "tr[eê]s")
    private val minuteNumbers = buildMap {
        val units = listOf("", "um", "dois") + hours.subList(3, 10)
        (units + hours.subList(10, 20)).forEachIndexed { n, word -> if (n > 0) put(fold(word), n) }
        put("quatorze", 14)
        listOf("vinte", "trinta", "quarenta", "cinquenta").forEachIndexed { i, ten ->
            units.forEachIndexed { j, unit -> put(if (j == 0) ten else "$ten e " + fold(unit), (i + 2) * 10 + j) }
        }
    }
    private val minutePhrase = pattern(
        """\b($words|\d{1,2}|meio[- ]dia)( horas?)? e ((?:(?:vinte|trinta|quarenta|cinquenta) e )?[\p{L}]+)(?= |,|$)""",
    )
    private fun numericMinutes(match: MatchResult): String {
        val (hour, unit, minute) = match.destructured
        val value = minuteNumbers[fold(minute)] ?: return match.value
        // "Vinte e três" alone is 23:00. "Vinte horas e três" is 20:03.
        if (hour.equals("vinte", true) && unit.isEmpty() && value == 3) return match.value
        return "$hour$unit e $value"
    }
    private val alternateFourteen = pattern("""\bquatorze\b""")
    private val personalMeetingPause = pattern("""^((?:eu )?tenho (?:uma )?reuni[ãa]o|minha reuni[ãa]o)[,.] +(?=(?:$words|\d{1,2})\b)""")
    private val CLOCK_DISPLAY = DateTimeFormatter.ofPattern("HH:mm")
    private val clockToken = pattern(
        "(?:([àa]s?|ao) )?(?:(meio[- ]dia)|([0-9]{1,2})(?:h([0-9]{2})?|:([0-9]{2}))?|($words))" +
            "( horas?)?(?: e (meia|(?:quinze|trinta|[0-9]{1,2})(?: minutos?)?))?(?: da (manh[ãa]|tarde|noite))?(?= |,|$)",
    )

    /** Locates a possible clock before validating a complete reminder clause. */
    fun startsClockPhrase(text: String) = clockToken.matchAt(text, 0) != null

    private fun isColloquialClock(at: MatchResult, spoken: Boolean): Boolean {
        val (prep, _, digit, _, _, word, unit, minutes, period) = at.destructured
        // STT can render "quatro e meia" as 4h30. A leading zero or an explicit period disambiguates it.
        if (spoken && (at.groups[4] != null || at.groups[5] != null) && !digit.startsWith('0') && digit.toInt() in 1..11) return true
        val spokenHour = word.isNotEmpty() || digit.isNotEmpty() && !isDigitalClock(at)
        // "Duas horas" and "duas horas e meia" can describe the meeting's duration.
        return spokenHour && (period.isNotEmpty() || minutes.isNotEmpty() && (prep.isNotEmpty() || unit.isEmpty()))
    }

    fun choosePeriod(answer: String, morning: LocalTime, spoken: Boolean): LocalTime? {
        val phrase = clean(answer) ?: return null
        val later = morning.plusHours(12)
        return when (fold(phrase)) {
            "manha", "da manha", "de manha", "madrugada", "da madrugada", "de madrugada" -> morning
            "tarde", "da tarde", "de tarde", "noite", "da noite", "de noite" -> later
            else -> {
                val clock = clockToken.matchEntire(phrase.replace(alternateFourteen, "catorze")) ?: return null
                val chosen = parseClock(clock, strict = false, standalone = true) ?: return null
                if (chosen != morning && chosen != later) return null
                // A repeated "2 e meia" leaves the choice open, unlike "02:30" or "quatorze e trinta".
                if (chosen == morning && clock.groups[9] == null && (!isDigitalClock(clock) || isColloquialClock(clock, spoken))) return null
                chosen
            }
        }
    }

    private fun isDigitalClock(match: MatchResult): Boolean {
        val (prep, _, digit, _, afterColon) = match.destructured
        val clock = if (prep.isEmpty()) match.value else match.value.substringAfter(' ')
        return afterColon.isNotEmpty() || digit.isNotEmpty() && clock.startsWith("${digit}h", ignoreCase = true)
    }

    private fun reminderNeedsPeriod(match: MatchResult, time: LocalTime, spoken: Boolean): Boolean =
        time.hour in 1..11 && match.groups[9] == null && (!isDigitalClock(match) || spoken && isColloquialClock(match, true))

    private fun parseClock(match: MatchResult, strict: Boolean, standalone: Boolean): LocalTime? {
        val (prep, noon, digit, afterH, afterColon, word, unit, extra, period) = match.destructured
        val hour = if (noon.isNotEmpty()) {
            if (unit.isNotEmpty() || period.isNotEmpty() || (strict && extra.isNotEmpty())) return null
            LocalTime.NOON.hour
        } else {
            val explicitDigital = isDigitalClock(match)
            val unprefixed = prep.isEmpty() && (standalone || !strict && explicitDigital)
            if (!unprefixed && fold(prep) !in hourPrepositions) return null
            if (strict && period.isEmpty() && unit.isEmpty() && !explicitDigital) return null
            digit.toIntOrNull() ?: hourNumbers[fold(word)] ?: return null
        }
        if ((afterH.isNotEmpty() || afterColon.isNotEmpty()) && (extra.isNotEmpty() || unit.isNotEmpty())) return null
        // Keep the attributed grammar on its qualified clock forms.
        val spokenMinutes = fold(extra)
        if (strict && spokenMinutes !in attributedMinutes) return null
        val minute = when (val spoken = spokenMinutes.substringBefore(' ')) {
            "meia", "trinta" -> 30
            "quinze" -> 15
            "" -> (afterH + afterColon).toIntOrNull() ?: 0
            else -> spoken.toIntOrNull() ?: return null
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
