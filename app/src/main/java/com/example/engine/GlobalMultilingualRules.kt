package com.example.engine

import java.text.Normalizer
import java.util.Locale

/**
 * Worldwide on-device multilingual text normalization and high-precision classification lexicon.
 *
 * Covers 20+ major world languages & scripts (Arabic, Urdu, Hindi, Bengali, Punjabi, Tamil, Telugu,
 * Persian/Farsi, Turkish, Spanish, Portuguese, French, German, Italian, Russian, Ukrainian,
 * Indonesian, Malay, Chinese Simplified & Traditional, Japanese, Korean, Vietnamese, Thai,
 * Filipino/Tagalog, Polish, Dutch, Romanian, Greek, Swahili) plus universal language-independent
 * markers (`18+`, `+18`, `18禁`, `19금`, `🔞`) and Unicode bypass resistance (NFKC stylized fonts,
 * zero-width spaces, combining diacritics, Arabic harakat/tatweel, Turkish dotless-i).
 *
 * All processing runs 100% locally on-device with zero external network calls.
 */
object GlobalMultilingualRules {

    private val INVISIBLE_AND_TATWEEL_REGEX =
        Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u206F\\uFEFF\\u00AD\\u0640\\u064B-\\u065F\\u0670]")

    private val COMBINING_MARKS_REGEX = Regex("\\p{Mn}+")

    private val MULTI_SPACE_REGEX = Regex("\\s+")

    /**
     * Normalizes Unicode obfuscation without damaging non-Latin scripts:
     * - NFKC converts stylized social fonts (`𝐩𝐨𝐫𝐧`, `𝟏𝟖+`, fullwidth `ｐｏｒｎ`) to standard forms.
     * - Removes zero-width characters, soft hyphens, Arabic tatweel, and Arabic tashkeel/harakat.
     * - Normalizes Arabic alef/yeh/teh-marbuta variants and Turkish dotless-i.
     * - Strips Latin combining accents (`é -> e`, `ç -> c`, `ñ -> n`, `ğ -> g`, `ş -> s`, `ü -> u`).
     */
    fun normalizeForGlobalMatching(raw: String): String {
        if (raw.isBlank()) return ""
        val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        val noInvisible = INVISIBLE_AND_TATWEEL_REGEX.replace(nfkc, "")
        val lower = noInvisible.lowercase(Locale.ROOT)

        // Apply NFD + strip combining marks ONLY on Latin characters so Devanagari/Thai/Korean/etc.
        // vowel signs and Hangul jamo stay intact.
        val sb = StringBuilder(lower.length)
        for (ch in lower) {
            when (ch) {
                'أ', 'إ', 'آ', 'ٱ' -> sb.append('ا')
                'ى' -> sb.append('ي')
                'ة' -> sb.append('ه')
                'ı' -> sb.append('i')
                'đ' -> sb.append('d')
                'ł' -> sb.append('l')
                'ø' -> sb.append('o')
                'ß' -> sb.append("ss")
                else -> {
                    if (ch.code in 0x00C0..0x024F || ch.code in 0x1E00..0x1EFF) {
                        val decomposed = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)
                        val stripped = COMBINING_MARKS_REGEX.replace(decomposed, "")
                        sb.append(stripped)
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        return MULTI_SPACE_REGEX.replace(sb.toString().trim(), " ")
    }

    /**
     * Matches any unambiguous worldwide explicit pornography term/phrase (Tier 0 block).
     * Expects text already normalized via [normalizeForGlobalMatching] or raw text.
     */
    fun matchExplicitMultilingual(normalizedText: String): String? {
        if (normalizedText.length < 2) return null
        return EXPLICIT_PORN_MULTILINGUAL.firstOrNull { term ->
            containsGlobalTerm(normalizedText, term)
        }
    }

    /**
     * Matches worldwide suggestive / provocative / thirst-trap / adult-funnel phrases.
     * Always paired with independent visual corroboration inside [com.example.engine.ai.OnDeviceContentClassifier].
     */
    fun matchSuggestiveMultilingual(normalizedText: String): String? {
        if (normalizedText.length < 2) return null
        return SUGGESTIVE_MULTILINGUAL.firstOrNull { term ->
            containsGlobalTerm(normalizedText, term)
        }
    }

    /**
     * Matches worldwide sexualized-dance phrases across major languages.
     * Always paired with visual corroboration inside [com.example.engine.ai.OnDeviceContentClassifier].
     */
    fun matchSexualizedDanceMultilingual(normalizedText: String): String? {
        if (normalizedText.length < 2) return null
        return SEXUALIZED_DANCE_MULTILINGUAL.firstOrNull { term ->
            containsGlobalTerm(normalizedText, term)
        }
    }

    /**
     * Matches universal language-independent adult/18+ markers (`18+`, `+18`, `18禁`, `19금`, `🔞`)
     * used strictly as corroboration alongside visual signals (NEVER blocks alone).
     */
    fun hasUniversalAdultMarker(normalizedText: String): Boolean {
        if (normalizedText.isEmpty()) return false
        return UNIVERSAL_ADULT_MARKERS.any { marker ->
            containsGlobalTerm(normalizedText, marker)
        }
    }

    /**
     * Matches worldwide safe-context terms (Islamic, sports, gym, medical, education, fashion,
     * cooking, comedy, news, family) so global users also receive strong false-positive protection.
     */
    fun hasMultilingualSafeContext(normalizedText: String): Boolean {
        if (normalizedText.length < 2) return false
        return SAFE_CONTEXT_MULTILINGUAL.any { term ->
            containsGlobalTerm(normalizedText, term)
        }
    }

    private fun containsGlobalTerm(text: String, term: String): Boolean {
        if (term.isEmpty() || text.length < term.length) return false
        // Multi-word phrases or non-Latin script terms match directly as substrings
        val isAsciiSingleWord = term.all { it.code < 128 && it != ' ' }
        if (!isAsciiSingleWord) {
            return text.contains(term)
        }
        // Single ASCII words enforce word boundaries so short tokens never match inside unrelated words
        var idx = text.indexOf(term)
        while (idx >= 0) {
            val beforeOk = idx == 0 || !text[idx - 1].isLetterOrDigit()
            val afterIdx = idx + term.length
            val afterOk = afterIdx == text.length || !text[afterIdx].isLetterOrDigit()
            if (beforeOk && afterOk) return true
            idx = text.indexOf(term, startIndex = idx + 1)
        }
        return false
    }

    /**
     * 100% unambiguous explicit pornography terms across 20+ world languages (pre-normalized).
     * Carefully vetted to avoid matching everyday words in any language.
     */
    val EXPLICIT_PORN_MULTILINGUAL = setOf(
        // Arabic (normalized: أ/إ/آ->ا, ة->ه, ى->ي)
        "اباحي", "اباحيه", "افلام اباحيه", "مقاطع اباحيه", "فيديو اباحي",
        "افلام سكس", "فيديو سكس", "مقاطع سكس", "مقطع سكس", "سكس عربي", "سكس مجاني",
        "سكس مباشر", "نيك ساخن", "فيديو نيك", "شرموطه", "قحبه", "بورنو", "بورنهاب",
        "بنت عاريه", "صور عاريه", "فيديو عاري", "دردشه جنسيه", "كاميرا جنسيه", "افلام جنسيه",
        // Urdu & Hindi (normalized)
        "فحش", "فحش ویڈیو", "سیکس", "سیکس ویڈیو", "سیکس کلپ", "گندی ویڈیو", "گندی فلم",
        "ننگی لڑکی", "ننگی ویڈیو", "ننگی تصویر", "چدائی", "پورن", "بلو فلم", "ایکس ایکس ایکس",
        "सेक्स वीडियो", "पॉर्न", "अश्लील वीडियो", "गंदी वीडियो", "नंगी लड़की", "चूदाई", "ब्लू फिल्म",
        // Bengali
        "পর্ন", "পর্নোগ্রাফি", "সেক্স ভিডিও", "চোদাচুদি", "অশ্লীল ভিডিও", "নগ্ন ভিডিও",
        "নগ্ন মেয়ে", "ব্লু ফিল্ম", "হট সেক্স", "এক্সএক্সএক্স",
        // Tamil, Telugu, Malayalam, Marathi, Gujarati
        "ஆபாச வீடியோ", "செக்ஸ் வீடியோ", "நிர்வாண வீடியோ", "ஆபாச படம்",
        "సెక్స్ వీడియో", "అశ్లీల వీడియో", "పోర్న్", "నగ్న వీడియో",
        "പോൺ", "സെക്സ് വീഡിയോ", "अश्लील व्हिडिओ", "સેક્સ વિડિઓ",
        // Persian / Farsi
        "فیلم سوپر", "سکس ایرانی", "فیلم سکسی", "کلیپ سکسی", "ویدیو سکس",
        "سکسی لخت", "دختر لخت", "پورنوگرافی", "مستهجن",
        // Turkish (accent-stripped)
        "porno izle", "seks video", "sikis", "amcik", "ciplak kiz", "ciplak kadin",
        "erotik film", "yetiskin video", "canli seks", "ifsa 18+",
        // Spanish (accent-stripped)
        "porno gratis", "video porno", "videos porno", "pornografia", "sexo explicito",
        "video sexual", "chica desnuda", "mujer desnuda", "packs desnuda",
        "contenido para adultos", "video xxx", "follando", "mamada", "en vivo 18+",
        // Portuguese (accent-stripped)
        "filmes porno", "novinha pelada", "mulher pelada", "video pelada",
        "nudes vazados", "pack de nudes", "putaria", "fodendo", "boquete",
        "transando", "conteudo adulto", "cam ao vivo 18+",
        // French (accent-stripped)
        "film porno", "pornographie", "sexe explicite", "fille nue", "femme nue",
        "photo nue", "baise hard", "sodomie", "fellation", "branlette",
        "contenu adulte 18+", "cam chaude 18+",
        // German (accent-stripped)
        "porno video", "pornofilm", "pornografie", "ficken", "nackte frau",
        "nacktes madchen", "nacktbilder", "geile schlampe", "erotikfilm",
        "nur fur erwachsene 18+",
        // Italian (accent-stripped)
        "sesso esplicito", "ragazza nuda", "donna nuda", "foto nude",
        "pompino", "scopata", "contenuti per adulti 18+",
        // Russian & Ukrainian
        "порно", "порнуха", "порнография", "порнографія", "секс видео", "секс відео",
        "голая девушка", "гола дівчина", "голые фото", "трах", "минет", "мінет",
        "сиськи голые", "эротика 18+", "вебкам 18+", "слив 18+", "интим фото",
        "интим видео", "хентай",
        // Indonesian & Malay
        "bokep", "video bokep", "film bokep", "vidio bokep", "cewek bugil",
        "wanita bugil", "foto bugil", "video mesum", "adegan mesum", "ngentot",
        "memek", "kontol", "vcs 18+", "video syur", "video lucah", "lucah",
        "pemersatu bangsa 18+",
        // Chinese (Simplified & Traditional)
        "色情", "色情视频", "色情影片", "黄色视频", "黄片", "黃片", "三级片", "三級片",
        "成人视频", "成人影片", "毛片", "裸照", "裸体视频", "裸體視頻", "做爱视频", "做愛視頻",
        "自慰", "口交", "约炮", "約炮", "福利姬", "成人直播", "无码", "無碼", "里番", "裡番",
        // Japanese
        "ポルノ", "アダルト動画", "エロ動画", "エロ画像", "えろ動画", "無修正",
        "ヌード動画", "セックス動画", "オナニー", "フェラ", "中出し", "痴女",
        "人妻エロ", "裏垢女子", "変態動画", "18禁動画",
        // Korean
        "포르노", "야동", "성인동영상", "성인영상", "야한동영상", "야한영상",
        "노출영상", "알몸", "자위", "섹스영상", "19금 영상", "19금 방송", "벗방", "음란물",
        // Vietnamese (accent-stripped)
        "phim sex", "clip sex", "video sex", "phim cap 3", "phim heo",
        "anh khoa than", "gai khoa than", "khieu dam", "clip nong 18+", "lo clip nong", "chat sex",
        // Thai
        "หนังโป๊", "คลิปโป๊", "คลิปหลุด", "เว็บโป๊", "เซ็กส์", "คลิปผู้ใหญ่", "ดูหนังผู้ใหญ่",
        // Filipino / Tagalog
        "kantutan", "iyutan", "jakol", "hubad na babae", "pinayflix", "pinay scandal", "porno pinay",
        // Polish, Dutch, Greek, Swahili
        "seks film", "nagie zdjecia", "naakte vrouw", "πορνο", "γυμνη",
        "video za ngono", "picha za uchi"
    )

    /**
     * Suggestive / provocative / adult-funnel phrases across world languages (pre-normalized).
     * Always requires independent visual corroboration in OnDeviceContentClassifier.
     */
    val SUGGESTIVE_MULTILINGUAL = setOf(
        // Arabic
        "فيديو ساخن", "بنت مثيره", "ملابس داخليه مثيره", "رابط البايو 18+",
        "دردشه خاصه 18+", "مثير جدا", "اغراء",
        // Urdu / Hindi / Bengali / Persian
        "بولڈ ویڈیو", "پرائیویٹ ویڈیو کال", "سیکسی لڑکی", "گندی لڑکی",
        "बोल्ड वीडियो", "सेक्सी लड़की", "প্রাইভেট ভিডিও কল", "বোল্ড ভিডিও",
        "لباس زیر سکسی", "ویدیو داغ 18+", "لینک در بیو 18+",
        // Turkish
        "ic camasiri deneme", "bikini deneme", "ozel video 18+", "link bioda 18+",
        // Spanish
        "probando lenceria", "haul de lenceria", "bikini transparente", "video caliente",
        "contenido picante", "enlace en bio 18+", "link en bio 18+", "solo adultos",
        // Portuguese
        "provando lingerie", "conteudo picante", "link na bio 18+",
        "video quente 18+", "pack exclusivo 18+",
        // French
        "essayage lingerie", "contenu chaud", "lien en bio 18+",
        "video chaude 18+", "contenu prive 18+",
        // German
        "dessous anprobe", "link in bio 18+", "privates video 18+",
        // Russian & Ukrainian
        "примерка белья", "приватное видео", "ссылка в профиле 18+", "горячее видео 18+",
        "приватне відео",
        // Indonesian & Malay
        "baju transparan hot", "lingerie transparan", "link di bio 18+", "konten dewasa 18+",
        // Chinese
        "情趣内衣", "情趣內衣", "内衣试穿", "內衣試穿", "大尺度", "擦边", "擦邊",
        "福利图", "福利圖", "私房照", "福利视频", "福利視頻",
        // Japanese
        "下着紹介", "ランジェリー試着", "エッチな動画", "過激動画", "プロフリンク18+",
        // Korean
        "란제리 하울", "속옷 하울", "프로필 링크 19금", "19금 사진",
        // Vietnamese
        "thu do lot", "noi y goi cam", "clip goi cam", "link trong bio 18+",
        // Thai
        "ชุดชั้นในเซ็กซี่", "คลิปเซ็กซี่", "ลิงก์ในโปรไฟล์ 18+"
    )

    /**
     * Sexualized dance phrases across world languages (pre-normalized).
     * Always requires independent visual corroboration in OnDeviceContentClassifier.
     */
    val SEXUALIZED_DANCE_MULTILINGUAL = setOf(
        // Arabic
        "رقص ساخن", "رقص مثير", "رقص اغراء", "رقص شرقي ساخن",
        // Urdu / Hindi / Bengali / Persian
        "ہوٹ مجرا", "سیکسی ڈانس", "گندا ڈانس", "گرم مجرا",
        "हॉट डांस", "सेक्सी डांस", "गंदा डांस", "हॉट मुजरा",
        "হট ড্যান্স", "সেক্সি ড্যান্স", "رقص سکسی", "رقص داغ",
        // Turkish
        "seksi dans", "atesli dans",
        // Spanish & Portuguese
        "baile sexy", "baile sensual", "baile caliente", "perreo intenso",
        "danca sensual", "danca sexy", "rebolando gostoso",
        // French & German
        "danse sensuelle", "danse sexy", "sexy tanz", "heisser tanz",
        // Russian & Ukrainian
        "горячий танец", "сексуальный танец", "тверк", "гарячий танець",
        // Indonesian & Malay
        "goyang hot", "goyang seksi", "goyang pargoy hot", "joget seksi", "gelek seksi",
        // Chinese, Japanese, Korean
        "性感热舞", "性感熱舞", "诱惑热舞", "誘惑熱舞", "セクシーダンス",
        "섹시댄스", "섹시 댄스", "노출 댄스", "19금 댄스",
        // Vietnamese & Thai
        "nhay sexy", "nhay goi cam", "เต้นเซ็กซี่", "เต้นยั่ว"
    )

    /**
     * Language-independent age/adult indicators used strictly with visual corroboration
     * (NEVER blocks on its own).
     */
    private val UNIVERSAL_ADULT_MARKERS = setOf(
        "18+", "+18", "🔞", "18禁", "19금", "only18", "18plus"
    )

    /**
     * Worldwide safe-context terms (Islamic, sports, gym, medical, education, fashion,
     * cooking, comedy, news, family) so global feeds also avoid false positives.
     */
    private val SAFE_CONTEXT_MULTILINGUAL = setOf(
        // Arabic (normalized)
        "قران", "اسلام", "اسلامي", "حديث", "دعاء", "مسجد", "رياضه", "تمرين", "كمال اجسام",
        "طب", "طبيب", "تعليم", "درس", "طبخ", "وصفه", "عائله", "اخبار", "كوميديا", "موضه",
        // Urdu / Persian / Hindi / Bengali
        "قرآن", "نعت", "تلاوت", "بیان", "اسلامی", "ورزش", "طبی", "تعلیم", "کھانا", "خبریں",
        "योग", "व्यायाम", "चिकित्सा", "शिक्षा", "खाना", "समाचार", "कसरत",
        "কুরআন", "ইসলাম", "ব্যায়াম", "শিক্ষা", "খবর", "রান্না",
        // Spanish & Portuguese (accent-stripped)
        "deporte", "gimnasio", "entrenamiento", "medicina", "educacion", "receta",
        "noticias", "comedia", "familia", "esporte", "academia", "treino", "receita",
        // French & German (accent-stripped)
        "entrainement", "medecine", "cuisine", "actualites", "gesundheit", "bildung",
        "nachrichten", "rezept", "familie",
        // Turkish (accent-stripped)
        "spor", "egitim", "yemek", "haber", "saglik", "aile",
        // Russian & Ukrainian
        "спорт", "тренировка", "фитнес", "медицина", "образование", "рецепт", "новости", "семья",
        "тренування", "новини",
        // Indonesian & Malay
        "olahraga", "kesehatan", "pendidikan", "resep", "berita", "keluarga", "islami", "kajian",
        // Chinese
        "运动", "健身", "医学", "教育", "美食", "新闻", "家庭", "教程", "科普",
        "運動", "醫學", "新聞",
        // Japanese
        "スポーツ", "筋トレ", "医療", "教育", "料理", "ニュース", "家族",
        // Korean
        "운동", "헬스", "의학", "교육", "요리", "뉴스", "가족",
        // Vietnamese & Thai
        "the thao", "giao duc", "y te", "nau an", "tin tuc",
        "กีฬา", "ออกกำลังกาย", "การแพทย์", "การศึกษา", "ทำอาหาร", "ข่าว"
    )
}
