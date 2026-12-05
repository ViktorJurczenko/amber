// Written by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

package com.github.se.amber.model.location

import com.github.se.amber.data.location.PlaceSearchRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FoundPlaceTest {

  private val renens = GeoLocation(lat = 46.53, lng = 6.58, placeName = "Renens")
  private val lausanne = GeoLocation(lat = 46.51, lng = 6.62, placeName = "Lausanne")

  @Test
  fun theCenterOfPlaces_isTheMiddleOfTheirPoints_leavingOutPlacesThatArentOne() {
    val center =
        listOf(renens, lausanne, GeoLocation(placeName = "Grandma's house"), GeoLocation(0.0, 0.0))
            .centerOrNull()

    val (renensLat, renensLng) = checkNotNull(renens.pointOrNull())
    val (lausanneLat, lausanneLng) = checkNotNull(lausanne.pointOrNull())
    val (centerLat, centerLng) = checkNotNull(center?.pointOrNull())
    assertEquals((renensLat + lausanneLat) / 2, centerLat, DELTA)
    assertEquals((renensLng + lausanneLng) / 2, centerLng, DELTA)
    assertNull("a center is a point, not a named place", center?.placeName)
    assertEquals(renens.copy(placeName = null), listOf(renens).centerOrNull())
  }

  @Test
  fun withAddressAsName_namesTheLocationByItsAddress_orKeepsItsNameWithoutOne() {
    val migros = GeoLocation(lat = 46.5372, lng = 6.588, placeName = "Migros")

    assertEquals(
        migros.copy(placeName = LAUSANNE_ADDRESS),
        FoundPlace(migros, LAUSANNE_ADDRESS).withAddressAsName(),
    )
    assertEquals(migros, FoundPlace(migros).withAddressAsName())
  }

  @Test
  fun aSearchThatOnlyGivesLocations_findsPlacesWithoutAnAddress_whateverThePoint() {
    val search = PlaceSearchRepository { Result.success(listOf(renens, lausanne)) }

    val found = runBlocking { search.searchNear("Lau", near = renens) }.getOrThrow()

    assertEquals(listOf(renens, lausanne).found(), found)
  }

  @Test
  fun withoutAPointThereIsNoCenter() {
    assertNull(emptyList<GeoLocation>().centerOrNull())
    assertNull(listOf(GeoLocation(placeName = "Grandma's house")).centerOrNull())
  }

  private companion object {
    const val DELTA = 1e-9
  }
}
