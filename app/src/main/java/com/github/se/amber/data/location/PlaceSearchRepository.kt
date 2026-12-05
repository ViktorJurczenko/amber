// Written by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

package com.github.se.amber.data.location

import com.github.se.amber.model.location.FoundPlace
import com.github.se.amber.model.location.GeoLocation

/**
 * Finds real places from what the user types, so a media's location is always a point on the map
 * and never a free-form name such as "Grandma's house".
 */
fun interface PlaceSearchRepository {

  /**
   * Real places matching [query], best match first, at most a handful. Each has its coordinates and
   * a readable [GeoLocation.placeName]: its address when known (e.g. "Rte Cantonale, 1015
   * Lausanne"), else its name. A blank [query] finds nothing.
   *
   * The returned [Result] fails if the search can't be done: no connection, the search service
   * unavailable, or too many searches today.
   */
  suspend fun search(query: String): Result<List<GeoLocation>>

  /**
   * Like [search], but each place keeps its own name ("Migros", "EPFL") apart from its address, and
   * the places around [near] come first.
   *
   * @param query what the user typed.
   * @param near where to look first, e.g. the circle's saved places; places further away can still
   *   come, after the nearer ones. Null to search without a preference.
   * @return the places found, or a failure as for [search]. By default, [search]'s places with no
   *   address apart, for a search that can't tell names and addresses apart.
   */
  suspend fun searchNear(query: String, near: GeoLocation?): Result<List<FoundPlace>> =
      search(query).map { places -> places.map { FoundPlace(it) } }
}
