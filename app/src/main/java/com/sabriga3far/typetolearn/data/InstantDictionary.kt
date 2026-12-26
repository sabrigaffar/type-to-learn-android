package com.sabriga3far.typetolearn.data

object InstantDictionary {
    val arToEn: Map<String, String> = mapOf(
        "أنا" to "I", "انا" to "I", "أنت" to "you", "انت" to "you", "هو" to "he", "هي" to "she",
        "نحن" to "we", "احنا" to "we", "هم" to "they", "هذا" to "this", "هذه" to "this",
        "ده" to "this", "دي" to "this", "في" to "in", "فى" to "in", "من" to "from",
        "على" to "on", "إلى" to "to", "الى" to "to", "عن" to "about", "مع" to "with",
        "لكن" to "but", "بس" to "but", "أو" to "or", "او" to "or", "و" to "and",
        "نعم" to "yes", "أيوة" to "yes", "ايوه" to "yes", "لا" to "no", "لأ" to "no",
        "هل" to "is", "كل" to "all", "شيء" to "thing", "حاجة" to "something",
        "شوية" to "a little", "قليل" to "little", "كثير" to "a lot", "جداً" to "very",
        "جدا" to "very", "كويس" to "good", "جيد" to "good", "تمام" to "good",
        "ممتاز" to "excellent", "سريع" to "fast", "بطيء" to "slow", "بطئ" to "slow",
        "جديد" to "new", "قديم" to "old", "الآن" to "now", "الان" to "now",
        "دلوقتي" to "now", "اليوم" to "today", "النهاردة" to "today",
        "أهلاً" to "welcome", "اهلا" to "welcome", "مرحباً" to "hello",
        "شكراً" to "thanks", "شكرا" to "thanks", "عاوز" to "want", "عايز" to "want",
        "أريد" to "want", "عشان" to "because", "لأن" to "because", "كده" to "like this",
        "إزاي" to "how", "ازاي" to "how", "كيف" to "how", "ليه" to "why", "لماذا" to "why",
        "فين" to "where", "أين" to "where", "امتى" to "when", "متى" to "when",
        "هنا" to "here", "هناك" to "there", "ممكن" to "possible", "أكيد" to "sure",
        "طبعاً" to "of course", "فقط" to "only", "أيضاً" to "also", "تطبيق" to "app",
        "برنامج" to "program", "كلمة" to "word", "جملة" to "sentence", "فكرة" to "idea",
        "إعدادات" to "settings", "اعدادات" to "settings", "لغة" to "language",
        "ترجمة" to "translation", "سؤال" to "question", "إجابة" to "answer",
        "مشكلة" to "problem", "حل" to "solution", "تجربة" to "test",
        "سرعة" to "speed", "وقت" to "time", "عمل" to "work", "شغل" to "work",
        "يوم" to "day", "بعد" to "after", "قبل" to "before", "سلام" to "peace",
        "صباح" to "morning", "مساء" to "evening", "الخير" to "good"
    )

    val supportedLanguages: List<Pair<String, String>> = listOf(
        "ar" to "العربية (Arabic)",
        "en" to "الإنجليزية (English)",
        "fr" to "الفرنسية (French)",
        "de" to "الألمانية (German)",
        "es" to "الإسبانية (Spanish)",
        "tr" to "التركية (Turkish)",
        "it" to "الإيطالية (Italian)",
        "ru" to "الروسية (Russian)"
    )

    fun looksLikeLang(text: String, lang: String): Boolean {
        return when (lang) {
            "ar", "fa", "ur" -> text.any { it in '\u0600'..'\u06FF' }
            "ru" -> text.any { it in '\u0400'..'\u04FF' }
            else -> text.any { it in 'a'..'z' || it in 'A'..'Z' } && text.none { it in '\u0600'..'\u06FF' }
        }
    }
}
