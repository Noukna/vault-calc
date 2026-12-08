package com.simplecalc.app.calc

import java.math.BigDecimal
import java.math.MathContext

/** Evaluateur d'expressions maison (pas de eval/ScriptEngine). Precision BigDecimal. */
object Engine {
    private val MC = MathContext(15)
    private val DISPLAY_MC = MathContext(12)
    private val HUNDRED = BigDecimal(100)
    private val LIMIT = BigDecimal("1E15")

    private class Err : Exception()
    private class V(val v: BigDecimal, val pct: Boolean)

    private class Parser(val s: String) {
        var pos = 0
        fun peek(): Char? = if (pos < s.length) s[pos] else null

        fun expr(): V {
            var l = term()
            while (true) {
                val c = peek()
                if (c == '+' || c == '-') {
                    pos++
                    val r = term()
                    // "200 + 10%" = 220 : le pourcentage s'applique a la valeur de gauche
                    val rv = if (r.pct) l.v.multiply(r.v, MC) else r.v
                    l = V(if (c == '+') l.v.add(rv, MC) else l.v.subtract(rv, MC), false)
                } else break
            }
            return l
        }

        fun term(): V {
            var l = unary()
            while (true) {
                val c = peek()
                if (c == '×' || c == '÷') {
                    pos++
                    val r = unary()
                    l = if (c == '×') {
                        V(l.v.multiply(r.v, MC), false)
                    } else {
                        if (r.v.signum() == 0) throw Err()
                        V(l.v.divide(r.v, MC), false)
                    }
                } else if (c == '(') {
                    val r = unary()
                    l = V(l.v.multiply(r.v, MC), false)
                } else break
            }
            return l
        }

        fun unary(): V {
            val c = peek()
            if (c == '-') { pos++; val u = unary(); return V(u.v.negate(), u.pct) }
            if (c == '+') { pos++; return unary() }
            return postfix()
        }

        fun postfix(): V {
            var v = primary()
            var pct = false
            while (peek() == '%') {
                pos++
                v = v.divide(HUNDRED, MC)
                pct = true
            }
            return V(v, pct)
        }

        fun primary(): BigDecimal {
            if (peek() == '(') {
                pos++
                val e = expr()
                if (peek() != ')') throw Err()
                pos++
                return e.v
            }
            val st = pos
            while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
            if (st == pos) throw Err()
            return BigDecimal(s.substring(st, pos))
        }
    }

    private fun plain(v: BigDecimal): String {
        if (v.abs() >= LIMIT) throw Err()
        val r = v.round(DISPLAY_MC)
        val t = if (r.signum() == 0) BigDecimal.ZERO else r.stripTrailingZeros()
        return t.toPlainString()
    }

    /** Retourne le resultat en texte (point decimal) ou null si l'expression est invalide. */
    fun evaluate(src: String): String? {
        return try {
            var s = src
            while (s.isNotEmpty() && s.last() in "+-×÷") s = s.dropLast(1)
            if (s.isEmpty()) return null
            val open = s.count { it == '(' } - s.count { it == ')' }
            if (open > 0) s += ")".repeat(open)
            val p = Parser(s)
            val v = p.expr()
            if (p.pos != s.length) return null
            plain(v.v)
        } catch (e: Exception) {
            null
        }
    }
}
