package com.simplecalc.app.calc

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.text.DecimalFormatSymbols

/** Etat de la calculatrice. L'expression est gardee BRUTE (zeros initiaux preserves). */
class CalcState {
    var expr by mutableStateOf("")
        private set
    var preview by mutableStateOf("")
        private set
    var history by mutableStateOf("")
        private set
    var error by mutableStateOf(false)
        private set
    private var fresh = false

    private fun isOp(c: Char) = c == '+' || c == '-' || c == '×' || c == '÷'

    private fun lastNumberStart(): Int {
        var i = expr.length
        while (i > 0 && (expr[i - 1].isDigit() || expr[i - 1] == '.')) i--
        return i
    }

    fun clear() {
        expr = ""; preview = ""; history = ""; error = false; fresh = false
    }

    private fun startNewIfNeeded() {
        if (error || fresh) { expr = ""; history = ""; error = false; fresh = false }
    }

    private fun update() {
        val hasOp = expr.drop(1).any { isOp(it) || it == '%' || it == '(' } || expr.contains('%')
        preview = if (hasOp) (Engine.evaluate(expr) ?: "") else ""
        if (preview == expr) preview = ""
    }

    fun digit(d: Char) {
        startNewIfNeeded()
        if (expr.length >= 40) return
        val last = expr.lastOrNull()
        if (last == ')' || last == '%') expr += "×"
        expr += d
        update()
    }

    fun dot() {
        startNewIfNeeded()
        if (expr.length >= 40) return
        val last = expr.lastOrNull()
        if (last == ')' || last == '%') expr += "×"
        val st = lastNumberStart()
        if (expr.substring(st).contains('.')) return
        expr += if (st == expr.length) "0." else "."
        update()
    }

    fun op(c: Char) {
        if (error) clear()
        fresh = false
        val last = expr.lastOrNull()
        when {
            expr.isEmpty() -> if (c == '-') expr = "-"
            last == '(' -> if (c == '-') expr += "-"
            last != null && isOp(last) -> {
                if (c == '-' && (last == '×' || last == '÷')) expr += c
                else if (expr.length > 1) expr = expr.dropLast(1) + c
            }
            else -> if (expr.length < 40) expr += c
        }
        update()
    }

    fun percent() {
        if (error) return
        fresh = false
        val last = expr.lastOrNull() ?: return
        if (last.isDigit() || last == ')' || last == '%') expr += "%"
        update()
    }

    fun paren() {
        if (error) clear()
        fresh = false
        if (expr.length >= 40) return
        val open = expr.count { it == '(' } - expr.count { it == ')' }
        val last = expr.lastOrNull()
        expr += when {
            last == null || isOp(last) || last == '(' -> "("
            open > 0 -> ")"
            else -> "×("
        }
        update()
    }

    fun toggleSign() {
        if (error) return
        fresh = false
        val st = lastNumberStart()
        if (st == expr.length) return
        val prev = expr.getOrNull(st - 1)
        val pp = expr.getOrNull(st - 2)
        expr = when {
            prev == null || prev == '(' || prev == '×' || prev == '÷' ->
                expr.substring(0, st) + "-" + expr.substring(st)
            prev == '-' && (pp == null || pp == '(' || isOp(pp)) ->
                expr.substring(0, st - 1) + expr.substring(st)
            prev == '-' -> expr.substring(0, st - 1) + "+" + expr.substring(st)
            prev == '+' -> expr.substring(0, st - 1) + "-" + expr.substring(st)
            else -> expr
        }
        update()
    }

    fun backspace() {
        if (error) { clear(); return }
        fresh = false
        expr = expr.dropLast(1)
        update()
    }

    /**
     * Touche "=". Calcule normalement. Retourne la saisie BRUTE si elle est composee
     * uniquement de >= 8 chiffres tapes (candidat code), sinon null.
     */
    fun calculate(): String? {
        if (expr.isEmpty() || error) return null
        val cand = if (!fresh && expr.length >= 8 && expr.all { it in '0'..'9' }) expr else null
        val r = Engine.evaluate(expr)
        if (r == null) {
            error = true; preview = ""
            return null
        }
        history = expr
        expr = r
        fresh = true
        preview = ""
        return cand
    }

    companion object {
        private val DEC = DecimalFormatSymbols.getInstance().decimalSeparator
        private val NUM = Regex("\\d+(\\.\\d*)?")

        fun display(s: String): String {
            val out = NUM.replace(s) { m ->
                val t = m.value
                val dot = t.indexOf('.')
                val ip = if (dot < 0) t else t.substring(0, dot)
                val fp = if (dot < 0) "" else t.substring(dot)
                val g = if (ip.length > 3 && !ip.startsWith("0"))
                    ip.reversed().chunked(3).joinToString("\u202F").reversed() else ip
                g + fp.replace('.', DEC)
            }
            return out.replace('-', '−')
        }
    }
}
