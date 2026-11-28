package org.jellyfin.androidtv.ui.home

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.leanback.app.RowsSupportFragment
import androidx.leanback.widget.ClassPresenterSelector
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.OnItemViewClickedListener
import androidx.leanback.widget.OnItemViewSelectedListener
import androidx.leanback.widget.Presenter
import androidx.leanback.widget.Row
import androidx.leanback.widget.RowPresenter
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.androidtv.constant.CustomMessage
import org.jellyfin.androidtv.constant.HomeSectionType
import org.jellyfin.androidtv.constant.ImageType
import org.jellyfin.androidtv.constant.QueryType
import org.jellyfin.androidtv.data.model.DataRefreshService
import org.jellyfin.androidtv.data.repository.CustomMessageRepository
import org.jellyfin.androidtv.data.repository.NotificationsRepository
import org.jellyfin.androidtv.data.repository.UserViewsRepository
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.preference.UserSettingPreferences
import org.jellyfin.androidtv.ui.GridButton
import org.jellyfin.androidtv.ui.browsing.CompositeClickedListener
import org.jellyfin.androidtv.ui.browsing.CompositeSelectedListener
import org.jellyfin.androidtv.ui.itemhandling.BaseRowItem
import org.jellyfin.androidtv.ui.itemhandling.ItemLauncher
import org.jellyfin.androidtv.ui.itemhandling.ItemRowAdapter
import org.jellyfin.androidtv.ui.itemhandling.refreshItem
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.playback.AudioEventListener
import org.jellyfin.androidtv.ui.playback.MediaManager
import org.jellyfin.androidtv.ui.presentation.CardPresenter
import org.jellyfin.androidtv.ui.presentation.MutableObjectAdapter
import org.jellyfin.androidtv.ui.presentation.CustomRowHeaderPresenter
import org.jellyfin.androidtv.ui.presentation.PositionableListRowPresenter
import org.jellyfin.androidtv.util.ImageHelper
import org.jellyfin.androidtv.util.KeyProcessor
import org.jellyfin.androidtv.util.PlaybackHelper
import org.jellyfin.androidtv.util.NavTrace
import org.jellyfin.androidtv.util.StartupRowsTrace
import org.jellyfin.androidtv.util.StartupTrace
import org.jellyfin.androidtv.util.apiclient.EmptyResponse
import org.jellyfin.playback.core.PlaybackManager
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.sockets.subscribe
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.LibraryChangedMessage
import org.jellyfin.sdk.model.api.UserDataChangedMessage
import org.koin.android.ext.android.inject
import timber.log.Timber
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

/**
 * The height of a home screen card. With a 16:9 box that puts four and a half of them across the
 * usable width of a 960dp screen, leaving the last one cut by the edge to say the row goes on.
 */
private const val HOME_CARD_HEIGHT = 104

class HomeRowsFragment : RowsSupportFragment(), AudioEventListener, View.OnKeyListener {
	private val api by inject<ApiClient>()
	private val playbackManager by inject<PlaybackManager>()
	private val mediaManager by inject<MediaManager>()
	private val notificationsRepository by inject<NotificationsRepository>()
	private val userRepository by inject<UserRepository>()
	private val userPreferences by inject<UserPreferences>()
	private val userSettingPreferences by inject<UserSettingPreferences>()
	private val userViewsRepository by inject<UserViewsRepository>()
	private val dataRefreshService by inject<DataRefreshService>()
	private val customMessageRepository by inject<CustomMessageRepository>()
	private val navigationRepository by inject<NavigationRepository>()
	private val itemLauncher by inject<ItemLauncher>()
	private val keyProcessor by inject<KeyProcessor>()
	private val playbackHelper by inject<PlaybackHelper>()

	private val helper by lazy { HomeFragmentHelper(requireContext(), userRepository, userPreferences) }

	// Data
	private var currentItem: BaseRowItem? = null
	private var currentRow: ListRow? = null
	private var justLoaded = true

	// Special rows
	private val notificationsRow by lazy { NotificationsHomeFragmentRow(lifecycleScope, notificationsRepository) }
	private val nowPlaying by lazy { HomeFragmentNowPlayingRow(lifecycleScope, playbackManager, mediaManager) }
	private val hero by lazy { HomeFragmentHeroRow(lifecycleScope, api, navigationRepository, playbackHelper) }

	private val _focusedItem = MutableStateFlow<BaseItemDto?>(null)

	/** The item on the selected card, or null while the hero (or a row with no item) is selected. */
	val focusedItem: StateFlow<BaseItemDto?> = _focusedItem.asStateFlow()

	/** The hero row once loaded. The home screen draws it; the row in this list only holds the focus. */
	val heroRow: StateFlow<HomeHeroRow?> get() = hero.rowState

	/** How the list is tuned for row moves (task 203); read once, the switch is for test builds on the box. */
	private val tuning by lazy {
		homeGridTuning(resources.displayMetrics.heightPixels, readHomeTuningProperty()).also {
			android.util.Log.i("HomeRowsFragment", "home list tuning $it")
		}
	}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)

		// The info block sits above this list, so the selected row goes to the top of the list and the
		// rows before it scroll out of the list's own bounds, where the list clips them.
		verticalGridView?.apply {
			setPadding(paddingLeft, 0, paddingRight, paddingBottom)
			tuning.itemViewCacheSize?.let(::setItemViewCacheSize)
			tuning.extraLayoutSpacePx?.let(::setExtraLayoutSpace)
			tuning.itemPrefetch?.let { layoutManager?.isItemPrefetchEnabled = it }
		}
		rowTitleHeight = verticalGridView?.let(::measureRowTitle) ?: 0
		rowsOverlap = (HomeRowsOverlap.value * resources.displayMetrics.density).roundToInt()
		alignSelectedRow(heroSelected = true)
	}

	/** Height of a row's title above its cards, measured from leanback's own header view. */
	private var rowTitleHeight = 0

	/** [HomeRowsOverlap] in pixels: how far this list starts above the bottom of the info block. */
	private var rowsOverlap = 0
	private var alignedForHero: Boolean? = null

	/**
	 * Leanback lines a row up by its cards, so a selected row at the top of the list had its title
	 * above the list's edge, clipped away. A card row is placed one title lower so its title shows;
	 * the hero row (one pixel, no title) sits [rowsOverlap] down, below the info block, so the first
	 * row's title shows under it where it did before the list reached up into the button strip.
	 */
	private fun alignSelectedRow(heroSelected: Boolean) {
		if (alignedForHero == heroSelected) return
		alignedForHero = heroSelected
		setAlignment(homeRowAlignment(heroSelected, rowTitleHeight, rowsOverlap))
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)

		// The hero is a row like any other as far as leanback is concerned, so that it scrolls away
		// under the cards rather than sitting over them, but it is not a row of cards and is not
		// presented like one.
		adapter = MutableObjectAdapter<Row>(ClassPresenterSelector().apply {
			addClassPresenter(HomeHeroRow::class.java, HomeHeroRowPresenter(hero::onAction))
			addClassPresenter(Row::class.java, PositionableListRowPresenter())
		})

		lifecycleScope.launch(Dispatchers.IO) {
			val currentUser = withTimeout(30.seconds) {
				userRepository.currentUser.filterNotNull().first()
			}

			// Start out with default sections
			val homesections = userSettingPreferences.activeHomesections

			// Make sure the rows are empty
			val rows = mutableListOf<HomeFragmentRow>()

			// Check for coroutine cancellation
			if (!isActive) return@launch

			// Actually add the sections
			for (section in homesections) when (section) {
				HomeSectionType.LATEST_MEDIA -> rows.add(helper.loadRecentlyAdded(userViewsRepository.views.first()))
				HomeSectionType.LIBRARY_TILES_SMALL -> rows.add(HomeFragmentViewsRow(small = false))
				HomeSectionType.LIBRARY_BUTTONS -> rows.add(HomeFragmentViewsRow(small = true))
				HomeSectionType.RESUME -> rows.add(helper.loadResumeVideo())
				HomeSectionType.RESUME_AUDIO -> rows.add(helper.loadResumeAudio())
				HomeSectionType.RESUME_BOOK -> Unit // Books are not (yet) supported
				HomeSectionType.ACTIVE_RECORDINGS -> Unit // Live TV is not supported
				HomeSectionType.NEXT_UP -> rows.add(helper.loadNextUp())
				HomeSectionType.LIVE_TV -> Unit // Live TV is not supported

				HomeSectionType.NONE -> Unit
			}

			// Add sections to layout
			withContext(Dispatchers.Main) {
				// The home screen is a stack of mixed rows: Continue watching holds episodes next
				// to films, Next up holds series artwork next to episode stills. Sizing each card
				// from its own artwork gives those rows a ragged top and bottom edge and lets the
				// focused card grow over its neighbour. One wide box for all of them instead, at a
				// height that fits four and a half across so the row reads as continuing offscreen.
				val cardPresenter = CardPresenter(
					showInfo = true,
					imageType = ImageType.THUMB,
					staticHeight = HOME_CARD_HEIGHT,
					uniformAspect = false,
					fixedAspectRatio = ImageHelper.ASPECT_RATIO_16_9.toFloat(),
					quiet = true,
				).apply { staggerBody = tuning.staggerBody }

				// Add rows in order
				// The hero loads its own title and inserts itself at the top once it has one, so a
				// library with nothing new in it gets the rows on their own rather than a gap.
				hero.refresh(adapter as MutableObjectAdapter<Row>, onAdded = ::onHeroAdded)
				notificationsRow.addToRowsAdapter(requireContext(), cardPresenter, adapter as MutableObjectAdapter<Row>)
				nowPlaying.addToRowsAdapter(requireContext(), cardPresenter, adapter as MutableObjectAdapter<Row>)
				for (row in rows) row.addToRowsAdapter(requireContext(), cardPresenter, adapter as MutableObjectAdapter<Row>)
				traceFirstAnswers(adapter as MutableObjectAdapter<Row>)

				// Wire up Live TV sibling rows so the On Now row removes the buttons row when empty
				@Suppress("UNCHECKED_CAST")
				val rowsAdapter = adapter as MutableObjectAdapter<Row>
				for (i in 0 until rowsAdapter.size()) {
				}
			}
		}

		onItemViewClickedListener = CompositeClickedListener().apply {
			registerListener(ItemViewClickedListener())
			registerListener(notificationsRow::onItemClicked)
		}

		onItemViewSelectedListener = CompositeSelectedListener().apply {
			registerListener(ItemViewSelectedListener())
		}

		customMessageRepository.message
			.flowWithLifecycle(lifecycle, Lifecycle.State.RESUMED)
			.onEach { message ->
				when (message) {
					CustomMessage.RefreshCurrentItem -> refreshCurrentItem()
					else -> Unit
				}
			}.launchIn(lifecycleScope)

		lifecycleScope.launch {
			lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
				api.webSocket.subscribe<UserDataChangedMessage>()
					.onEach { refreshRows(force = true, delayed = false) }
					.launchIn(this)

				api.webSocket.subscribe<LibraryChangedMessage>()
					.onEach {
						refreshRows(force = true, delayed = false)
						// Something has just been added, which is the one thing the hero is about.
						refreshHero()
					}
					.launchIn(this)
			}
		}

		// Subscribe to Audio messages
		mediaManager.addAudioEventListener(this)
	}

	/** Start-up phases `home_first_row` and `home_rows_done` (task 171), from the rows' first answers. */
	@Suppress("DEPRECATION")
	private fun traceFirstAnswers(rowsAdapter: MutableObjectAdapter<Row>) {
		val rowAdapters = (0 until rowsAdapter.size()).mapNotNull { i -> (rowsAdapter.get(i) as? ListRow)?.adapter as? ItemRowAdapter }
		val trace = StartupRowsTrace(
			expected = rowAdapters.size,
			onFirstWithItems = { StartupTrace.phase("home_first_row") },
			onAll = { StartupTrace.phase("home_rows_done") },
		)
		for (rowAdapter in rowAdapters) {
			if (!rowAdapter.isCurrentlyRetrieving) {
				trace.answered(rowAdapter.size() > 0)
				continue
			}
			rowAdapter.setRetrieveFinishedListener(object : EmptyResponse(lifecycle) {
				override fun onResponse() = trace.answered(rowAdapter.size() > 0)
				override fun onError(exception: Exception) = trace.answered(false)
			})
		}
	}

	override fun onKey(v: View?, keyCode: Int, event: KeyEvent?): Boolean {
		if (event?.action != KeyEvent.ACTION_UP) return false
		return keyProcessor.handleKey(keyCode, currentItem, activity)
	}

	override fun onResume() {
		super.onResume()

		//React to deletion
		if (currentRow != null && currentItem != null && currentItem?.baseItem != null && currentItem!!.baseItem!!.id == dataRefreshService.lastDeletedItemId) {
			(currentRow!!.adapter as ItemRowAdapter).remove(currentItem)
			currentItem = null
			dataRefreshService.lastDeletedItemId = null
		}

		if (!justLoaded) {
			traceBackDrawn()
			//Re-retrieve anything that needs it but delay slightly so we don't take away gui landing
			refreshCurrentItem()
			refreshRows(traceBack = NavTrace.homeRowsPending())
			refreshHero()
		} else {
			justLoaded = false
		}

		// Update audio queue
		Timber.i("Updating audio queue in HomeFragment (onResume)")
		nowPlaying.update(requireContext(), adapter as MutableObjectAdapter<Row>)

		// The rows list can come up never measured when the activity is rebuilt from saved state,
		// which is what leaves the home screen showing its toolbar over nothing at all. The grid is
		// added to its container after that container has already been laid out, and the layout
		// pass that should follow never arrives: a dumpsys of the broken screen shows this view at
		// 0x0, still flagged invalidated, inside a container correctly sized to 1920x890 and with
		// the fragment resumed. Nothing frees it afterwards - d-pad input does not - so ask for the
		// pass here. Posted rather than called directly so it lands after whatever traversal is
		// already running instead of inside it, which is where the original request was lost.
		view?.let { rows ->
			if (rows.width == 0 || rows.height == 0) {
				Timber.i("Home rows came up unmeasured, requesting a layout pass")
				rows.post { rows.requestLayout() }
			}
		}
	}

	override fun onQueueStatusChanged(hasQueue: Boolean) {
		if (activity == null || requireActivity().isFinishing) return

		Timber.i("Updating audio queue in HomeFragment (onQueueStatusChanged)")
		nowPlaying.update(requireContext(), adapter as MutableObjectAdapter<Row>)
	}

	private fun refreshRows(force: Boolean = false, delayed: Boolean = true, traceBack: Boolean = false) {
		lifecycleScope.launch(Dispatchers.IO) {
			if (delayed) delay(1.5.seconds)

			// The delay outlives the visit when something is started from here straight away, and
			// the refresh then competes with the player for the network. Coming back runs it again.
			if (delayed && !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch

			var fired = 0
			val pending = mutableListOf<ItemRowAdapter>()
			repeat(adapter.size()) { i ->
				val rowAdapter = (adapter[i] as? ListRow)?.adapter as? ItemRowAdapter ?: return@repeat
				if (force) {
					rowAdapter.Retrieve()
					fired++
				} else if (rowAdapter.ReRetrieveIfNeeded()) {
					fired++
				}
				if (rowAdapter.isCurrentlyRetrieving) pending.add(rowAdapter)
			}
			if (traceBack) withContext(Dispatchers.Main) { traceBackRows(fired, pending) }
		}
	}

	/** `JFNav home_back_drawn` (task 176): the first frame of the rows after a Back to Home. */
	private fun traceBackDrawn() {
		val rows = view ?: return
		rows.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
			override fun onPreDraw(): Boolean {
				rows.viewTreeObserver.removeOnPreDrawListener(this)
				NavTrace.homeDrawn()
				return true
			}
		})
	}

	/** `JFNav home_back_rows` (task 176): once the row refreshes this Back started have answered. */
	private fun traceBackRows(fired: Int, pending: List<ItemRowAdapter>) {
		val trace = StartupRowsTrace(expected = pending.size, onFirstWithItems = {}, onAll = { NavTrace.homeRows(fired) })
		for (rowAdapter in pending) {
			// The answer can land between the check above and this listener: count each row once.
			val once = java.util.concurrent.atomic.AtomicBoolean(false)
			rowAdapter.setRetrieveFinishedListener(object : EmptyResponse(lifecycle) {
				override fun onResponse() { if (once.compareAndSet(false, true)) trace.answered(true) }
				override fun onError(exception: Exception) { if (once.compareAndSet(false, true)) trace.answered(false) }
			})
			if (!rowAdapter.isCurrentlyRetrieving && once.compareAndSet(false, true)) trace.answered(true)
		}
	}

	/**
	 * Draw the hero's shortlist again.
	 *
	 * The row refresh above only reaches rows of cards, and the hero is not one, so it is asked
	 * separately. The title on show and the order of the strip both carry across the new list, so
	 * coming back from a title lands back on it rather than on whatever the shortlist was dealt
	 * next.
	 *
	 * The insert is worth watching for here as well as on the first draw. A library with nothing
	 * unplayed in it opens without a hero at all, and the refresh that follows the first thing
	 * being added is the one that puts it on the screen — an insert like any other, and it needs
	 * the focus moving onto it just the same.
	 */
	private fun refreshHero() {
		@Suppress("UNCHECKED_CAST")
		hero.refresh(adapter as MutableObjectAdapter<Row>, onAdded = ::onHeroAdded)
	}

	/**
	 * Put the viewer on the hero the moment it arrives.
	 *
	 * The hero fetches its shortlist over the network and only inserts itself at the top once it
	 * has one, by which time leanback has handed the focus to whatever row happened to be first —
	 * Continue watching, usually — and the insert simply pushes that row down a place with the
	 * focus still on it. So the app opened on a card in the second row down, which is not what the
	 * top of the screen is for.
	 *
	 * Only while the viewer is still at the top of the screen. Further down than that and they went
	 * there deliberately, so they are left where they are. The row the insert displaced counts as
	 * the top, which does mean a single press landing inside the load window is overridden — that
	 * window is a fraction of a second, and the alternative is opening on a card every time.
	 */
	private fun onHeroAdded() {
		if (selectedPosition > 1) {
			// The viewer is further down and stays there, so the top of the screen keeps following
			// their card rather than switching to the hero they are not on.
			hero.row?.setSelected(false)
			return
		}

		// Leanback holds the selection as a number, and the number did not change: it was already 0
		// and the rows simply moved down underneath it. So it believes the top row is selected
		// already, asking it to select position 0 does nothing at all, and the focus stays on the
		// card it was sitting on — which is now a row further down. It has to be taken by hand.
		//
		// Not here, though. The insert has only just reached the adapter and the row has no view
		// yet, so this waits for the frame the row is first laid out in and takes the focus then.
		val grid = verticalGridView ?: return
		grid.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
			private var frames = 0

			override fun onPreDraw(): Boolean {
				if (!grid.isAttachedToWindow) {
					grid.viewTreeObserver.removeOnPreDrawListener(this)
					return true
				}

				// The row is laid out a frame or two after the insert reaches the adapter, and its
				// view can exist before it is attached; a focus request then does nothing. Keep
				// trying until the hero really holds the focus, for at most HERO_FOCUS_FRAMES frames,
				// and stop the moment the viewer has gone further down themselves.
				val hero = getRowViewHolder(0)?.view
				val step = heroStartFocusStep(
					selectedPosition = selectedPosition,
					heroReady = hero != null && hero.isAttachedToWindow,
					heroHasFocus = hero?.hasFocus() == true,
					frames = frames++,
				)
				val done = when (step) {
					HeroStartFocus.Take -> hero?.requestFocus() == true
					HeroStartFocus.Wait -> false
					HeroStartFocus.Stop -> true
				}
				if (done) grid.viewTreeObserver.removeOnPreDrawListener(this)
				return true
			}
		})
	}

	/** Whether [row] is the one the viewer is on, rather than one still filling itself in below. */
	private fun isSelectedRow(row: Row?): Boolean {
		val position = selectedPosition
		if (position < 0 || position >= adapter.size()) return false
		return adapter.get(position) === row
	}

	private fun refreshCurrentItem() {
		val adapter = currentRow?.adapter as? ItemRowAdapter ?: return
		val item = currentItem ?: return

		Timber.i("Refresh item ${item.getFullName(requireContext())}")
		adapter.refreshItem(api, this, item)
	}

	override fun onDestroyView() {
		// A new list gets its alignment set afresh.
		alignedForHero = null
		super.onDestroyView()
	}

	override fun onDestroy() {
		super.onDestroy()

		mediaManager.removeAudioEventListener(this)
	}

	private inner class ItemViewClickedListener : OnItemViewClickedListener {
		override fun onItemClicked(
			itemViewHolder: Presenter.ViewHolder?,
			item: Any?,
			rowViewHolder: RowPresenter.ViewHolder?,
			row: Row?,
		) {
			if (item !is BaseRowItem) return
			if (row !is ListRow) return
			@Suppress("UNCHECKED_CAST")
			itemLauncher.launch(item, row.adapter as MutableObjectAdapter<Any>, requireContext())
		}
	}

	private inner class ItemViewSelectedListener : OnItemViewSelectedListener {
		override fun onItemSelected(
			itemViewHolder: Presenter.ViewHolder?,
			item: Any?,
			rowViewHolder: RowPresenter.ViewHolder?,
			row: Row?,
		) {
			// A row announces its first item as it finishes loading, whether or not it is the row
			// being looked at, so a home screen still filling in fires a burst of these from rows
			// nobody is on. Only the row actually selected has any business saying what the screen
			// is doing.
			if (!isSelectedRow(row)) return

			// The hero has no items in the leanback sense, so nothing is passed here when it is
			// selected — the row itself is what says the viewer has arrived on it. The card closes
			// when they leave, because leanback keeps the selected row a fixed distance down the
			// screen and moving off the hero scrolls it up without taking it away. See
			// HomeHeroRow.selected.
			hero.row?.setSelected(row is HomeHeroRow)
			alignSelectedRow(heroSelected = row is HomeHeroRow)

			_focusedItem.value = if (row is ListRow && item is BaseRowItem) item.baseItem else null

			if (row !is ListRow || item !is BaseRowItem) {
				currentItem = null
			} else {
				currentItem = item
				currentRow = row

				val itemRowAdapter = row.adapter as? ItemRowAdapter
				itemRowAdapter?.loadMoreItemsIfNeeded(itemRowAdapter.indexOf(item))
			}
		}
	}
}

/** How many frames the home screen keeps trying to put the focus on a newly added hero. */
private const val HERO_FOCUS_FRAMES = 30

/** Where the selected row's cards sit from the top of the list: under their title, or at 0 for the hero. */
internal fun homeRowAlignment(heroSelected: Boolean, rowTitleHeight: Int, rowsOverlap: Int): Int =
	if (heroSelected) rowsOverlap.coerceAtLeast(0) else rowTitleHeight.coerceAtLeast(0)

private fun measureRowTitle(parent: ViewGroup): Int {
	val header = CustomRowHeaderPresenter().onCreateViewHolder(parent).view
	header.measure(
		View.MeasureSpec.makeMeasureSpec(parent.width.takeIf { it > 0 } ?: 1920, View.MeasureSpec.AT_MOST),
		View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
	)
	return header.measuredHeight
}

internal enum class HeroStartFocus { Take, Wait, Stop }

/**
 * One frame of putting the focus on a newly added hero at start: stop once the hero has it, once
 * the viewer has moved past the first card row themselves, or after [HERO_FOCUS_FRAMES] frames;
 * wait while its row is not attached yet; otherwise take it.
 */
internal fun heroStartFocusStep(selectedPosition: Int, heroReady: Boolean, heroHasFocus: Boolean, frames: Int): HeroStartFocus = when {
	heroHasFocus -> HeroStartFocus.Stop
	selectedPosition > 1 -> HeroStartFocus.Stop
	frames >= HERO_FOCUS_FRAMES -> HeroStartFocus.Stop
	!heroReady -> HeroStartFocus.Wait
	else -> HeroStartFocus.Take
}

/**
 * What the home list sets on its VerticalGridView and card presenter so a D-pad move between rows
 * does not build the row it brings in inside that move's frame (task 203). A null leaves leanback's
 * own default (the setter is not called).
 */
internal data class HomeGridTuning(
	val itemViewCacheSize: Int?,
	val extraLayoutSpacePx: Int?,
	val itemPrefetch: Boolean?,
	val staggerBody: Boolean,
)

/** The test-build switch read on the box: `adb shell setprop debug.jellyfin.home <spec>`, then restart the app. */
internal const val HOME_TUNING_PROPERTY = "debug.jellyfin.home"

/** Rows kept built when they scroll out, so Up after Down binds nothing: more than the home screen has. */
private const val HOME_ROW_CACHE = 12

/**
 * The tuning for a screen [screenHeightPx] tall. [override] is the switch's value: empty or null = the
 * default (rows kept, half a screen built beyond each edge); `off` = leanback's defaults; otherwise a
 * comma list of `cache=N`, `extra=N` (px) or `extra=Ns` (N tenths of a screen), `prefetch=0|1`,
 * `stagger=0|1` on top of the default. An unreadable entry is ignored.
 */
internal fun homeGridTuning(screenHeightPx: Int, override: String? = null): HomeGridTuning {
	val spec = override?.trim().orEmpty()
	if (spec == "off") return HomeGridTuning(null, null, null, false)
	var tuning = HomeGridTuning(
		itemViewCacheSize = HOME_ROW_CACHE,
		extraLayoutSpacePx = (screenHeightPx.coerceAtLeast(0)) / 2,
		itemPrefetch = null,
		staggerBody = false,
	)
	for (entry in spec.split(',')) {
		val key = entry.substringBefore('=', "").trim()
		val value = entry.substringAfter('=', "").trim()
		tuning = when (key) {
			"cache" -> value.toIntOrNull()?.takeIf { it >= 0 }?.let { tuning.copy(itemViewCacheSize = it) }
			"extra" -> when {
				value.endsWith("s") -> value.dropLast(1).toIntOrNull()?.takeIf { it >= 0 }
					?.let { tuning.copy(extraLayoutSpacePx = (screenHeightPx.coerceAtLeast(0).toLong() * it / 10).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
				else -> value.toIntOrNull()?.takeIf { it >= 0 }?.let { tuning.copy(extraLayoutSpacePx = it) }
			}
			"prefetch" -> when (value) { "0" -> tuning.copy(itemPrefetch = false); "1" -> tuning.copy(itemPrefetch = true); else -> null }
			"stagger" -> when (value) { "0" -> tuning.copy(staggerBody = false); "1" -> tuning.copy(staggerBody = true); else -> null }
			else -> null
		} ?: tuning
	}
	return tuning
}

/** The switch's value, or null when it is unset or can't be read. */
private fun readHomeTuningProperty(): String? = try {
	Class.forName("android.os.SystemProperties")
		.getMethod("get", String::class.java, String::class.java)
		.invoke(null, HOME_TUNING_PROPERTY, "") as? String
} catch (_: Exception) {
	null
}?.takeIf { it.isNotBlank() }
