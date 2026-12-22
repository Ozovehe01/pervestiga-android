package app.pervestiga.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** Where a cell runs, against the web's own cases (tests/fixtures/place.ts). */
class PlaceTest {
    private val fx = Fixtures.json("place.json").jsonObject
    private fun cases(k: String) = fx[k]!!.jsonArray.map { it.jsonObject }
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content
    private fun JsonObject.place(k: String) = this[k]!!.jsonObject.let { p ->
        Place(PlaceKind.entries.first { it.name.equals(p.s("kind"), ignoreCase = true) }, p["gpu"]!!.jsonPrimitive.contentOrNull, p["minutes"]!!.jsonPrimitive.intOrNull)
    }

    @Test fun reads() { for (c in cases("read")) assertEquals(c.s("code"), c.place("want"), readPlace(c.s("language"), c.s("code"))) }

    @Test fun writes() {
        for (c in cases("write")) {
            assertEquals(c.s("want"), writePlace(c.s("language"), c.s("code"), c.place("place")))
            assertEquals(c.s("want"), writePlace(c.s("language"), c.s("want"), c.place("place")))
        }
    }

    @Test fun says() { for (c in cases("labels")) assertEquals(c.s("want"), placeLabel(c.place("place"))) }

    @Test fun offersWhatTheWebOffers() {
        assertEquals(fx["gpus"]!!.jsonArray.map { it.jsonObject }.map { Triple(it.s("id"), it.s("label"), it.s("for")) }, PLACE_GPUS.map { Triple(it.id, it.label, it.use) })
        assertEquals(fx["own"]!!.jsonArray.map { it.jsonObject }.map { Triple(it.s("id"), it.s("label"), it.s("for")) }, OWN_GPUS.map { Triple(it.id, it.label, it.use) })
        assertEquals(fx["minutes"]!!.jsonArray.map { it.jsonPrimitive.intOrNull }, PLACE_MINUTES)
    }
}
