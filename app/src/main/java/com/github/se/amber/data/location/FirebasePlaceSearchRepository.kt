// Written by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

package com.github.se.amber.data.location

import com.github.se.amber.model.location.FoundPlace
import com.github.se.amber.model.location.GeoLocation
import com.github.se.amber.model.location.pointOrNull
import com.google.firebase.functions.FirebaseFunctions
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.tasks.await

/**
 * [PlaceSearchRepository] backed by the searchPlaces Cloud Function, which holds the Places API
 * key. Only what the user typed, the point to search around and the app's language are sent; the
 * function doesn't store them.
 *
 * @param functions the Firebase Functions instance.
 * @param language the app's language, for the names of the places: "fr" in French, "en" otherwise,
 *   the only two the function accepts.
 */
class FirebasePlaceSearchRepository(
    private val functions: FirebaseFunctions = FirebaseFunctions.getInstance(),
    private val language: () -> String = { appLanguage(Locale.getDefault()) },
) : PlaceSearchRepository {

  /** The places found, each named by its address, for the lists that show one line per place. */
  override suspend fun search(query: String): Result<List<GeoLocation>> =
      searchNear(query, near = null).map { places -> places.map(FoundPlace::withAddressAsName) }

  override suspend fun searchNear(query: String, near: GeoLocation?): Result<List<FoundPlace>> {
    if (query.isBlank()) return Result.success(emptyList())
    return try {
      val callable = functions.getHttpsCallable(FUNCTION)
      callable.setTimeout(PLACE_SEARCH_TIMEOUT_SECONDS, TimeUnit.SECONDS)
      val data =
          buildMap<String, Any> {
            put(QUERY, query.trim())
            put(LANGUAGE, language())
            near?.pointOrNull()?.let { (lat, lng) -> put(NEAR, mapOf(LAT to lat, LNG to lng)) }
          }
      val response = callable.call(data).await().data as? Map<*, *>
      val places = response?.get(PLACES) as? List<*>
      places?.let {
        Result.success(it.mapNotNull { place -> (place as? Map<*, *>)?.toFoundPlace() })
      } ?: Result.failure(IOException("The place search gave an answer the app can't read"))
    } catch (exception: CancellationException) {
      throw exception
    } catch (exception: Exception) {
      Result.failure(exception)
    }
  }

  /** A place of the function's answer, or null without a name and two numbers. */
  private fun Map<*, *>.toFoundPlace(): FoundPlace? {
    val name = (this[NAME] as? String)?.takeIf { it.isNotBlank() } ?: return null
    val lat = (this[LAT] as? Number)?.toDouble() ?: return null
    val lng = (this[LNG] as? Number)?.toDouble() ?: return null
    return FoundPlace(
        location = GeoLocation(lat = lat, lng = lng, placeName = name),
        address = (this[ADDRESS] as? String)?.takeIf { it.isNotBlank() },
    )
  }

  internal companion object {
    const val FUNCTION = "searchPlaces"
    const val QUERY = "query"
    const val NEAR = "near"
    const val LANGUAGE = "language"
    const val PLACES = "places"
    const val NAME = "name"
    const val ADDRESS = "address"
    const val LAT = "lat"
    const val LNG = "lng"

    /** The app's languages, as the function expects them; any other phone language gets "en". */
    private const val FRENCH = "fr"
    private const val ENGLISH = "en"

    /** The language to ask the names in, for a phone set to [locale]. */
    fun appLanguage(locale: Locale): String = if (locale.language == FRENCH) FRENCH else ENGLISH
  }
}

/**
 * How long the app waits for the places. Longer than the function waits for Google
 * (PLACES_TIMEOUT_MS), so it can still answer "unavailable" in time.
 */
internal const val PLACE_SEARCH_TIMEOUT_SECONDS = 15L
