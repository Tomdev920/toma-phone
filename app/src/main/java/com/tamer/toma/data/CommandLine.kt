package com.tamer.toma.data

/**
 * صيغة الأمر: سطر واحد لكل خطوة، والرد بيتنفّذ سطر بسطر وهو بينزل.
 * السطر بيتحقق منه قبل التنفيذ، وأي سطر مش مفهوم بيوقف باقي السطور.
 */
data class Cmd(
    val kind: String,
    val index: Int = -1,
    val label: String = "",
    val text: String = "",
    val args: List<String> = emptyList(),
    val say: String = ""
)

object CommandLine {

    val VERBS = setOf(
        "tap", "type", "enter", "scroll", "back", "home", "recents", "long_press",
        "swipe", "drag", "open_app", "open_link", "alarm", "timer", "reminder",
        "call", "sms", "toggle", "notify", "media", "say", "done", "fail", "clear",
        "close_app"
    )

    /** بيحوّل سطر خام لأمر. null يعني سطر فاضي أو تعليق. */
    fun parse(raw: String): Cmd? {
        var line = raw.trim()
        if (line.isEmpty()) return null
        if (line.startsWith("```") || line.startsWith("#")) return null
        line = line.removePrefix("- ").removePrefix("* ").trim()
        if (line.isEmpty()) return null
        val verb = line.substringBefore(' ').lowercase()
        val rest = line.substringAfter(' ', "").trim()
        if (verb !in VERBS) return Cmd("fail", say = "سطر مش مفهوم: ${line.take(40)}")
        return when (verb) {
            "tap", "long_press" -> {
                val idx = rest.substringBefore(' ').toIntOrNull()
                if (idx == null) return Cmd("fail", say = "«$verb» من غير رقم عنصر")
                Cmd(verb, index = idx, label = rest.substringAfter(' ', "").trim())
            }
            "clear" -> Cmd("clear", index = rest.trim().toIntOrNull() ?: -1, text = rest.trim())
            // تنقّل صريح: عمره ما ينط لفعل تاني. قبل كده الأربعة دول كانوا بيرجعوا "enter"
            "enter" -> Cmd("enter")
            "back" -> Cmd("back")
            "home" -> Cmd("home")
            "recents" -> Cmd("recents")
            // الخروج من تطبيق: باكدج اختياري، والافتراضي اللي قدامنا
            "close_app" -> Cmd("close_app", text = rest)
            "type" -> {
                val first = rest.substringBefore(' ')
                val idx = first.toIntOrNull()
                val body = when {
                    idx != null -> rest.substringAfter(' ', "").trim()
                    first == "-" -> rest.substringAfter(' ', "").trim()
                    else -> rest.trim()
                }
                if (body.isEmpty()) return Cmd("fail", say = "«type» من غير نص")
                Cmd("type", index = idx ?: -1, text = body)
            }
            "swipe", "drag" -> {
                val p = rest.split(' ').filter { it.isNotBlank() }
                val n = p.mapNotNull { it.toIntOrNull() }
                if (n.size < 4) return Cmd("fail", say = "«$verb» محتاج أربع إحداثيات")
                Cmd(verb, args = listOf(n[0], n[1], n[2], n[3]).map { it.toString() } + listOf((n.getOrNull(4) ?: 0).toString()))
            }
            "scroll" -> {
                val d = rest.lowercase()
                if (d != "up" && d != "down") Cmd("fail", say = "السكرول لازم up أو down") else Cmd("scroll", args = listOf(d))
            }
            "open_app" -> if (rest.isBlank()) Cmd("fail", say = "«open_app» من غير باكدج") else Cmd("open_app", text = rest)
            "open_link" -> if (rest.isBlank()) Cmd("fail", say = "«open_link» من غير لينك") else Cmd("open_link", text = rest)
            "alarm" -> {
                val p = rest.split(' ').filter { it.isNotBlank() }
                val h = p.getOrNull(0)?.toIntOrNull()
                val m = p.getOrNull(1)?.toIntOrNull()
                if (h == null || m == null) Cmd("fail", say = "المنبه محتاج ساعة ودقيقة") else
                    Cmd("alarm", args = listOf(h.toString(), m.toString()), label = p.drop(2).joinToString(" "))
            }
            "timer" -> {
                val p = rest.split(' ').filter { it.isNotBlank() }
                val s = p.getOrNull(0)?.toIntOrNull()
                if (s == null) Cmd("fail", say = "المؤقت محتاج ثواني") else
                    Cmd("timer", args = listOf(s.toString()), label = p.drop(1).joinToString(" "))
            }
            "reminder" -> if (rest.isBlank()) Cmd("fail", say = "التذكير محتاج نص") else Cmd("reminder", text = rest)
            "call" -> if (rest.isBlank()) Cmd("fail", say = "المكالمة محتاجة رقم أو اسم") else Cmd("call", text = rest)
            "sms" -> {
                val to = rest.substringBefore(' ')
                val body = rest.substringAfter(' ', "").trim()
                if (to.isBlank() || body.isBlank()) Cmd("fail", say = "الرسالة محتاجة رقم ونص") else
                    Cmd("sms", args = listOf(to), text = body)
            }
            "toggle" -> if (rest.isBlank()) Cmd("fail", say = "«toggle» محتاج wifi أو bluetooth أو brightness أو torch") else Cmd("toggle", text = rest)
            "notify" -> {
                val t = rest.substringBefore('|').trim()
                val b = rest.substringAfter('|', "").trim()
                if (t.isBlank()) Cmd("fail", say = "الإشعار محتاج عنوان") else Cmd("notify", text = b.ifBlank { t }, label = t)
            }
            "media" -> Cmd("media", text = rest.ifBlank { "play" })
            "say" -> Cmd("say", say = rest)
            "done" -> Cmd("done", say = rest)
            "fail" -> Cmd("fail", say = rest.ifBlank { "مش لاقي اللي إنت عايزه" })
            else -> Cmd("enter")
        }
    }

    /** التحقق: الرقم والاسم لازم يتفقوا مع الشاشة الحالية قبل التنفيذ. */
    fun matches(cmd: Cmd, elements: List<com.tamer.toma.access.UiElement>): Boolean {
        if (cmd.kind != "tap" && cmd.kind != "long_press") return true
        val el = elements.getOrNull(cmd.index) ?: return false
        if (cmd.label.isBlank()) return true
        val a = norm(el.label)
        val b = norm(cmd.label)
        if (a.isBlank() || b.isBlank()) return true
        return a.contains(b) || b.contains(a)
    }

    private fun norm(s: String): String = s.lowercase().replace(Regex("\\s+"), " ").trim()
}
