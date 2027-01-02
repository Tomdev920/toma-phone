package com.tamer.toma.data

/**
 * دمج نص الموديل الجاي من الترانسكريبت.
 *
 * السيرفر ممكن يبعت النص تراكمي (كل جزء فيه اللي قبله)، وممكن يبعت أجزاء.
 * الجمع الأعمى في الحالة الأولى بيكرر الجملة كلها، والاستبدال في التانية بيضيّع الكلام.
 * القاعدة: لو الجديد يبدأ بالقديم يبقى تراكمي → استبدال، غير كده → جمع.
 */
object TextOut {

    fun merge(prev: String, next: String): String {
        if (next.isEmpty()) return prev
        if (prev.isEmpty()) return next
        if (next == prev) return prev
        // تراكمي: الجزء الجديد بيبدأ بكل اللي فات
        if (next.startsWith(prev)) return next
        // العكس (نادر): القديم بيبدأ بالجديد — الجديد أدق
        if (prev.startsWith(next)) return prev
        return prev + next
    }
}
