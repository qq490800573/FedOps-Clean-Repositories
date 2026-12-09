package com.fedops.data

import org.json.JSONObject

/** A bounded parser for declared provider-side CSV values. */
internal class PreparedCsvColumn private constructor(
    private val indices: List<Int>,
    private val trim: Boolean,
    private val lowercase: Boolean,
    private val categories: Map<String, Double>?,
    private val operators: List<DeclaredNumericOperators.Step>,
    private val strictMinimum: Double?,
) {
    fun read(row: List<String>): Float {
        val raw = indices.asSequence().map { row[it] }.firstOrNull { it.isNotEmpty() }
            ?: error("PREPARED_REQUIRED_VALUE_MISSING")
        val value = DeclaredNumericOperators.encode(raw, categories, trim, lowercase)
        require(strictMinimum == null || value > strictMinimum) { "PREPARED_STRICT_MINIMUM" }
        return DeclaredNumericOperators.transform(value, operators)
    }

    companion object {
        fun parse(name: String, header: List<String>, rule: JSONObject): PreparedCsvColumn {
            require(rule.keys().asSequence().toSet() ==
                setOf("aliases", "trim", "lowercase", "categories", "operators", "strictMinimum"))
            val aliases = rule.getJSONArray("aliases")
            require(aliases.length() in 1..32 && aliases.getString(0) == name)
            val names = List(aliases.length()) { aliases.getString(it) }
            require(names.all { it.isNotBlank() } && names.distinct().size == names.size)
            val indices = names.map(header::indexOf).filter { it >= 0 }
            require(indices.isNotEmpty()) { "PREPARED_CSV_COLUMN_MISSING" }
            val categories = if (rule.isNull("categories")) null else rule.getJSONObject("categories").let { map ->
                require(map.length() in 1..1024)
                map.keys().asSequence().associateWith { number(map.get(it)) }
            }
            val ops = rule.getJSONArray("operators")
            require(ops.length() <= 32)
            val steps = List(ops.length()) { i ->
                val op = ops.getJSONObject(i)
                val operation = op.getString("operation")
                val noArgument = operation in setOf("identity", "float32")
                require(operation in setOf("identity", "float32", "add", "subtract", "multiply", "divide", "require-min", "require-max"))
                require(op.keys().asSequence().toSet() ==
                    if (noArgument) setOf("operation") else setOf("operation", "argument"))
                DeclaredNumericOperators.Step(operation, if (noArgument) null else number(op.get("argument")))
            }
            val minimum = if (rule.isNull("strictMinimum")) null else number(rule.get("strictMinimum"))
            val trim = rule.get("trim") as? Boolean ?: error("PREPARED_COLUMN_BOOLEAN_REQUIRED")
            val lowercase = rule.get("lowercase") as? Boolean ?: error("PREPARED_COLUMN_BOOLEAN_REQUIRED")
            return PreparedCsvColumn(indices, trim, lowercase, categories, steps, minimum)
        }

        private fun number(value: Any): Double {
            require(value is Number)
            return value.toDouble().also { require(it.isFinite()) }
        }
    }
}
