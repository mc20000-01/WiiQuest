package com.wbb.questbridge

/** One raw reading from the balance board bridge. */
data class BoardReading(
    val seq: Long,
    val t: Double,
    val topLeft: Float,
    val topRight: Float,
    val bottomLeft: Float,
    val bottomRight: Float,
) {
    val total: Float get() = topLeft + topRight + bottomLeft + bottomRight

    /** -1 (left) .. +1 (right). */
    val balanceX: Float get() {
        if (total < 2f) return 0f
        return (((topRight + bottomRight) - (topLeft + bottomLeft)) / total).coerceIn(-1f, 1f)
    }

    /** -1 (back/heels) .. +1 (forward/toes). */
    val balanceY: Float get() {
        if (total < 2f) return 0f
        return (((topLeft + topRight) - (bottomLeft + bottomRight)) / total).coerceIn(-1f, 1f)
    }

    fun isValid(): Boolean = seq >= 0 && t.isFinite() &&
        listOf(topLeft, topRight, bottomLeft, bottomRight).all { it.isFinite() && it >= 0f && it <= 150f }

    companion object {
        fun fromJson(json: org.json.JSONObject): BoardReading = BoardReading(
            seq = json.optLong("seq", -1L),
            t = json.optDouble("t", Double.NaN),
            topLeft = json.optDouble("top_left", Double.NaN).toFloat(),
            topRight = json.optDouble("top_right", Double.NaN).toFloat(),
            bottomLeft = json.optDouble("bottom_left", Double.NaN).toFloat(),
            bottomRight = json.optDouble("bottom_right", Double.NaN).toFloat(),
        )
    }
}

enum class Channel(val label: String) {
    NONE("None"),
    BALANCE_X("Lean left/right"),
    BALANCE_Y("Lean forward/back"),
    TOP_LEFT("Top-left cell"),
    TOP_RIGHT("Top-right cell"),
    BOTTOM_LEFT("Bottom-left cell"),
    BOTTOM_RIGHT("Bottom-right cell"),
    TOTAL_WEIGHT("Total weight"),
}

fun Channel.valueFrom(r: BoardReading): Float = when (this) {
    Channel.NONE -> 0f
    Channel.BALANCE_X -> r.balanceX
    Channel.BALANCE_Y -> r.balanceY
    Channel.TOP_LEFT -> r.topLeft
    Channel.TOP_RIGHT -> r.topRight
    Channel.BOTTOM_LEFT -> r.bottomLeft
    Channel.BOTTOM_RIGHT -> r.bottomRight
    Channel.TOTAL_WEIGHT -> r.total
}
