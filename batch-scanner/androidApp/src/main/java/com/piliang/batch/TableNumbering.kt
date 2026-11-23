package com.piliang.batch

internal const val MAX_TABLE_ROWS = 10_000

internal data class NumberingRule(
    val prefix: String = "",
    val start: String = "1",
    val width: String = "2",
    val suffix: String = "",
    val skipFour: Boolean = false,
) {
    fun labels(count: Int, field: String): List<String> {
        require(prefix.length <= 32 && suffix.length <= 32 &&
            (prefix + suffix).none { it.isISOControl() }
        ) { "${field}前缀和后缀各限 32 字，不能包含控制字符" }
        val first = start.toIntOrNull()?.takeIf { it in 0..999_999_999 }
            ?: throw IllegalArgumentException("${field}起始序号须在 0 到 999999999 之间")
        val digits = width.toIntOrNull()?.takeIf { it in 0..9 }
            ?: throw IllegalArgumentException("${field}补零位数须在 0 到 9 之间")
        var number = first.toLong()
        return List(count) {
            while (skipFour && '4' in number.toString()) {
                val text = number.toString()
                val four = text.indexOf('4')
                number = (text.take(four) + '5' + "0".repeat(text.lastIndex - four)).toLong()
            }
            prefix.trim() + (number++).toString().padStart(digits, '0') + suffix.trim()
        }
    }
}

internal data class TableDraft(
    val name: String = "",
    val roomCount: String = "",
    val roomRule: NumberingRule = NumberingRule(),
    val hasBeds: Boolean = true,
    val bedCount: String = "2",
    val bedRule: NumberingRule = NumberingRule(suffix = "床"),
) {
    fun prepare(): TableLayout {
        val base = name.trim().let { if (it.endsWith(".xlsx", ignoreCase = true)) it.dropLast(5).trim() else it }
        require(base.isNotBlank() && base.length <= 80 &&
            base.none { it.isISOControl() || it in "\\/:*?\"<>|" }
        ) { "请输入 1 至 80 字的有效表名" }
        val rooms = count(roomCount, "房间数")
        val beds = if (hasBeds) count(bedCount, "每房床数") else 1
        require(rooms * beds <= MAX_TABLE_ROWS) { "一张表最多生成 $MAX_TABLE_ROWS 个登记位置" }
        return TableLayout(
            "$base.xlsx", roomRule.labels(rooms, "房号"),
            if (hasBeds) bedRule.labels(beds, "床号") else emptyList(),
        )
    }

    private fun count(value: String, label: String): Int =
        value.toIntOrNull()?.takeIf { it in 1..MAX_TABLE_ROWS }
            ?: throw IllegalArgumentException("${label}须在 1 到 $MAX_TABLE_ROWS 之间")
}

internal data class TableLayout(val name: String, val rooms: List<String>, val beds: List<String>) {
    val rowCount: Int get() = rooms.size * beds.size.coerceAtLeast(1)
}
