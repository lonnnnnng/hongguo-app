package com.duanju.player

/** 选集分组：每 30 集一组，长剧（几百集）不再整屏平铺。 */
object EpisodeGroups {
    const val SIZE = 30

    /** long: 分集可缺号，只生成实际有剧集的数值分组，避免按条数截掉末尾真实集号。 */
    fun forIndices(indices: List<Int>): List<IntRange> {
        val valid = indices.filter { it > 0 }
        val last = valid.maxOrNull() ?: return emptyList()
        return valid.map { ((it - 1) / SIZE) * SIZE + 1 }.distinct().sorted()
            .map { it..minOf(it + SIZE - 1, last) }
    }

    /** long: 小屏或大字体时减少列数，为集号和手指保留足够宽度，常规屏仍沿用六列。 */
    fun columns(widthDp: Int, fontScale: Float): Int =
        ((widthDp - 32) / (54f * fontScale.coerceAtLeast(1f))).toInt().coerceIn(3, 6)

    fun ranges(total: Int): List<IntRange> {
        if (total <= 0) return emptyList()
        val out = ArrayList<IntRange>((total + SIZE - 1) / SIZE)
        var start = 1
        while (start <= total) {
            out.add(start..minOf(start + SIZE - 1, total))
            start += SIZE
        }
        return out
    }

    fun label(range: IntRange): String =
        if (range.first == range.last) "${range.first}" else "${range.first}-${range.last}"

    fun groupOf(episode: Int, total: Int): IntRange? =
        ranges(total).firstOrNull { episode in it }
}
