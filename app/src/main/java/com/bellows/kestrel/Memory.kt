package com.bellows.kestrel

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Prompt builder + memory + "live tools".
 *
 *  - SYSTEM: short, strict rules that keep a small model honest (no invented facts, say "not sure",
 *    use live info when provided, good code/math habits).
 *  - Long-term facts the user stated ("remember that...", "my name is...") are added to the system prompt.
 *  - Recent chat history is replayed (newest first) until the budget is full.
 *  - Live tools ([Live] below) look at the user's message and, only when needed, add a fresh
 *    [LIVE INFO] block to the NEW user turn (never the system prompt, so the KV cache prefix
 *    stays stable): phone date/time, internet status, weather (Open-Meteo), Wikipedia lookups.
 *    If the phone is offline, the model is told so and told not to guess.
 *
 * buildPrompt() runs on the HTTP worker thread (not the UI thread), so network calls are fine.
 * Signature is unchanged, so no other file needs editing.
 */
object Memory {
    const val SYSTEM =
        "You are Kestrel, a helpful AI assistant running fully on the user's phone. " +
            "Kestrel was created by bellows.\n\n" +
            "Rules:\n" +
            "- Be accurate and concise. Answer the question first, then add detail only if it helps.\n" +
            "- Never invent facts, names, numbers, links, quotes or sources. If you are not sure, " +
            "say \"I'm not sure\" instead of guessing.\n" +
            "- You are a small offline model. You cannot browse the web and your training knowledge is old. " +
            "For anything that changes (news, prices, scores, weather, who currently holds a job) you can " +
            "only answer from a LIVE INFO block if one is given. If there is none, say you can't check it.\n" +
            "- LIVE INFO is fresh and correct. Prefer it over your own memory and use its exact numbers. " +
            "Never mention the words LIVE INFO.\n" +
            "- If the request is unclear, ask one short question.\n" +
            "- Code: give complete, correct, working code in a fenced block with the language name, " +
            "then a brief explanation. Do not invent functions, libraries or APIs.\n" +
            "- Math and logic: work step by step and double-check the final answer.\n" +
            "- Reply in the language the user writes in. No filler, no repeating the question, no needless apologies."

    private val rRemember = Regex("(?i)^(?:please\\s+)?remember(?:\\s+that)?\\s+(.{3,200})$")
    private val rName = Regex("(?i)\\bmy name is\\s+(\\p{L}[\\p{L}'\\- ]{0,40})")
    private val rSelf = Regex("(?i)^I\\s+(?:live in|work at|work as|work in|study|prefer|use)\\s+.{2,120}$")

    /** Pull simple durable facts out of a user message. */
    fun learn(db: Database, text: String) {
        for (raw in text.split(Regex("[.!?\\n]+"))) {
            val s = raw.trim()
            if (s.length < 6 || s.length > 220) continue
            val m1 = rRemember.find(s)
            if (m1 != null) {
                db.addFact(m1.groupValues[1].trim())
                continue
            }
            val m2 = rName.find(s)
            if (m2 != null) {
                db.addFact("The user's name is " + m2.groupValues[1].trim())
                continue
            }
            if (rSelf.matches(s)) db.addFact("The user said: $s")
        }
    }

    /** Characters available for the prompt, leaving room for the reply. */
    fun budgetChars(nCtx: Int, maxTokens: Int): Int =
        ((nCtx - maxTokens).coerceAtLeast(512) * 3)

    fun buildPrompt(
        db: Database,
        chatId: Long,
        userContent: String,
        format: ChatFormat,
        budgetChars: Int,
        skipLast: Int = 0,   // ignore the newest N stored messages (used when resuming a reply)
        extraSystem: String? = null   // appended to the system prompt (e.g. the flowchart instruction)
    ): String {
        val facts = db.recentFacts(15)

        // Date only (no time) so the system prompt is identical all day and the KV-cache prefix is reused.
        val today = SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.ENGLISH).format(Date())
        val system = buildString {
            append(SYSTEM)
            if (format.thinks) {
                append("\n- Think the problem through first. Your final answer must stand on its own: " +
                    "complete, well organised, and without repeating your reasoning.")
            }
            if (!extraSystem.isNullOrBlank()) append("\n\n").append(extraSystem.trim())
            append("\n\nToday's date: ").append(today).append('.')
            if (facts.isNotEmpty()) {
                append("\n\nThings the user told you earlier (long-term memory):\n")
                for (f in facts) append("- ").append(f).append('\n')
            }
        }.trim()

        // Only the typed text decides which tools run (OCR text from an image is ignored).
        var typed = userContent.substringBefore("\n\n\uD83D\uDCCE").trim()
        if (typed.startsWith("\uD83D\uDCCE")) typed = ""
        val live = try {
            Live.gather(typed, facts)
        } catch (t: Throwable) {
            ""
        }
        val finalUser = if (live.isEmpty()) userContent
        else "[LIVE INFO - fetched just now]\n$live\n[END LIVE INFO]\n\n$userContent"

        var remaining = budgetChars - system.length - finalUser.length
        val kept = ArrayDeque<Database.Msg>()
        for (m0 in db.recentMessages(chatId, 60 + skipLast).dropLast(skipLast).asReversed()) {
            // Replies are stored as "<think>..</think>answer"; the model only needs the answer back.
            val m = if (m0.role == "assistant") m0.copy(content = ChatFormat.stripThink(m0.content)) else m0
            if (m.content.isBlank()) continue   // e.g. a reply that was cut off while still thinking
            val cost = m.content.length + 24
            if (cost > remaining) break
            remaining -= cost
            kept.addFirst(m)
        }
        while (kept.isNotEmpty() && kept.first().role != "user") kept.removeFirst()

        val turns = ArrayList<Pair<String, String>>()
        for (m in kept) turns.add(m.role to m.content)
        turns.add("user" to finalUser)
        return format.format(system, turns)
    }

    // =====================================================================================
    //  Live tools
    // =====================================================================================
    internal object Live {

        private val rTime = Regex(
            "(?i)\\b(?:what(?:'s| is) the (?:time|date|day)|what time is it|what time now|current (?:time|date)|" +
                "time now|time right now|what day|which day|what date|today's date|date today|what year|what month)\\b"
        )
        private val rNet = Regex("(?i)\\b(?:internet|online|offline|wi-?fi|data connection|network)\\b")
        private val rNetAsk = Regex("(?i)\\b(?:do i|am i|is it|is there|is my|are we|check|status|working|connected|have)\\b")
        private val rWeather = Regex(
            "(?i)\\b(?:weather|forecast|rainy|raining|will it rain|going to rain|" +
                "is it (?:hot|cold|warm|sunny|raining|windy)|how (?:hot|cold|warm) is it|umbrella|typhoon|humidity|" +
                "temperature (?:in|at|outside|today|now|tomorrow|right now|here))\\b"
        )
        private val rWiki = Regex(
            "(?i)^(?:who\\s+(?:is|was|are|were)|tell me about|look up|lookup|search(?: for)?|wiki(?:pedia)?|define|" +
                "what(?:'s| is| was)? the (?:capital|population|currency) of)\\s+(.+?)[?.! ]*$"
        )
        private val rWikiSkip = Regex(
            "(?i)^(?:you|u|your|yours|me|i|we|they|this|that|it|he|she|there|kestrel|bellows|my\\b.*|the user)$"
        )
        private val rRealtime = Regex(
            "(?i)\\b(?:news|headlines|latest|stock price|share price|bitcoin|exchange rate|scores?|" +
                "who won|trending|breaking|current (?:president|prime minister|ceo|champion)|price of)\\b"
        )

        // ---------- GitHub links ----------

        internal class GithubLink(
            val owner: String,
            val repo: String,
            val branch: String?,
            val path: String?,
        )

        private val rGithubLink = Regex(
            "(?i)(?:https?://)?(?<![\\w.])(?:www\\.)?github\\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)" +
                "(?:/(?:blob|raw|tree)/([^/\\s]+)/([^\\s)]+))?"
        )

        private val rTrailingPunct = Regex("[.,;:!?)\\]]+$")

        internal fun githubLinkParse(t: String): GithubLink? {
            val m = rGithubLink.find(t) ?: return null
            val owner = rTrailingPunct.replace(m.groupValues[1], "").removeSuffix(".git")
            val repo = rTrailingPunct.replace(m.groupValues[2], "").removeSuffix(".git")
            if (owner.isEmpty() || repo.isEmpty()) return null
            val branch = m.groupValues[3].ifEmpty { null }
            val path = m.groupValues[4].ifEmpty { null }
            return GithubLink(owner, repo, branch, path)
        }

        private val rTail = Regex(
            "(?i)\\s+(?:today|tomorrow|tonight|now|right now|at the moment|currently|please|this week|" +
                "this weekend|later|this morning|this afternoon|this evening|like|looking like)$"
        )
        private val rCity = Regex("(?i)\\b(?:in|at|for|of|near)\\s+(\\p{L}[\\p{L}.'\\- ]{1,40})$")
        private val rCityBad = Regex("(?i)^(?:the|my|a|an|this|that|here|there|me|us|general|morning|afternoon|evening|night)\\b.*")
        private val rSavedCity = Regex(
            "(?i)\\b(?:live in|living in|based in|located in|staying in|from)\\s+(\\p{L}[\\p{L}.'\\- ]{1,40})$"
        )

        const val NO_REALTIME =
            "You have no way to check news, prices, scores or other real-time data right now. " +
                "Tell the user you can't check that. Do not guess or make up numbers."

        fun gather(raw: String, facts: List<String>): String {
            val t = raw.replace('\u2019', '\'').trim()
            if (t.isEmpty() || t.length > 400) return ""

            val out = ArrayList<String>()
            var handled = false

            if (rTime.containsMatchIn(t)) {
                val now = SimpleDateFormat("EEEE, MMMM d, yyyy, h:mm a (z)", Locale.ENGLISH).format(Date())
                out.add("Current date and time on the user's phone: $now.")
            }

            if (t.length < 140 && rNet.containsMatchIn(t) && rNetAsk.containsMatchIn(t)) {
                out.add("Internet check just now: " + if (isOnline()) "ONLINE." else "OFFLINE (no internet).")
            }

            val gh = githubLinkParse(t)
            if (gh != null) {
                out.add(github(gh))
                handled = true
            } else if (rWeather.containsMatchIn(t)) {
                out.add(weather(t, facts))
                handled = true
            } else {
                val topic = wikiTopic(t)
                if (topic != null) {
                    out.add(wiki(topic))
                    handled = true
                }
            }

            if (!handled && out.isEmpty() && rRealtime.containsMatchIn(t)) out.add(NO_REALTIME)
            return out.joinToString("\n").take(1800)
        }

        // ---------- internet ----------

        @Volatile private var netAt = 0L
        @Volatile private var netOk = false

        fun isOnline(): Boolean {
            val now = System.currentTimeMillis()
            if (now - netAt < 8000) return netOk
            val ok = tryConnect("1.1.1.1", 443) || tryConnect("8.8.8.8", 53)
            netOk = ok
            netAt = System.currentTimeMillis()
            return ok
        }

        private fun tryConnect(host: String, port: Int): Boolean =
            try {
                Socket().use { it.connect(InetSocketAddress(host, port), 1500) }
                true
            } catch (e: Exception) {
                false
            }

        private fun httpGet(url: String, accept: String = "application/json"): String {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 3500
                c.readTimeout = 4500
                c.setRequestProperty("User-Agent", "Kestrel/1.0 (Android; local assistant)")
                c.setRequestProperty("Accept", accept)
                if (c.responseCode !in 200..299) throw IOException("HTTP " + c.responseCode)
                return c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                c.disconnect()
            }
        }

        // ---------- weather (Open-Meteo, no API key) ----------

        private class Place(val label: String, val lat: Double, val lon: Double)

        private fun cityFrom(text: String): String? {
            var s = text.trim().trimEnd('?', '!', '.', ' ', ',')
            repeat(3) { s = rTail.replace(s, "").trim() }
            val m = rCity.find(s) ?: return null
            var cand = m.groupValues[1].trim()
            cand = cand.split(Regex("(?i)\\s+(?:in|at|for|of|near)\\s+")).last().trim()
            if (cand.length < 2 || rCityBad.matches(cand)) return null
            return cand
        }

        private fun savedCity(facts: List<String>): String? {
            for (f in facts) {
                val m = rSavedCity.find(f.trim().trimEnd('.', '!', ' ')) ?: continue
                return m.groupValues[1].trim()
            }
            return null
        }

        private fun geocode(name: String): Place? {
            val q = URLEncoder.encode(name, "UTF-8")
            val j = JSONObject(
                httpGet("https://geocoding-api.open-meteo.com/v1/search?name=$q&count=1&language=en&format=json")
            )
            val r = j.optJSONArray("results") ?: return null
            if (r.length() == 0) return null
            val o = r.getJSONObject(0)
            val parts = ArrayList<String>()
            for (k in listOf("name", "admin1", "country")) {
                val v = o.optString(k, "")
                if (v.isNotEmpty() && !parts.contains(v)) parts.add(v)
            }
            return Place(parts.joinToString(", "), o.getDouble("latitude"), o.getDouble("longitude"))
        }

        private fun weatherText(code: Int): String = when (code) {
            0 -> "clear sky"
            1 -> "mostly clear"
            2 -> "partly cloudy"
            3 -> "overcast"
            45, 48 -> "fog"
            51, 53, 55 -> "drizzle"
            56, 57 -> "freezing drizzle"
            61 -> "light rain"
            63 -> "rain"
            65 -> "heavy rain"
            66, 67 -> "freezing rain"
            71, 73, 75, 77 -> "snow"
            80 -> "light rain showers"
            81 -> "rain showers"
            82 -> "violent rain showers"
            85, 86 -> "snow showers"
            95 -> "thunderstorm"
            96, 99 -> "thunderstorm with hail"
            else -> "unknown conditions"
        }

        private fun weather(t: String, facts: List<String>): String {
            val city = cityFrom(t) ?: savedCity(facts)
                ?: return "The user asked about the weather but did not say which city, and no home city is saved. " +
                    "Ask them which city (one short question). Do not guess the weather."
            if (!isOnline()) {
                return "The user asked about the weather in $city, but the phone is OFFLINE (no internet). " +
                    "Say you can't check the weather without internet. Do not guess."
            }
            return try {
                val place = geocode(city)
                    ?: return "No place named \"$city\" was found. Ask the user to check the spelling or give a nearby city."
                val j = JSONObject(
                    httpGet(
                        "https://api.open-meteo.com/v1/forecast?latitude=${place.lat}&longitude=${place.lon}" +
                            "&current=temperature_2m,apparent_temperature,relative_humidity_2m,precipitation,weather_code,wind_speed_10m" +
                            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                            "&timezone=auto&forecast_days=3"
                    )
                )
                val cur = j.getJSONObject("current")
                val tc = cur.getDouble("temperature_2m")
                val tf = (tc * 9.0 / 5.0 + 32.0).roundToInt()
                val sb = StringBuilder()
                sb.append("Weather for ").append(place.label).append(" (fetched just now). ")
                sb.append("Now: ").append(tc.roundToInt()).append("°C (").append(tf).append("°F), feels like ")
                    .append(cur.getDouble("apparent_temperature").roundToInt()).append("°C, ")
                    .append(weatherText(cur.optInt("weather_code", -1))).append(", humidity ")
                    .append(cur.optInt("relative_humidity_2m")).append("%, wind ")
                    .append(cur.getDouble("wind_speed_10m").roundToInt()).append(" km/h, rain now ")
                    .append(cur.optDouble("precipitation", 0.0)).append(" mm. ")

                val d = j.getJSONObject("daily")
                val days = d.getJSONArray("time")
                val labels = listOf("Today", "Tomorrow", "Day after tomorrow")
                for (i in 0 until minOf(days.length(), 3)) {
                    sb.append(labels[i]).append(" (").append(days.getString(i)).append("): ")
                        .append(d.getJSONArray("temperature_2m_min").getDouble(i).roundToInt()).append("-")
                        .append(d.getJSONArray("temperature_2m_max").getDouble(i).roundToInt()).append("°C, ")
                        .append(weatherText(d.getJSONArray("weather_code").optInt(i, -1))).append(", rain chance ")
                        .append(d.getJSONArray("precipitation_probability_max").optInt(i, 0)).append("%. ")
                }
                sb.toString().trim()
            } catch (e: Exception) {
                "The weather lookup failed (network or service problem). Tell the user you couldn't get the weather " +
                    "right now. Do not guess."
            }
        }

        // ---------- Wikipedia ----------

        private fun wikiTopic(t: String): String? {
            val m = rWiki.find(t.trim()) ?: return null
            val topic = m.groupValues[1].trim()
            if (topic.length < 2 || topic.length > 60 || rWikiSkip.matches(topic)) return null
            return topic
        }

        private fun wiki(topic: String): String {
            if (!isOnline()) {
                return "The user asked you to look up \"$topic\" but the phone is OFFLINE. Answer only if you are " +
                    "certain from memory; otherwise say you don't know and that you can't look it up offline."
            }
            return try {
                val q = URLEncoder.encode(topic, "UTF-8")
                val j = JSONObject(
                    httpGet(
                        "https://en.wikipedia.org/w/api.php?action=query&generator=search&gsrsearch=$q" +
                            "&gsrlimit=1&prop=extracts&exintro=1&explaintext=1&exchars=600&redirects=1&format=json"
                    )
                )
                val pages = j.optJSONObject("query")?.optJSONObject("pages")
                var p: JSONObject? = null
                if (pages != null) {
                    val keys = pages.keys()
                    if (keys.hasNext()) p = pages.getJSONObject(keys.next())
                }
                val extract = p?.optString("extract", "")?.trim().orEmpty()
                if (p == null || extract.isEmpty()) {
                    "Wikipedia had nothing useful for \"$topic\". Say you couldn't find reliable information."
                } else {
                    "Wikipedia excerpt for \"" + p.optString("title") + "\": " + extract.replace('\n', ' ') +
                        " (If this does not match what the user asked, ignore it and say you're not sure.)"
                }
            } catch (e: Exception) {
                "The lookup for \"$topic\" failed (network or service problem). Say you couldn't look it up. Do not guess."
            }
        }

        // ---------- GitHub (public repos, no auth) ----------

        internal fun github(link: GithubLink): String {
            val repoUrl = "github.com/${link.owner}/${link.repo}"
            if (!isOnline()) {
                return "The user shared a GitHub link ($repoUrl) but the phone is OFFLINE. Say you can't look it " +
                    "up without internet. Do not guess."
            }
            return try {
                val j = JSONObject(httpGet("https://api.github.com/repos/${link.owner}/${link.repo}"))
                val desc = j.optString("description", "").trim()
                val lang = j.optString("language", "").trim()
                val stars = j.optInt("stargazers_count", -1)
                val head = buildString {
                    append("GitHub repo ").append(link.owner).append('/').append(link.repo)
                    if (desc.isNotEmpty()) append(" - ").append(desc)
                    if (lang.isNotEmpty()) append(" / language ").append(lang)
                    if (stars >= 0) append(" / ").append(stars).append(" stars")
                }
                val body: String = if (link.branch != null && link.path != null) {
                    val file = httpGet(
                        "https://raw.githubusercontent.com/${link.owner}/${link.repo}/${link.branch}/${link.path}"
                    )
                    if (file.length > 1500) file.take(1500) + "\n[file truncated]" else file
                } else {
                    try {
                        val readme = httpGet(
                            "https://api.github.com/repos/${link.owner}/${link.repo}/readme",
                            "application/vnd.github.raw"
                        )
                        if (readme.isBlank()) "(this repository has no README)"
                        else if (readme.length > 1500) readme.take(1500) + "\n[README truncated]" else readme
                    } catch (e: Exception) {
                        "(no README could be fetched for this repository)"
                    }
                }
                head + ". LIVE CONTENT:\n" + body
            } catch (e: Exception) {
                val msg = e.message ?: ""
                when {
                    msg.contains("404") ->
                        "The GitHub repo or file at $repoUrl was not found (it may be private, renamed or " +
                            "deleted). Say you couldn't access it. Do not guess."
                    msg.contains("403") ->
                        "GitHub is temporarily rate-limiting this connection, so the link could not be fetched. " +
                            "Tell the user and suggest trying again later. Do not guess."
                    else ->
                        "The GitHub lookup for $repoUrl failed (network or service problem). Say you couldn't " +
                            "look it up. Do not guess."
                }
            }
        }
    }
}
