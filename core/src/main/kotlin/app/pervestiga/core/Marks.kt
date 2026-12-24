package app.pervestiga.core

import kotlin.math.abs

/** How a cell's last run went, as its left edge says it: it worked, it failed, it is running, its code changed since, it hasn't run. */
enum class EdgeState { Ok, Failed, Running, Stale, None }

/** An even eight-sided cut of half-size `s` around (0, 0): what elsewhere is a dot. */
fun stud(s: Double): List<Pt> { val c = abs(s) * 0.42; return listOf(Pt(-c, -s), Pt(c, -s), Pt(s, -c), Pt(s, c), Pt(c, s), Pt(-c, s), Pt(-s, c), Pt(-s, -c)) }
