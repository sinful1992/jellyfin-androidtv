plugins {
	alias(libs.plugins.aboutlibraries)
	alias(libs.plugins.android.application)
	alias(libs.plugins.kotlin.compose)
	alias(libs.plugins.kotlin.serialization)
}

android {
	namespace = "org.jellyfin.androidtv"
	compileSdk = libs.versions.android.compileSdk.get().toInt()

	defaultConfig {
		minSdk = libs.versions.android.minSdk.get().toInt()
		targetSdk = libs.versions.android.targetSdk.get().toInt()

		// Release version
		applicationId = namespace
		versionName = project.getVersionName()
		versionCode = getVersionCode(versionName!!)
	}

	buildFeatures {
		buildConfig = true
		viewBinding = true
		compose = true
		resValues = true
	}

	compileOptions {
		isCoreLibraryDesugaringEnabled = true
	}

	signingConfigs {
		val keystoreFile = getProperty("keystore.file")
		val keystorePassword = getProperty("keystore.password")
		val signingKeyAlias = getProperty("signing.key.alias")
		val signingKeyPassword = getProperty("signing.key.password")

		if (keystoreFile != null && keystorePassword != null && signingKeyAlias != null && signingKeyPassword != null) {
			create("release") {
				storeFile = file(keystoreFile)
				storePassword = keystorePassword
				keyAlias = signingKeyAlias
				keyPassword = signingKeyPassword
			}
		}
	}

	dependenciesInfo {
		includeInBundle = false
		includeInApk = false
	}

	buildTypes {
		release {
			isMinifyEnabled = true
			isShrinkResources = true
			proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")

			// Set package names used in various XML files
			resValue("string", "app_id", namespace!!)
			resValue("string", "app_search_suggest_authority", "${namespace}.content")
			resValue("string", "app_search_suggest_intent_data", "content://${namespace}.content/intent")

			// Set flavored application name
			resValue("string", "app_name", "@string/app_name_release")

			// Empty for the build people actually use, so its client name and its server-side
			// display-preferences key are exactly upstream's. Every other build type sets this and
			// is thereby a separate client to the server. See AppModule and DisplayPreferencesStore.
			buildConfigField("String", "VARIANT_TAG", "\"\"")

			// False for anything that leaves this machine. The flag draws development-only UI, and
			// SettingsPlaybackPlayerScreen gates the "New video player" option on it, so hardcoded
			// it made a signed release the one build that cannot reach the rewrite player — which
			// is a problem only for a release built to be used here rather than shipped.
			//
			// Asked for by name and off unless it is: -Pdevelopment.build=true, or DEVELOPMENT_BUILD
			// in the environment. A distribution build passes neither and is unchanged.
			buildConfigField("boolean", "DEVELOPMENT", (getProperty("development.build") == "true").toString())

			signingConfig = signingConfigs.findByName("release")
		}

		debug {
			// Use different application id to run release and debug at the same time
			applicationIdSuffix = ".debug"

			// Set package names used in various XML files
			resValue("string", "app_id", namespace + applicationIdSuffix)
			resValue("string", "app_search_suggest_authority", "${namespace + applicationIdSuffix}.content")
			resValue("string", "app_search_suggest_intent_data", "content://${namespace + applicationIdSuffix}.content/intent")

			// Set flavored application name
			resValue("string", "app_name", "@string/app_name_debug")

			buildConfigField("String", "VARIANT_TAG", "\"debug\"")

			buildConfigField("boolean", "DEVELOPMENT", (defaultConfig.versionCode!! < 100).toString())
		}

		// A release build you can actually install next to the other two, for answering "is it the
		// app or is it the debug build" without uninstalling anything.
		//
		// Debug builds carry every Compose diagnostic and no R8 pass, which on television hardware
		// is the difference between a home screen that scrolls and one that does not. This is the
		// same shrinking and optimisation a release gets, so a comparison against the debug build
		// is a fair one; it just carries its own application id and is signed with the local debug
		// key, so the real Jellyfin app it would otherwise collide with stays where it is.
		create("minified") {
			initWith(getByName("release"))
			matchingFallbacks += "release"

			applicationIdSuffix = ".minified"

			resValue("string", "app_id", namespace + applicationIdSuffix)
			resValue("string", "app_search_suggest_authority", "${namespace + applicationIdSuffix}.content")
			resValue("string", "app_search_suggest_intent_data", "content://${namespace + applicationIdSuffix}.content/intent")

			// Its own name on the launcher, or the one thing it exists for — opening the two side
			// by side — comes down to guessing which identical tile is which.
			resValue("string", "app_name", "@string/app_name_minified")

			// initWith(release) copies release's empty tag, which would leave this build sharing the
			// real app's display preferences on the server — the whole reason the A/B it exists for
			// could not be trusted. Overridden here so it is its own client.
			buildConfigField("String", "VARIANT_TAG", "\"minified\"")

			// Not false, unlike release, and this is the whole reason the build type can be used
			// for player work at all. SettingsPlaybackPlayerScreen gates the "New video player"
			// option on `playbackRewriteVideoEnabled || BuildConfig.DEVELOPMENT`; the preference
			// defaults to false, and applicationIdSuffix gives this build its own preferences, so
			// with DEVELOPMENT false the option is never drawn and a fresh install is stranded on
			// the legacy player with no way through the UI to leave it.
			//
			// This is a local diagnostic build that is never distributed, so it can say what the
			// debug build says about itself without the objection that applies to release.
			buildConfigField("boolean", "DEVELOPMENT", "true")

			signingConfig = signingConfigs.getByName("debug")
		}
	}

	// 69 values-* folders, 2.4 MB of translated strings, all of it shipped. shrinkResources does
	// not touch locales — only a filter does — so this is one of the few size findings that R8 was
	// never going to handle on its own.
	//
	// values/ is the default and is always kept whatever this list says, so the app can never end up
	// with no strings. Add a tag to the list to read the app in another language.
	//
	// Checked against the built APK rather than assumed: `aapt2 dump configurations` reports no
	// locale qualifier at all, so "en" does NOT carry values-en-rGB along with it — every one of
	// the 69 locale folders is gone, that one included. The only loss is British spellings, which
	// fall back to the English already in values/.
	androidResources {
		localeFilters += listOf("en")
	}

	lint {
		lintConfig = file("$rootDir/android-lint.xml")
		abortOnError = false
		checkDependencies = true
	}

	testOptions.unitTests.all {
		it.useJUnitPlatform()
		// One JVM per test class, two at a time: in one JVM the suite runs out of heap on GitHub's
		// runner (task 211, run 46687087426) and LibraryGridFocusTests hangs after FinalSizeFrameTests (task 208).
		it.forkEvery = 1
		it.maxParallelForks = 2
		it.maxHeapSize = "1g"
	}
	// Robolectric view tests (task 168) read the app's layouts, drawables and colour selectors.
	testOptions.unitTests.isIncludeAndroidResources = true
}

base.archivesName.set("jellyfin-androidtv-v${project.getVersionName()}")

tasks.register("versionTxt") {
	val path = layout.buildDirectory.asFile.get().resolve("version.txt")

	doLast {
		val versionString = "v${android.defaultConfig.versionName}=${android.defaultConfig.versionCode}"
		logger.info("Writing [$versionString] to $path")
		path.writeText("$versionString\n")
	}
}

dependencies {
	// Jellyfin
	implementation(projects.design)
	implementation(projects.playback.core)
	implementation(projects.playback.jellyfin)
	implementation(projects.playback.media3.exoplayer)
	implementation(projects.playback.media3.session)
	implementation(projects.preference)
	implementation(libs.jellyfin.sdk) {
		// Change version if desired
		val sdkVersion = findProperty("sdk.version")?.toString()
		when (sdkVersion) {
			"local" -> version { strictly("latest-SNAPSHOT") }
			"snapshot" -> version { strictly("master-SNAPSHOT") }
			"unstable-snapshot" -> version { strictly("openapi-unstable-SNAPSHOT") }
		}
	}

	// Kotlin
	implementation(libs.kotlinx.coroutines)
	implementation(libs.kotlinx.serialization.json)

	// Android(x)
	implementation(libs.androidx.core)
	implementation(libs.androidx.activity)
	implementation(libs.androidx.activity.compose)
	implementation(libs.androidx.fragment)
	implementation(libs.androidx.fragment.compose)
	implementation(libs.androidx.leanback.core)
	implementation(libs.androidx.leanback.preference)
	implementation(libs.androidx.navigation3.ui)
	implementation(libs.androidx.preference)
	implementation(libs.androidx.appcompat)
	implementation(libs.androidx.tvprovider)
	implementation(libs.androidx.constraintlayout)
	implementation(libs.androidx.recyclerview)
	implementation(libs.androidx.work.runtime)
	implementation(libs.bundles.androidx.lifecycle)
	implementation(libs.androidx.window)
	implementation(libs.androidx.cardview)
	implementation(libs.androidx.startup)
	implementation(libs.bundles.androidx.compose)
	implementation(libs.accompanist.permissions)

	// Dependency Injection
	implementation(libs.bundles.koin)

	// Media players
	implementation(libs.androidx.media3.exoplayer)
	implementation(libs.androidx.media3.datasource.okhttp)
	implementation(libs.androidx.media3.exoplayer.hls)
	implementation(libs.androidx.media3.ui)
	implementation(libs.jellyfin.androidx.media3.ffmpeg.decoder)
	implementation(libs.libass.media3)

	// Markdown
	implementation(libs.bundles.markwon)

	// Image utility
	implementation(libs.bundles.coil)

	// Crash Reporting
	implementation(libs.bundles.acra)

	// Licenses
	implementation(libs.aboutlibraries)

	// Logging
	implementation(libs.timber)
	implementation(libs.slf4j.timber)

	// Compatibility (desugaring)
	coreLibraryDesugaring(libs.android.desugar)

	// Testing
	testImplementation(libs.kotest.runner.junit5)
	testImplementation(libs.kotest.assertions)
	testImplementation(libs.mockk)
	testImplementation(libs.junit4)
	testRuntimeOnly(libs.junit.vintage.engine)
	testImplementation(libs.robolectric)
}
