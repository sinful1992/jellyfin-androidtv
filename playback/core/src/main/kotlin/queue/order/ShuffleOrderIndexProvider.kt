package org.jellyfin.playback.core.queue.order

internal class ShuffleOrderIndexProvider : OrderIndexProvider {
	private val nextIndices = mutableListOf<Int>()

	@Synchronized
	override fun reset() = nextIndices.clear()

	@Synchronized
	override fun provideIndices(
		amount: Int,
		size: Int,
		playedIndices: Collection<Int>,
		currentIndex: Int,
	): Collection<Int> {
		if (amount <= 0) return emptyList()

		// playedIndices can change on another thread while this runs, so it is only searched.
		val candidates = (0 until size).filter { it != currentIndex && it !in playedIndices }.toMutableSet()

		// Indices handed out before stay the next ones, unless they were played or removed since.
		nextIndices.retainAll(candidates)

		if (nextIndices.size < amount) {
			candidates.removeAll(nextIndices.toSet())
			nextIndices.addAll(candidates.shuffled().take(amount - nextIndices.size))
		}

		return nextIndices.take(amount)
	}

	@Synchronized
	override fun notifyRemoved(index: Int) {
		nextIndices.removeAll { it == index }
		nextIndices.replaceAll { if (it > index) it - 1 else it }
	}

	@Synchronized
	override fun useNextIndex() {
		if (nextIndices.isNotEmpty()) nextIndices.removeAt(0)
	}
}
