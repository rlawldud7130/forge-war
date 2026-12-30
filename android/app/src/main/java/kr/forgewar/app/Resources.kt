package kr.forgewar.app

import android.content.Context
import org.json.JSONObject
import java.security.SecureRandom

/** The last scanned or typed amounts, this phone's nickname in the table, and the key that owns that row. */
internal object Resources {
    /** Keys match the server. The prices are always for five skills and for one mount. */
    enum class Field(val key: String, val label: String, val icon: Int, val limit: Long = 1_000_000_000) {
        SKILL("skillTicket", "스킬 티켓", R.drawable.g_ticket),
        SKILL_COST("skillCost", "스킬 5회 비용", R.drawable.g_ticket, 100_000),
        MOUNT("mountKey", "태엽", R.drawable.g_mount),
        MOUNT_COST("mountCost", "탈것 1회 비용", R.drawable.g_mount, 100_000),
        MOUNT_EXTRA("mountExtra", "추가 탈것 소환 %", R.drawable.g_mount, 100),
        PET_MERGE("petMerge", "합칠 펫과 알", R.drawable.g_pet, 100_000),
        MOUNT_MERGE("mountMerge", "합칠 탈것", R.drawable.g_shoe, 100_000),
        EGG("eggShell", "알껍질", R.drawable.g_egg),
        POTION("greenPotion", "녹색 물약", R.drawable.g_potion)
    }

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("resource", Context.MODE_PRIVATE)

    /** Goes up with every change made by the scanner, so an open form knows when to reload. */
    @Volatile var version = 0
        private set

    fun name(c: Context): String = prefs(c).getString("name", "").orEmpty()
    fun saveName(c: Context, name: String) = prefs(c).edit().putString("name", name.trim()).apply()

    @Synchronized
    fun key(c: Context): String = prefs(c).getString("key", null) ?: ByteArray(24).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }.also { prefs(c).edit().putString("key", it).apply() }

    @Synchronized
    fun values(c: Context): Map<Field, Long> {
        val saved = runCatching { JSONObject(prefs(c).getString("values", "{}").orEmpty()) }.getOrDefault(JSONObject())
        return Field.entries.filter { saved.has(it.key) }.associateWith { saved.getLong(it.key) }
    }

    @Synchronized
    fun save(c: Context, values: Map<Field, Long>) {
        val out = JSONObject()
        values.forEach { (field, value) -> out.put(field.key, value) }
        prefs(c).edit().putString("values", out.toString()).apply()
    }

    @Synchronized
    fun add(c: Context, found: Map<Field, Long>) {
        val old = values(c)
        if (found.all { (field, value) -> old[field] == value }) return
        save(c, old + found)
        version++
    }

    fun json(values: Map<Field, Long>) = JSONObject().apply {
        values.forEach { (field, value) -> put(field.key, value) }
        if (Field.SKILL_COST in values) put("skillCount", 5)
        if (Field.MOUNT_COST in values) put("mountCount", 1)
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

    /** Extra mounts per summon, from the lines of the total bonus list. */
    fun mountExtra(lines: List<String>): Long? = lines.firstNotNullOfOrNull { line ->
        Regex("추가탈것소환기회\\D{0,3}(\\d{1,3})%").find(line.filterNot { it.isWhitespace() })?.groupValues?.get(1)?.toLong()?.takeIf { it in 0..100 }
    }
}
