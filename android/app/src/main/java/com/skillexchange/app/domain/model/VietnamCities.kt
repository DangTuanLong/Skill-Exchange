package com.skillexchange.app.domain.model

import java.text.Normalizer

enum class VietnamRegion(val label: String) {
    NORTH("Miền Bắc"),
    CENTRAL("Miền Trung & Tây Nguyên"),
    SOUTH("Miền Nam")
}

data class CityOption(
    val name: String,
    val region: VietnamRegion,
    val aliases: List<String> = emptyList(),
    val isPopular: Boolean = false
)

/**
 * Danh sách chuẩn 34 tỉnh/thành phố Việt Nam sau sắp xếp đơn vị hành chính cấp tỉnh,
 * phân nhóm theo 3 vùng miền, hỗ trợ tìm kiếm không dấu và viết tắt phổ biến.
 */
object VietnamCities {

    private val DIACRITICS_REGEX = Regex("\\p{M}+")
    private val NON_ALNUM_SPACE_REGEX = Regex("[^a-z0-9\\s]")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    val ALL: List<CityOption> = listOf(
        // ── Miền Bắc (15) ────────────────────────────────────────────────
        CityOption("Hà Nội", VietnamRegion.NORTH, aliases = listOf("hn", "tp ha noi", "thanh pho ha noi"), isPopular = true),
        CityOption("Hải Phòng", VietnamRegion.NORTH, aliases = listOf("hp", "tp hai phong", "thanh pho hai phong"), isPopular = true),
        CityOption("Quảng Ninh", VietnamRegion.NORTH, aliases = listOf("qn")),
        CityOption("Bắc Ninh", VietnamRegion.NORTH, aliases = listOf("bn")),
        CityOption("Hưng Yên", VietnamRegion.NORTH, aliases = listOf("hy")),
        CityOption("Ninh Bình", VietnamRegion.NORTH, aliases = listOf("nb")),
        CityOption("Phú Thọ", VietnamRegion.NORTH, aliases = listOf("pt")),
        CityOption("Thái Nguyên", VietnamRegion.NORTH, aliases = listOf("tn")),
        CityOption("Tuyên Quang", VietnamRegion.NORTH, aliases = listOf("tq")),
        CityOption("Lào Cai", VietnamRegion.NORTH, aliases = listOf("lc")),
        CityOption("Cao Bằng", VietnamRegion.NORTH, aliases = listOf("cb")),
        CityOption("Lạng Sơn", VietnamRegion.NORTH, aliases = listOf("ls")),
        CityOption("Lai Châu", VietnamRegion.NORTH),
        CityOption("Điện Biên", VietnamRegion.NORTH, aliases = listOf("db")),
        CityOption("Sơn La", VietnamRegion.NORTH, aliases = listOf("sl")),

        // ── Miền Trung & Tây Nguyên (11) ─────────────────────────────────
        CityOption("Đà Nẵng", VietnamRegion.CENTRAL, aliases = listOf("dn", "tp da nang", "thanh pho da nang"), isPopular = true),
        CityOption("Huế", VietnamRegion.CENTRAL, aliases = listOf("tp hue", "thanh pho hue"), isPopular = true),
        CityOption("Thanh Hóa", VietnamRegion.CENTRAL),
        CityOption("Nghệ An", VietnamRegion.CENTRAL),
        CityOption("Hà Tĩnh", VietnamRegion.CENTRAL),
        CityOption("Quảng Trị", VietnamRegion.CENTRAL),
        CityOption("Quảng Ngãi", VietnamRegion.CENTRAL),
        CityOption("Gia Lai", VietnamRegion.CENTRAL),
        CityOption("Đắk Lắk", VietnamRegion.CENTRAL, aliases = listOf("dac lac", "daklak")),
        CityOption("Khánh Hòa", VietnamRegion.CENTRAL),
        CityOption("Lâm Đồng", VietnamRegion.CENTRAL),

        // ── Miền Nam (8) ─────────────────────────────────────────────────
        CityOption(
            name = "TP. Hồ Chí Minh",
            region = VietnamRegion.SOUTH,
            aliases = listOf("tp.hcm", "tphcm", "tp hcm", "hcm", "ho chi minh", "thanh pho ho chi minh", "sai gon", "sg"),
            isPopular = true
        ),
        CityOption("Cần Thơ", VietnamRegion.SOUTH, aliases = listOf("ct", "tp can tho", "thanh pho can tho"), isPopular = true),
        CityOption("Đồng Nai", VietnamRegion.SOUTH),
        CityOption("Tây Ninh", VietnamRegion.SOUTH),
        CityOption("Đồng Tháp", VietnamRegion.SOUTH),
        CityOption("An Giang", VietnamRegion.SOUTH),
        CityOption("Vĩnh Long", VietnamRegion.SOUTH),
        CityOption("Cà Mau", VietnamRegion.SOUTH)
    )

    val POPULAR: List<CityOption> = listOf(
        "Hà Nội",
        "TP. Hồ Chí Minh",
        "Đà Nẵng",
        "Hải Phòng",
        "Cần Thơ",
        "Huế"
    ).mapNotNull { target -> ALL.find { it.name == target } }

    fun normalizeForSearch(input: String): String {
        val replacedD = input.replace('đ', 'd').replace('Đ', 'd')
        val decomposed = Normalizer.normalize(replacedD, Normalizer.Form.NFD)
        val withoutMarks = DIACRITICS_REGEX.replace(decomposed, "")
        return NON_ALNUM_SPACE_REGEX
            .replace(withoutMarks.lowercase(), " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    /**
     * Tìm kiếm tỉnh/thành theo từ khóa (hỗ trợ có dấu, không dấu, dính liền và viết tắt phổ biến).
     */
    fun search(query: String): List<CityOption> {
        val q = normalizeForSearch(query)
        if (q.isEmpty()) return ALL
        val qCompact = q.replace(" ", "")

        return ALL
            .mapNotNull { option ->
                val normName = normalizeForSearch(option.name)
                val compactName = normName.replace(" ", "")
                val normAliases = option.aliases.map { normalizeForSearch(it) }
                val compactAliases = normAliases.map { it.replace(" ", "") }

                val rank = when {
                    normName == q || compactName == qCompact ||
                        normAliases.any { it == q } || compactAliases.any { it == qCompact } -> 0
                    normName.startsWith(q) || compactName.startsWith(qCompact) ||
                        normAliases.any { it.startsWith(q) } -> 1
                    normName.contains(q) || compactName.contains(qCompact) ||
                        normAliases.any { it.contains(q) } || compactAliases.any { it.contains(qCompact) } -> 2
                    else -> -1
                }
                if (rank >= 0) rank to option else null
            }
            .sortedBy { it.first }
            .map { it.second }
    }

    fun groupByRegion(cities: List<CityOption>): List<Pair<VietnamRegion, List<CityOption>>> {
        val grouped = cities.groupBy { it.region }
        return VietnamRegion.entries.mapNotNull { region ->
            val list = grouped[region].orEmpty()
            if (list.isEmpty()) null else region to list
        }
    }

    /**
     * Ánh xạ chuỗi thành phố bất kỳ (kể cả dữ liệu cũ như "TP.HCM", "ha noi") về tên chuẩn trong 34 tỉnh/thành.
     */
    fun resolveCanonicalName(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val norm = normalizeForSearch(raw)
        if (norm.isEmpty()) return null
        val compact = norm.replace(" ", "")
        val strippedPrefix = norm
            .removePrefix("thanh pho ")
            .removePrefix("tp ")
            .removePrefix("tinh ")
            .trim()
        val strippedCompact = strippedPrefix.replace(" ", "")

        return ALL.firstOrNull { option ->
            val normName = normalizeForSearch(option.name)
            val compactName = normName.replace(" ", "")
            val strippedName = normName.removePrefix("tp ").trim()
            normName == norm ||
                compactName == compact ||
                strippedName == strippedPrefix ||
                strippedName.replace(" ", "") == strippedCompact ||
                option.aliases.any { alias ->
                    val na = normalizeForSearch(alias)
                    na == norm || na.replace(" ", "") == compact
                }
        }?.name
    }
}
