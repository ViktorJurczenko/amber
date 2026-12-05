// Written by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

package com.github.se.amber.data.location

/**
 * Holds a single [PlaceSearchRepository], built lazily by `factory` on first access.
 *
 * ViewModels should receive the repository as a constructor parameter (their factory reads it from
 * [default]), so tests can pass a fake instead. The default searches through the searchPlaces Cloud
 * Function, so the default Firebase app must be initialized before [repository] is first accessed.
 */
class PlaceSearchRepositoryProvider(
    factory: () -> PlaceSearchRepository = { FirebasePlaceSearchRepository() },
) {
  val repository: PlaceSearchRepository by lazy(factory)

  companion object {
    /** The app-wide instance. Don't use it in tests. */
    val default = PlaceSearchRepositoryProvider()
  }
}
