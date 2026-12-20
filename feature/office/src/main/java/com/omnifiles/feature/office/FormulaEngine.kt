package com.omnifiles.feature.office

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.pow

/**
 * A small, strict formula engine. It only accepts formulas it fully understands, so we never write
 * something Excel would "repair". Supported: + - * / ^ %, parentheses, cell references (A1, $B$2) including other
 * sheets (Sheet2!A1, 'Q1 Sales'!B3), ranges as function arguments, and SUM, AVERAGE, MIN, MAX, COUNT, ABS, ROUND.
 */
internal object FormulaEngine {
    const val SUPPORTED = "+ - * / ^ %, cell references (also Sheet2!A1), ranges, SUM, AVERAGE, MIN, MAX, COUNT, ABS, ROUND"

    class Invalid(message: String) : Exception(message)

    private sealed interface Node {
        data class Num(val v: Double) : Node
        data class Ref(val sheet: String?, val row: Int, val col: Int) : Node
        data class Range(val sheet: String?, val r1: Int, val c1: Int, val r2: Int, val c2: Int) : Node
        data class Neg(val e: Node) : Node
        data class Pct(val e: Node) : Node
        data class Group(val e: Node) : Node
        data class Bin(val op: Char, val l: Node, val r: Node) : Node
        data class Fn(val name: String, val args: List<Node>) : Node
    }

    private val FUNCTIONS = setOf("SUM", "AVERAGE", "MIN", "MAX", "COUNT", "ABS", "ROUND")
    private val CELL = Regex("""^\$?([A-Za-z]{1,3})\$?(\d{1,7})$""")
    private val PLAIN_SHEET = Regex("^[A-Za-z_][A-Za-z0-9_.]*$")

    /**
     * Canonical form: no leading "=", functions and cell references upper case, no spaces, and sheet names written exactly as the
     * workbook spells them (quoted when needed). Throws [Invalid] if the formula isn't fully understood.
     * [sheets] are the workbook's sheet names; a reference to any other sheet is rejected.
     */
    fun normalize(input: String, sheets: List<String> = emptyList()): String {
        val p = Parser(input.trim().removePrefix("="), sheets)
        val node = p.parseAll()
        checkRanges(node, allowed = false)
        return p.out.toString()
    }

    /** [lookup] gets the sheet name (null = the cell's own sheet), the 1-based row and the 0-based column. Null result = can't compute. */
    fun evaluate(normalized: String, sheets: List<String>, lookup: (sheet: String?, row: Int, col: Int) -> Double?): Double? =
        try {
            eval(Parser(normalized, sheets).parseAll(), lookup).takeIf { it.isFinite() }
        } catch (_: ArithmeticException) { null } catch (_: Invalid) { null }

    fun evaluate(normalized: String, lookup: (row: Int, col: Int) -> Double?): Double? =
        evaluate(normalized, emptyList()) { _, r, c -> lookup(r, c) }

    private fun quoteSheet(name: String): String {
        val looksLikeCell = CELL.matches(name) || Regex("^[Rr]\\d*[Cc]\\d*$").matches(name)
        return if (PLAIN_SHEET.matches(name) && !looksLikeCell) name else "'" + name.replace("'", "''") + "'"
    }

    private fun checkRanges(n: Node, allowed: Boolean) {
        when (n) {
            is Node.Range -> if (!allowed) throw Invalid("A range like A1:B2 can only be used inside a function")
            is Node.Neg -> checkRanges(n.e, false)
            is Node.Pct -> checkRanges(n.e, false)
            is Node.Group -> checkRanges(n.e, false)
            is Node.Bin -> { checkRanges(n.l, false); checkRanges(n.r, false) }
            is Node.Fn -> n.args.forEach { checkRanges(it, true) }
            else -> Unit
        }
    }

    private class Parser(val s: String, val sheets: List<String>) {
        var i = 0
        val out = StringBuilder() // the canonical text, built token by token in input order

        fun fail(m: String): Nothing = throw Invalid(m)
        fun peek(): Char? { while (i < s.length && s[i].isWhitespace()) i++; return s.getOrNull(i) }
        fun eat(c: Char) { out.append(c); i++ }
        fun expect(c: Char) { if (peek() != c) fail("Expected '$c'"); eat(c) }

        fun parseAll(): Node {
            val n = expr()
            if (peek() != null) fail("Unexpected '${s[i]}'")
            return n
        }

        fun expr(): Node {
            var l = term()
            while (peek() == '+' || peek() == '-') { val op = s[i]; eat(op); l = Node.Bin(op, l, term()) }
            return l
        }

        fun term(): Node {
            var l = power()
            while (peek() == '*' || peek() == '/') { val op = s[i]; eat(op); l = Node.Bin(op, l, power()) }
            return l
        }

        fun power(): Node {
            val base = unary()
            if (peek() == '^') { eat('^'); return Node.Bin('^', base, power()) }
            return base
        }

        fun unary(): Node = when (peek()) {
            '-' -> { eat('-'); Node.Neg(unary()) }
            '+' -> { eat('+'); unary() }
            else -> postfix()
        }

        fun postfix(): Node {
            var n = primary()
            while (peek() == '%') { eat('%'); n = Node.Pct(n) }
            return n
        }

        fun primary(): Node {
            val c = peek() ?: fail("The formula ends unexpectedly")
            return when {
                c == '(' -> { eat('('); val e = expr(); expect(')'); Node.Group(e) }
                c.isDigit() || c == '.' -> number()
                c == '\'' -> quotedSheetRef()
                c.isLetter() || c == '$' || c == '_' -> nameOrRef()
                else -> fail("Unexpected '$c'")
            }
        }

        fun number(): Node {
            val st = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            if (i < s.length && (s[i] == 'E' || s[i] == 'e')) {
                val j = i + 1
                val k = if (j < s.length && (s[j] == '+' || s[j] == '-')) j + 1 else j
                if (k < s.length && s[k].isDigit()) { i = k; while (i < s.length && s[i].isDigit()) i++ }
            }
            val text = s.substring(st, i)
            val v = text.toDoubleOrNull() ?: fail("Invalid number")
            out.append(text.uppercase())
            return Node.Num(v)
        }

        fun word(): String {
            val st = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '$' || s[i] == '_' || s[i] == '.')) i++
            return s.substring(st, i)
        }

        fun cell(w: String): Pair<Int, Int>? {
            val m = CELL.matchEntire(w) ?: return null
            val col = columnIndex(m.groupValues[1].uppercase())
            val row = m.groupValues[2].toInt()
            return if (col in 0..16383 && row in 1..1_048_576) row to col else null
        }

        /** 'My Sheet'!A1 */
        fun quotedSheetRef(): Node {
            i++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) fail("A sheet name is missing its closing quote")
                if (s[i] == '\'') { if (s.getOrNull(i + 1) == '\'') { sb.append('\''); i += 2; continue } else { i++; break } }
                sb.append(s[i]); i++
            }
            if (s.getOrNull(i) != '!') fail("Expected ! after the sheet name")
            return sheetThenCell(sb.toString())
        }

        fun sheetThenCell(name: String): Node {
            val canon = sheets.firstOrNull { it.equals(name, ignoreCase = true) } ?: fail("There is no sheet called \"$name\"")
            out.append(quoteSheet(canon)).append('!')
            i++ // the '!'
            return cellOrRange(canon, word())
        }

        fun cellOrRange(sheet: String?, first: String): Node {
            val a = cell(first) ?: fail("Unknown name $first")
            out.append(first.uppercase())
            if (peek() == ':') {
                eat(':')
                val second = word()
                val b = cell(second) ?: fail("Invalid range")
                out.append(second.uppercase())
                return Node.Range(sheet, minOf(a.first, b.first), minOf(a.second, b.second), maxOf(a.first, b.first), maxOf(a.second, b.second))
            }
            return Node.Ref(sheet, a.first, a.second)
        }

        fun nameOrRef(): Node {
            val w = word()
            if (s.getOrNull(i) == '!') return sheetThenCell(w)
            if (peek() == '(') {
                val name = w.uppercase()
                if (name !in FUNCTIONS) fail("Unsupported function $w")
                out.append(name); eat('(')
                val args = ArrayList<Node>()
                if (peek() != ')') {
                    args.add(expr())
                    while (peek() == ',') { eat(','); args.add(expr()) }
                }
                expect(')')
                val ok = when (name) { "ABS" -> args.size == 1; "ROUND" -> args.size == 2; else -> args.isNotEmpty() }
                if (!ok) fail("Wrong number of arguments for $name")
                return Node.Fn(name, args)
            }
            return cellOrRange(null, w)
        }
    }

    private fun eval(n: Node, lk: (String?, Int, Int) -> Double?): Double = when (n) {
        is Node.Num -> n.v
        is Node.Ref -> lk(n.sheet, n.row, n.col) ?: 0.0
        is Node.Range -> throw ArithmeticException()
        is Node.Neg -> -eval(n.e, lk)
        is Node.Pct -> eval(n.e, lk) / 100
        is Node.Group -> eval(n.e, lk)
        is Node.Bin -> {
            val a = eval(n.l, lk)
            val b = eval(n.r, lk)
            when (n.op) {
                '+' -> a + b
                '-' -> a - b
                '*' -> a * b
                '/' -> if (b == 0.0) throw ArithmeticException() else a / b
                else -> a.pow(b)
            }
        }
        is Node.Fn -> fn(n, lk)
    }

    private fun fn(n: Node.Fn, lk: (String?, Int, Int) -> Double?): Double {
        if (n.name == "ABS") return abs(eval(n.args[0], lk))
        if (n.name == "ROUND") {
            val x = eval(n.args[0], lk)
            val digits = eval(n.args[1], lk).toInt().coerceIn(-15, 15)
            if (!x.isFinite()) throw ArithmeticException()
            return BigDecimal(x).setScale(digits, RoundingMode.HALF_UP).toDouble()
        }
        val values = ArrayList<Double>()
        for (a in n.args) {
            if (a is Node.Range) {
                if ((a.r2 - a.r1 + 1).toLong() * (a.c2 - a.c1 + 1) > 1_000_000L) throw ArithmeticException()
                for (r in a.r1..a.r2) for (c in a.c1..a.c2) lk(a.sheet, r, c)?.let(values::add) // empty/text cells are skipped, as in Excel
            } else {
                values.add(eval(a, lk))
            }
        }
        return when (n.name) {
            "SUM" -> values.sum()
            "AVERAGE" -> if (values.isEmpty()) throw ArithmeticException() else values.sum() / values.size
            "MIN" -> values.minOrNull() ?: 0.0
            "MAX" -> values.maxOrNull() ?: 0.0
            else -> values.size.toDouble() // COUNT
        }
    }
}
