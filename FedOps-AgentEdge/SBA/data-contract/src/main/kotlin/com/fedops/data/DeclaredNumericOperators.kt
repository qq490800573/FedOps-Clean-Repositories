package com.fedops.data

/** Pure, bounded numeric operators. No task identity or implicit preprocessing. */
object DeclaredNumericOperators {
    data class Step(val operation: String, val argument: Double? = null)
    fun transform(value: Double, steps: List<Step>): Float {
        require(value.isFinite() && steps.size <= 32) { "INVALID_NUMERIC_INPUT" }
        var x = value
        for (step in steps) {
            val a = step.argument
            require(a == null || a.isFinite()) { "INVALID_OPERATOR_ARGUMENT" }
            x = when (step.operation) {
                "identity" -> { require(a == null); x }
                "add" -> x + requireNotNull(a)
                "subtract" -> x - requireNotNull(a)
                "multiply" -> x * requireNotNull(a)
                "divide" -> { require(a != null && a != 0.0); x / a }
                "require-min" -> { require(a != null && x >= a); x }
                "require-max" -> { require(a != null && x <= a); x }
                "float32" -> { require(a == null); x.toFloat().toDouble() }
                else -> error("UNSUPPORTED_NUMERIC_OPERATOR")
            }
            require(x.isFinite()) { "NONFINITE_OPERATOR_RESULT" }
        }
        return x.toFloat().also { require(it.isFinite()) { "FLOAT32_OVERFLOW" } }
    }
    fun encode(raw: String, categorical: Map<String, Double>?, trim: Boolean, lowercase: Boolean): Double {
        val s = (if (trim) raw.trim() else raw).let { if (lowercase) it.lowercase(java.util.Locale.ROOT) else it }
        val value = if (categorical != null) categorical[s] ?: error("UNKNOWN_CATEGORY")
                    else s.toDoubleOrNull() ?: error("INVALID_NUMBER")
        require(value.isFinite()) { "INVALID_NUMBER" }
        return value
    }
}
