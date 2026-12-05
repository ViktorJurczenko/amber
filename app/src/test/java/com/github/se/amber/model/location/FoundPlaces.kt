// Written by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

package com.github.se.amber.model.location

import com.github.se.amber.data.location.PlaceSearchRepository

/** An address the place search could give for a place in Lausanne, to show under its name. */
const val LAUSANNE_ADDRESS = "Place de la Gare, 1003 Lausanne"

/** These places as the place search finds them, without an address: for fake searches in tests. */
fun List<GeoLocation>.found(): List<FoundPlace> = map { FoundPlace(it) }

/**
 * A fake place search for a screen that searches with [PlaceSearchRepository.searchNear], answering
 * with [answer]. The one-line [PlaceSearchRepository.search] fails, so a test notices if the screen
 * calls it instead.
 */
fun placeSearchNear(
    answer: suspend (query: String, near: GeoLocation?) -> Result<List<FoundPlace>>
): PlaceSearchRepository =
    object : PlaceSearchRepository {
      override suspend fun search(query: String): Result<List<GeoLocation>> =
          error("this screen searches with searchNear")

      override suspend fun searchNear(query: String, near: GeoLocation?) = answer(query, near)
    }
