package org.jellyfin.androidtv.preference

import org.jellyfin.sdk.api.client.ApiClient

/**
 * Repository to access special preference stores.
 */
class PreferencesRepository(
	private val api: ApiClient,
	private val userSettingPreferences: UserSettingPreferences,
) {
	private val libraryPreferences = mutableMapOf<String, LibraryPreferences>()

	suspend fun loadLibraryPreferences(preferencesId: String): LibraryPreferences {
		val store = libraryPreferences[preferencesId] ?: LibraryPreferences(preferencesId, api)

		libraryPreferences[preferencesId] = store

		if (store.shouldUpdate) store.update()

		return store
	}

	suspend fun onSessionChanged() {
		userSettingPreferences.update()

		libraryPreferences.clear()
	}
}
