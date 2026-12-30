package kr.forgewar.app

import android.content.Context
import org.json.JSONObject
import java.security.SecureRandom

/** The last scanned or typed amounts, this phone's nickname in the table, and the key that owns that row. */
internal object Resources {
    /** Keys match the server. The prices are always for five skills, one mount and one egg. */
    enum class Field(val key: String, val label: String, val icon: Int, val limit: Long = 1_000_000_000) {
        SKILL("skillTicket", "스킬 티켓", R.drawable.g_ticket),
        SKILL_COST("skillCost", "스킬 5회 비용", R.drawable.g_ticket, 100_000),
        MOUNT("mountKey", "태엽", R.drawable.g_mount),
        MOUNT_COST("mountCost", "탈것 1회 비용", R.drawable.g_mount, 100_000),
        PET_MERGE("petMerge", "합칠 펫과 알", R.drawable.g_pet, 100_000),
        MOUNT_MERGE("mountMerge", "합칠 탈것", R.drawable.g_shoe, 100_000),
        EGG("eggShell", "알껍질", R.drawable.g_egg),
        EGG_COST("eggCost", "알 1회 비용", R.drawable.g_egg, 100_000),
        POTION("greenPotion", "녹색 물약", R.drawable.g_potion),
        MOUNT_EXTRA("mountExtra", "추가 탈것 소환 %", R.drawable.g_mount, 100),
        MOUNT_SAVE("mountDiscount", "탈것 비용 할인 %", R.drawable.g_mount, 90),
        EGG_EXTRA("eggExtra", "추가 알 소환 %", R.drawable.g_egg, 100),
        SKILL_SAVE("skillDiscount", "스킬 비용 할인 %", R.drawable.g_ticket, 90);

        /** Prices divide the amount, so zero is not a price. */
        val low get() = if (this == SKILL_COST || this == MOUNT_COST || this == EGG_COST) 1L else 0L
    }

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("resource", Context.MODE_PRIVATE)

    /** Goes up with every change made by the scanner, so an open form knows when to reload. */
    @Volatile var version = 0
        private set

    fun name(c: Context): String = prefs(c).getString("name", "").orEmpty()
    fun saveName(c: Context, name: String) = prefs(c).edit().putString("name", name.trim()).apply()

    /** A scanned nickname only fills an empty box. The table locks a row to its name, so a misread must not change it. */
    fun foundName(c: Context, name: String) {
        if (name(c).isNotEmpty()) return
        saveName(c, name)
        version++
    }

    @Synchronized
    fun key(c: Context): String = prefs(c).getString("key", null) ?: ByteArray(24).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }.also { prefs(c).edit().putString("key", it).apply() }

    @Synchronized
    fun values(c: Context): Map<Field, Long> {
        val saved = runCatching { JSONObject(prefs(c).getString("values", "{}").orEmpty()) }.getOrDefault(JSONObject())
        return Field.entries.filter { saved.has(it.key) }.associateWith { saved.getLong(it.key) }
    }

    /** Fields read or typed since the last upload. */
    private fun pending(c: Context): Set<String> = prefs(c).getStringSet("pending", null).orEmpty().toSet()

    /** A new nickname means a new row, so everything has to go up again. */
    @Synchronized
    fun waiting(c: Context) = values(c).isNotEmpty() && (pending(c).isNotEmpty() || prefs(c).getString("sentName", "") != name(c))

    @Volatile var sending = false
        private set

    private val gate = Any()

    /**
     * Overwrites this nickname's row with the new numbers. [done] gets a message on the calling thread
     * unless there was nothing to send. True means the table has everything. One upload runs at a time.
     */
    fun upload(c: Context, done: (String) -> Unit): Boolean = synchronized(gate) {
        val name = name(c)
        val (all, fields) = synchronized(this) { values(c) to pending(c) }
        if (all.isEmpty()) return true
        if (name.isEmpty()) {
            done("닉네임을 적으면 재화표에 올릴 수 있습니다.")
            return false
        }
        val whole = prefs(c).getString("sentName", "") != name
        val part = if (whole) all else all.filterKeys { it.key in fields }
        if (part.isEmpty()) return true
        sending = true
        var sent = false
        val message = try {
            GuildSession.call(c, "/api/resources", JSONObject().put("name", name).put("key", key(c)).put("values", json(part)))
            synchronized(this) {
                // A number changed meanwhile stays waiting.
                val now = values(c)
                val left = pending(c).filterTo(HashSet()) { key -> now.entries.any { it.key.key == key && part[it.key] != it.value } }
                prefs(c).edit().putString("sentName", name).putStringSet("pending", left).apply()
            }
            sent = true
            "${name}의 재화표를 새 숫자로 바꿨습니다."
        } catch (e: Exception) {
            if (e is java.io.IOException) "서버에 연결하지 못했습니다. 앱에서 다시 올려 주세요." else e.message ?: "재화표에 올리지 못했습니다."
        } finally {
            sending = false
        }
        done(message)
        return sent
    }

    @Synchronized
    fun save(c: Context, values: Map<Field, Long>) {
        val old = values(c)
        val changed = values.filter { (field, value) -> old[field] != value }.keys.map { it.key }
        val out = JSONObject()
        values.forEach { (field, value) -> out.put(field.key, value) }
        prefs(c).edit().putString("values", out.toString()).putStringSet("pending", pending(c) + changed).apply()
    }

    @Synchronized
    fun add(c: Context, found: Map<Field, Long>) {
        val old = values(c)
        // Scanned again counts as news, so the table shows when the numbers were last checked.
        prefs(c).edit().putStringSet("pending", pending(c) + found.keys.map { it.key }).apply()
        if (found.all { (field, value) -> old[field] == value }) return
        save(c, old + found)
        version++
    }

    /** Whose summon level is read, by the key it is stored under. */
    val RANKS = linkedMapOf(ResourceReader.Screen.SKILL to "스킬", ResourceReader.Screen.PET to "펫", ResourceReader.Screen.MOUNT to "탈것")

    /** Level zero stands for the highest one, which the game shows without a number. Ranks stay on this phone. */
    @Synchronized
    fun addRank(c: Context, screen: ResourceReader.Screen, rank: ResourceReader.Rank) {
        if (screen !in RANKS || ranks(c)[screen] == rank) return
        prefs(c).edit().putString("rank$screen", "${rank.level ?: 0}/${rank.stars}").apply()
        version++
    }

    @Synchronized
    fun ranks(c: Context): Map<ResourceReader.Screen, ResourceReader.Rank> {
        val out = LinkedHashMap<ResourceReader.Screen, ResourceReader.Rank>()
        for (screen in RANKS.keys) {
            val part = prefs(c).getString("rank$screen", "").orEmpty().split("/").mapNotNull { it.toIntOrNull() }
            if (part.size == 2) out[screen] = ResourceReader.Rank(part[0].takeIf { it > 0 }, part[1])
        }
        return out
    }

    fun json(values: Map<Field, Long>) = JSONObject().apply {
        values.forEach { (field, value) -> put(field.key, value) }
        if (Field.SKILL_COST in values) put("skillCount", 5)
        if (Field.MOUNT_COST in values) put("mountCount", 1)
        if (Field.EGG_COST in values) put("eggCount", 1)
    }

    /** Turns a reading of one screen into table values. */
    fun convert(read: Map<String, Long>): Map<Field, Long> {
        val out = LinkedHashMap<Field, Long>()
        for (field in Field.entries) read[field.key]?.let { out[field] = it }
        fun price(field: Field, count: String, unit: Long) {
            val cost = out[field] ?: return
            out[field] = Math.round(cost * unit / (read[count] ?: unit).toDouble())
        }
        price(Field.SKILL_COST, "skillCount", 5)
        price(Field.MOUNT_COST, "mountCount", 1)
        price(Field.EGG_COST, "eggCount", 1)
        return out
    }

    /** Accepts 26100, 26,100 and 26.1k. An empty text is null and a wrong one is -1. */
    fun parse(text: String): Long? {
        val clean = text.trim().lowercase().replace(",", "")
        if (clean.isEmpty()) return null
        val match = Regex("(\\d{1,10})(?:\\.(\\d{1,3}))?([km]?)").matchEntire(clean) ?: return -1
        val (whole, part, unit) = match.destructured
        if (part.isNotEmpty() && unit.isEmpty()) return -1
        val scale = when (unit) { "k" -> 1_000L; "m" -> 1_000_000L; else -> 1L }
        return whole.toLong() * scale + part.padEnd(3, '0').toLong() * scale / 1000
    }

    private val BONUSES = mapOf(
        "추가탈것소환기회" to Field.MOUNT_EXTRA,
        "탈것소환비용" to Field.MOUNT_SAVE,
        "추가알소환기회" to Field.EGG_EXTRA,
        "스킬소환비용" to Field.SKILL_SAVE
    )

    /** The four useful rows of a total bonus list. One misread letter in a label is forgiven; they differ by more. */
    fun bonuses(rows: List<String>): Map<Field, Long> {
        val out = LinkedHashMap<Field, Long>()
        for (row in rows) {
            val text = row.filterNot { it.isWhitespace() }
            val match = Regex("([가-힣]{4,10})[^가-힣\\d]{0,2}(\\d{1,3})(?:[.,]\\d)?%").matchEntire(text) ?: continue
            val field = BONUSES.entries.firstOrNull { distance(it.key, match.groupValues[1]) <= 1 }?.value ?: continue
            match.groupValues[2].toLong().takeIf { it <= field.limit }?.let { out[field] = it }
        }
        return out
    }

    private fun distance(a: String, b: String): Int {
        var last = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val next = IntArray(b.length + 1)
            next[0] = i
            for (j in 1..b.length)
                next[j] = minOf(last[j] + 1, next[j - 1] + 1, last[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            last = next
        }
        return last[b.length]
    }

    /** A nickname as the game shows it, or null when the text cannot be one. */
    fun nickname(lines: List<String>): String? =
        lines.joinToString(" ").trim().replace(Regex("\\s+"), " ").takeIf { it.length in 1..20 && it.any(Char::isLetterOrDigit) }
}
