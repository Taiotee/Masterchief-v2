package com.masterchief.v2.storage

import com.masterchief.v2.storage.CardRules.Kind
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The thinking behind looking after the storage by itself: when there is too little room, what is missed least, what must never go on a card
 * anyone can read, and where a file belongs on it. No Android code, so KeepRulesTest checks it on every build.
 */
internal object KeepRules {
    private val I = RegexOption.IGNORE_CASE
    private const val HOUR = 3_600_000L

    // ---------------------------------------------------------------- when

    /** [critical]: hardly any room left on the phone. [paused]: the full test of the card is half done. */
    fun due(now: Long, last: Long, held: Long, critical: Boolean, paused: Boolean): Boolean =
        now >= held && now - last >= (if (paused) HOUR / 2 else if (critical) 3 * HOUR else 20 * HOUR)

    fun critical(free: Long, total: Long) = free < total / 20

    /** How much the phone fills up a day, from [free] measured once a day ("day number to free bytes"). Clean-ups in between don't count. */
    fun perDay(free: List<Pair<Long, Long>>): Long {
        val s = free.sortedBy { it.first }
        val days = if (s.size < 2) 0 else s.last().first - s.first().first
        if (days < 5) return 0
        return s.zipWithNext { a, b -> max(0L, a.second - b.second) }.sum() / days
    }

    /** What has to go to the card now: nothing while there's room for a week, else enough for a month. */
    fun need(free: Long, total: Long, perDay: Long): Long {
        val floor = min(max(total * 15 / 100, perDay * 7), total / 5)
        val goal = min(max(total / 5, perDay * 30), total * 3 / 10)
        return if (free >= floor) 0 else goal - free
    }

    /** "At this pace the phone is full in about 5 weeks." Blank: no idea yet, or no worry. */
    fun forecast(free: Long, perDay: Long): String {
        if (perDay < 20L shl 20) return ""
        val d = free / perDay
        return when { d > 180 -> ""; d < 2 -> "At this pace the phone is full by tomorrow."; d < 21 -> "At this pace the phone is full in about $d days."; else -> "At this pace the phone is full in about ${d / 7} weeks." }
    }

    // ---------------------------------------------------------------- what

    /** [people]: there is somebody in the picture. [set]: the trip or the set of papers it belongs to. */
    class Item(val rel: String, val kind: Kind, val bytes: Long, val days: Int, val people: Boolean = false, val set: String = "")

    private val PEOPLE = Regex("\\b(?:selfie|smile|baby|child|person|people|crowd|team|bride|wedding|dude|eyelash|hair|skin|pet|dog|cat)\\b", I)
    fun people(shows: String) = PEOPLE.containsMatchIn(shows)

    private fun tier(i: Item) = if (i.kind != Kind.PHOTOS) 0 else if (!i.people) 1 else 2
    private val worth = mapOf(Kind.SCREENSHOTS to 1.0, Kind.DOWNLOADS to 1.0, Kind.VIDEOS to 1.5, Kind.DOCUMENTS to 3.0, Kind.MUSIC to 4.0, Kind.PHOTOS to 4.0)

    /**
     * What goes, the least missed first, until [need] is reached: big and old before small and new, photos after everything else and photos of
     * people last. [back]: how often things of a kind were fetched back; those are worth more to them. New files stay. The photos of one trip and
     * the papers of one set go together, never half of them.
     */
    fun choose(items: List<Item>, need: Long, back: Map<Kind, Int>, critical: Boolean): List<Item> {
        if (need <= 0) return emptyList()
        val out = LinkedHashSet<Item>(); var sum = 0L
        val old = items.filter { it.days >= (if (critical && it.kind != Kind.PHOTOS) 7 else 30) }
        val sets = old.filter { it.set.isNotEmpty() }.groupBy { it.set to (tier(it) == 0) }
        for (i in old.sortedWith(compareBy<Item> { tier(it) }.thenByDescending { ease(it, back) })) {
            if (sum >= need) break
            if (i in out) continue
            // a big video doesn't take its trip's photos along: those stay as long as they can
            val with = if (i.set.isEmpty() || i.kind == Kind.VIDEOS) listOf(i) else sets.getValue(i.set to (tier(i) == 0)).filter { it.kind != Kind.VIDEOS && it !in out }
            out += with; sum += with.sumOf { it.bytes }
        }
        return out.toList()
    }
    private fun ease(i: Item, back: Map<Kind, Int>) = sqrt(i.bytes / 1e6) * (i.days / 90.0).coerceIn(0.1, 8.0) / (worth.getValue(i.kind) * (1 + min(back[i.kind] ?: 0, 5)))

    private val JUNK = setOf("apk", "part", "crdownload", "tmp", "partial", "download", "opdownload")
    fun junk(name: String) = name.substringAfterLast('.', "").lowercase() in JUNK

    // ---------------------------------------------------------------- what never goes

    /** One of these is enough. */
    private val PRIVATE = Regex(
        "\\b(?:passports?|driving licen[cs]e|driver'?s licen[cs]e|national insurance|social security|identity card|id card|residence permit|birth certificate|marriage certificate|" +
            "e?visa|brp|(?:bank|credit card|account|mortgage) statement|statement of account|sort code|account number|iban|payslip|pay slip|p60|p45|tax return|nhs number|medical (?:record|report|certificate)|" +
            "diagnosis|prescription|test results?|passwords?|passcode|recovery (?:phrase|code|key)s?|seed phrase|private key|last will|tenancy agreement|mortgage|council tax|" +
            "amount due|direct debit|utility bill|electricity bill|gas bill|water bill|insurance (?:policy|certificate|schedule))\\b", I)
    /** A card's long number. */
    private val CARD_NO = Regex("(?<!\\d)(?:\\d{4}[ -]){3}\\d{4}(?!\\d)")
    private val LETTER = Regex("\\bdear (?:mr|mrs|miss|ms|mx|dr|sir|madam|customer|[a-z]+)\\b[\\s\\S]{40,}\\b(?:yours (?:sincerely|faithfully)|kind regards|regards)\\b", I)
    private val NAME = Regex("\\b(?:statement|passport|licen[cs]e|visa|payslip|invoice|bill|contract|agreement|certificate|p60|p45|password|bank|tax|medical|insurance|id)\\b", I)

    /** Letters, bills, bank papers, IDs: whoever takes the card out could read them, so they stay on the phone. */
    fun private(name: String, text: String): Boolean {
        val t = text.take(20_000)
        return NAME.containsMatchIn(name.substringBeforeLast('.').replace(Regex("[_\\-.()]+"), " ")) || PRIVATE.containsMatchIn(t) || CARD_NO.containsMatchIn(t) || LETTER.containsMatchIn(t)
    }

    // ---------------------------------------------------------------- where it belongs

    private val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
    private val DATE = Regex("(?<!\\d)(20[0-4]\\d)[-_.]?(0[1-9]|1[0-2])[-_.]?(?:0[1-9]|[12]\\d|3[01])(?!\\d{1,3}(?!\\d))")

    /** Year and month: from the name if a camera wrote it there, else as given. */
    fun month(name: String, year: Int, month: Int): Pair<Int, Int> = DATE.find(name)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() } ?: (year to month)

    private val TOPICS = listOf(
        "Study" to "exams?|lecture|lesson|course(?:work)?|assignment|syllabus|module|student|university|revision|chapter|quiz|dissertation|tutor|learning",
        "Work" to "cv|curriculum vitae|resume|employer|interview|job|rota|shift|vacancy|meeting|agenda|minutes|project|training|policy|colleagues?",
        "Travel" to "flight|boarding|booking|itinerary|hotel|reservation|train|ticket|airport|check-?in|departure|passenger",
        "Shopping" to "receipt|order|purchase|delivery|refund|warranty|total paid|vat|item",
        "Manuals" to "manual|user guide|instructions|installation|troubleshooting|safety information|specifications?|setup",
        "Recipes" to "recipe|ingredients|tablespoons?|teaspoons?|oven|tbsp|tsp|preheat",
    ).map { (n, r) -> n to Regex("\\b(?:$r)\\b", I) }

    /** What a document is about, by its name (counts most) and its words. "Other": can't tell, which is better than a wrong folder. */
    fun topic(name: String, text: String): String = topic(listOf(name to text))

    /** What several papers that belong together are about. */
    fun topic(papers: List<Pair<String, String>>): String {
        val s = TOPICS.map { (topic, r) -> topic to papers.sumOf { (name, text) ->
            r.findAll(name.substringBeforeLast('.').replace(Regex("[_\\-.]+"), " ")).count() * 3 + r.findAll(text.take(8_000)).map { it.value.lowercase() }.distinct().count()
        } }.sortedByDescending { it.second }
        return if (s[0].second >= 2 && s[0].second > s[1].second) s[0].first else "Other"
    }

    // ---------------------------------------------------------------- what belongs together

    private val FILLER = setOf("final", "copy", "draft", "version", "new", "updated", "update", "scan", "scanned", "doc", "document", "file", "img", "the", "and", "for", "from", "with", "part", "page", "download", "whatsapp", "untitled")
    private fun words(name: String) = name.substringBeforeLast('.').lowercase().split(Regex("[^\\p{L}]+")).filter { it.length >= 3 && it !in FILLER }

    /**
     * Papers that go together by their names, with the name of their folder: "Biology module 1 notes", "Biology module 2 slides" → "Biology module";
     * "Report v1", "Report final" → "Report".
     */
    fun sets(names: Collection<String>): Map<String, String> {
        val w = names.distinct().associateWith { words(it) }
        val out = HashMap<String, String>()
        fun title(l: List<String>) = l.take(5).joinToString(" ").replaceFirstChar { it.uppercase() }
        w.entries.filter { it.value.size >= 2 }.groupBy { it.value.take(2) }.filter { it.value.size >= 3 }.values.forEach { g ->
            var n = g.minOf { it.value.size }
            while (g.any { it.value.take(n) != g[0].value.take(n) }) n--
            g.forEach { out[it.key] = title(g[0].value.take(n)) }
        }
        w.entries.filter { it.key !in out && it.value.joinToString("").length >= 4 }.groupBy { it.value }.filter { it.value.size >= 2 }.forEach { (l, g) -> g.forEach { out[it.key] = title(l) } }
        return out
    }

    /** One photo: when, and where from the smallest place to the country. */
    class Shot(val t: Long, val place: List<String>)
    /** A trip or a big day. Everything taken from [from] to [to] belongs to it. */
    class Event(val from: Long, val to: Long, val folder: String)
    private const val DAY = 24 * HOUR

    /**
     * Trips and outings: a dozen photos or more somewhere that isn't where they usually are; and days with very many photos. Named after the
     * place, if it's known.
     */
    fun events(shots: List<Shot>, zone: ZoneId = ZoneId.systemDefault()): List<Event> {
        fun day(t: Long): LocalDate = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
        fun at(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
        fun event(from: Long, to: Long, name: String) = Event(at(day(from)), at(day(to).plusDays(1)) - 1, "${day(from).year}/${day(from)}" + (if (name.isEmpty()) "" else " $name"))
        val out = ArrayList<Event>()
        val placed = shots.filter { it.place.isNotEmpty() }.sortedBy { it.t }
        if (placed.size >= 20) {
            val often = placed.flatMap { it.place.distinct() }.groupingBy { it }.eachCount()
            class Run(val name: String, val from: Long, val to: Long, val n: Int, val depth: Int)
            val runs = ArrayList<Run>()
            for ((name, n) in often) {
                if (n < 12 || n * 100 > placed.size * 35 || name.count { it.isLetter() } < 3 || name.first().isDigit()) continue
                val there = placed.filter { name in it.place }
                var a = 0
                for (i in 1..there.size) if (i == there.size || there[i].t - there[i - 1].t > 3 * DAY) {
                    if (i - a >= 12 && there[i - 1].t - there[a].t < 22 * DAY) runs += Run(name, there[a].t, there[i - 1].t, i - a, there[a].place.indexOf(name))
                    a = i
                }
            }
            // the place that covers most of it, and of those the most exact one
            for (r in runs.sortedWith(compareByDescending<Run> { it.n }.thenBy { it.depth })) {
                val e = event(r.from, r.to, r.name.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().take(40))
                if (out.none { it.from <= e.to && e.from <= it.to }) out += e
            }
        }
        shots.groupBy { day(it.t) }.filter { it.value.size >= 25 }.keys.forEach { d -> val e = event(at(d), at(d), ""); if (out.none { it.from <= e.to && e.from <= it.to }) out += e }
        return out.sortedBy { it.from }
    }

    fun event(events: List<Event>, t: Long): String = events.firstOrNull { t in it.from..it.to }?.folder.orEmpty()

    private val PICTURE = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "dng")
    private val FILM = setOf("mp4", "mkv", "mov", "3gp", "avi", "webm", "m4v")
    private val SOUND = setOf("mp3", "m4a", "aac", "wav", "ogg", "opus", "flac", "amr")
    private val BOOK = setOf("epub", "mobi", "azw3", "fb2")
    private val PAPER = setOf("pdf", "doc", "docx", "odt", "rtf", "txt", "xls", "xlsx", "csv", "ppt", "pptx", "ods", "odp", "md")
    private val PACKED = setOf("zip", "rar", "7z", "tar", "gz")
    /** Folders the phone makes itself; anything else is the user's own order, or an app's, and is kept. */
    private val PLAIN = setOf("camera", "100andro", "100media", "")

    fun paper(name: String) = name.substringAfterLast('.', "").lowercase() in PAPER
    /** The user keeps these papers in a folder of their own. */
    fun ownFolder(rel: String) = rel.count { it == '/' } > 1

    /**
     * The folder and name on the card for [rel] on the phone. [year], [month]: when it was taken or made. [event]: the trip it belongs to.
     * [paper]: for documents, what they are about and the set they belong to.
     */
    fun file(rel: String, kind: Kind, year: Int, month: Int, event: String = "", paper: String = "Other"): String {
        val name = rel.substringAfterLast('/')
        val own = rel.substringAfter('/').substringBeforeLast('/', "")            // below DCIM, Pictures, Download, Documents…
        val (y, m) = month(name, year, month)
        val ext = name.substringAfterLast('.', "").lowercase()
        val dir = when (kind) {
            Kind.SCREENSHOTS -> "Screenshots/$y"
            // photos and videos of the same days are kept together
            Kind.PHOTOS, Kind.VIDEOS -> if (own.lowercase().substringBefore('/') !in PLAIN) "Photos/Albums/$own" else "Photos/" + event.ifEmpty { "$y/$y-${m.toString().padStart(2, '0')} ${MONTHS[m - 1]}" }
            Kind.MUSIC -> if (own.isEmpty()) "Music" else "Music/$own"
            Kind.DOCUMENTS -> if (own.isNotEmpty()) "Documents/$own" else if (ext in BOOK) "Documents/Books" else "Documents/$paper"
            Kind.DOWNLOADS -> when {
                own.isNotEmpty() -> "Downloads/$own"
                ext in PICTURE || ext in FILM -> "Photos/Downloaded/$y"
                ext in SOUND -> "Music/Downloaded"
                ext in BOOK -> "Documents/Books"
                ext in PAPER -> "Documents/$paper"
                ext in PACKED -> "Downloads/Zip files"
                else -> "Downloads/Other"
            }
        }
        return "$dir/$name"
    }

    /** What a file on the card is, by the folders above. Null: the user's or an app's own, not filed by Spartan. */
    fun filed(rel: String): Kind? = if (rel.split('/').any { it.startsWith(".") }) null else when (rel.substringBefore('/', "")) {
        "Photos" -> if (rel.substringAfterLast('.').lowercase() in FILM) Kind.VIDEOS else Kind.PHOTOS; "Screenshots" -> Kind.SCREENSHOTS; "Music" -> Kind.MUSIC; "Documents" -> Kind.DOCUMENTS; "Downloads" -> Kind.DOWNLOADS
        else -> CardRules.kind(rel)
    }

    /** Where a file goes on the phone when it isn't known any more where it came from. */
    fun home(rel: String): String {
        val rest = rel.substringAfter('/')
        return when (rel.substringBefore('/', "")) {
            "Photos" -> (if (rel.substringAfterLast('.').lowercase() in FILM) "Movies/" else "Pictures/") + rest.removePrefix("Albums/")
            "Screenshots" -> "Pictures/Screenshots/" + rest.substringAfterLast('/'); "Downloads" -> "Download/$rest"
            else -> rel
        }
    }
}
