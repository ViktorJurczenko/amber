// Written by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

package com.github.se.amber.model.location

/**
 * A place the place search found: where it is, named by its own name ("EPFL", "Migros"), and its
 * address to tell apart places of the same name. Only [location] is saved: the address is shown in
 * the list of places found, never stored, as a GeoLocation only holds lat, lng and placeName.
 *
 * @property location the place's point, with its name as [GeoLocation.placeName].
 * @property address its full address ("Rte Cantonale, 1015 Lausanne, Switzerland"), or null when
 *   the search gave none.
 */
data class FoundPlace(val location: GeoLocation, val address: String? = null) {

  /**
   * Its location named by its address ("Rte Cantonale, 1015 Lausanne, Switzerland"), or by its own
   * name without one: for a list that shows one line per place, where the address tells apart
   * places of the same name, and for a saved place, whose own name is the family's.
   */
  fun withAddressAsName(): GeoLocation = location.copy(placeName = address ?: location.placeName)
}

/**
 * The middle of these places' points, to search around them: the circle's saved places are where
 * the family usually goes. Null when none of them is a point on the map.
 *
 * Averaging degrees is close enough here: the places of one circle are a few kilometers apart, and
 * the search only looks around this point first.
 */
fun List<GeoLocation>.centerOrNull(): GeoLocation? {
  val points = mapNotNull { it.pointOrNull() }
  if (points.isEmpty()) return null
  return GeoLocation(
      lat = points.map { it.first }.average(),
      lng = points.map { it.second }.average(),
  )
}
