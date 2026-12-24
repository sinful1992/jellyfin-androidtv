package org.jellyfin.playback.media3.exoplayer

/**
 * Puts silence in place of the TrueHD access units a decoder can't read after a bad join.
 *
 * Where two pieces of a film were joined, two major syncs follow each other. In some files the units right after the
 * second one are missing; in others the second sync itself is, and only a jump in the input timing shows the join. Either
 * way nothing up to the next major sync can be decoded. Every unit from the join on is held until that next one, whose
 * output timing says whether units are missing. If so, the held units are replaced one for one by silent ones with the
 * same input timing; the step in output timing then sits at the join, where it is allowed.
 * Only the sound of those is ours: what a receiver may act on (peak rate, dialogue level, gain) stays the film's own.
 * Anything else (no unit missing, another stream format, a unit that can't be parsed) passes through untouched.
 *
 * Same output as task278/tools/fillrun.py in the team repo.
 */
class TrueHdJoinRepair(
	private val silences: List<Silence>,
	private val onFill: (timeUs: Long, units: Int) -> Unit = { _, _ -> },
) {
	/** One access unit: [size] bytes of [data] from [offset], and the time it came with. */
	class AccessUnit(val data: ByteArray, val offset: Int, val size: Int, val timeUs: Long)

	/** Silent units of one stream format, the first one a major sync and the only one. */
	class Silence private constructor(val units: List<ByteArray>) {
		companion object {
			/** The silent units in [track], or null when it isn't a run of units that pass all their own checks. */
			fun parse(track: ByteArray): Silence? = runCatching {
				val units = ArrayList<ByteArray>()
				var pos = 0
				while (pos < track.size) {
					val size = ((track[pos].toInt() and 0xF shl 8) or (track[pos + 1].toInt() and 0xFF)) * 2
					require(size >= 8 && pos + size <= track.size)
					units += track.copyOfRange(pos, pos + size)
					pos += size
				}
				require(units.isNotEmpty() && isMajor(units[0], 0, units[0].size))
				require(units.drop(1).none { isMajor(it, 0, it.size) })
				val substreams = substreams(units[0])
				require(units.all { unit -> isIntact(unit, substreams) && layout(unit, substreams).subs.all { it.checked } })
				Silence(units)
			}.getOrNull()
		}
	}

	private val held = ArrayList<AccessUnit>()
	private var filler: Silence? = null // set while units are held
	private var format: Silence? = null // the silence that fits the stream, as of its last sync
	private var samples = UNIT_SAMPLES
	private var sinceSync = 0
	private var lastOutput = -1
	private var lastInput = -1
	private var jumped = false

	fun reset() {
		held.clear()
		filler = null
		format = null
		samples = UNIT_SAMPLES
		sinceSync = 0
		lastOutput = -1
		lastInput = -1
		jumped = false
	}

	/** Takes the next unit of the stream, and gives [emit] every unit that is ready to be sent on, in order. */
	fun push(unit: AccessUnit, emit: (AccessUnit) -> Unit) {
		if (silences.isEmpty()) return emit(unit)
		val input = u16(unit.data, unit.offset + 2)
		val step = if (lastInput < 0) 0 else (input - lastInput) and 0xFFFF
		lastInput = input
		val output = if (isMajor(unit.data, unit.offset, unit.size)) outputTiming(unit) else -1
		if (output < 0) {
			sinceSync++
			if (!jumped && step in MAX_STEP * samples + 1 until 0x8000) {
				jumped = true
				if (filler == null) filler = format
			}
			val current = filler ?: return emit(unit)
			held += unit.copy()
			if (held.size > current.units.size) release(emit)
			return
		}

		val joined = lastOutput >= 0 && sinceSync == 0
		val current = filler
		val next = if (current == null) unit else finish(unit, output, current, emit)
		lastOutput = output
		sinceSync = 0
		jumped = false
		samples = UNIT_SAMPLES shl (unit.data[unit.offset + 8].toInt() and 0x70 shr 4)
		format = silences.find { matches(unit, it) }
		filler = if (joined) format else null
		if (filler == null) emit(next) else held += next.copy()
	}

	/** Gives [emit] the held units as they came: the stream ends, or there is nothing to repair. */
	fun release(emit: (AccessUnit) -> Unit) {
		filler = null
		held.forEach(emit)
		held.clear()
	}

	/** Sends on what was held up to the major sync [after]; returns the unit to use as that sync. */
	private fun finish(after: AccessUnit, output: Int, silence: Silence, emit: (AccessUnit) -> Unit): AccessUnit {
		val missing = (output - lastOutput - (sinceSync + 1) * samples).toShort().toInt()
		val fillable = sinceSync > 0 && missing % samples == 0 && missing / samples in 1..MAX_MISSING
		// The stream comes from a file: whatever is wrong in it, play it as it is.
		@Suppress("TooGenericExceptionCaught")
		val filled = if (!fillable) null else try {
			fill(after, output, silence)
		} catch (_: RuntimeException) {
			null
		}
		if (filled == null) {
			release(emit)
			return after
		}
		onFill(held[0].timeUs, held.size)
		held.clear()
		filler = null
		filled.dropLast(1).forEach(emit)
		return filled.last()
	}

	/** The silent units for the held ones, then [after] with a changed check; null when a check in the film fails. */
	private fun fill(after: AccessUnit, output: Int, silence: Silence): List<AccessUnit>? {
		val substreams = substreams(silence.units[0])
		val first = held[0].bytes()
		val last = after.bytes()
		if (!matches(after, silence) || !isIntact(first, substreams) || !isIntact(last, substreams)) return null
		val sync = isMajor(first, 0, first.size)
		if (sync && !restartsEverywhere(first) || !restartsEverywhere(last)) return null

		val header = (if (sync) first else last).let { it.copyOfRange(4, directoryStart(it, 0, it.size)) }
		val base = output - held.size * samples
		val out = held.mapIndexedTo(ArrayList()) { k, old ->
			// Each restart header carries a check of the sound before it: the first keeps that of the sync it replaces.
			// Where that sync is missing, the piece before has ended itself and zeros follow, as on a disc.
			val checks = if (k > 0) null else if (sync) soundChecks(first) else IntArray(substreams)
			var bytes = retime(dressed(silence.units[k], old.bytes(), header, substreams), substreams, u16(old.data, old.offset + 2), base + k * samples, checks)
			// The filler ends the way a disc ends a piece, so the sound before the next sync is not checked.
			if (k == held.lastIndex) bytes = withEndMark(bytes, substreams)
			AccessUnit(bytes, 0, bytes.size, old.timeUs)
		}
		val bytes = retime(last, substreams, u16(last, 2), output, IntArray(substreams))
		out += AccessUnit(bytes, 0, bytes.size, after.timeUs)
		return out
	}

	private fun AccessUnit.bytes() = data.copyOfRange(offset, offset + size)
	private fun AccessUnit.copy() = AccessUnit(bytes(), 0, size, timeUs)

	private class Sub(val start: Int, val end: Int, val checked: Boolean)
	private class Layout(val directoryEnd: Int, val subs: List<Sub>)

	companion object {
		const val UNIT_SAMPLES = 40

		/** More units missing than this is another kind of splice: leave it alone. */
		const val MAX_MISSING = 8

		/** A step in input timing above this many units is a join. Normal steps in the films seen stay under 3 units. */
		private const val MAX_STEP = 5

		/** Bytes that must match for silence to fit into the film: the sync word and format, not the peak data rate. */
		private const val FORMAT_START = 4
		private const val FORMAT_END = 18
		private const val MIN_SYNC_SIZE = 40

		/** Bit position, in a substream, of the check of the sound before it. */
		private const val SOUND_CHECK = 2 + 14 + 16 + 4 + 4 + 4 + 4 + 23 + 4 + 5 + 5 + 5 + 1

		/** What a disc writes in every substream at the end of a piece, just before the check bytes. */
		private val END_MARK = byteArrayOf(0xD2.toByte(), 0x34, 0xE0.toByte(), 0x00)

		private fun table(poly: Int) = IntArray(256) { v ->
			(0 until 8).fold(v) { c, _ -> if (c and 0x80 != 0) (c shl 1 xor poly) and 0xFF else c shl 1 }
		}

		private val CRC_63 = table(0x63)
		private val CRC_1D = table(0x1D)

		private fun u8(d: ByteArray, o: Int) = d[o].toInt() and 0xFF
		private fun u16(d: ByteArray, o: Int) = (u8(d, o) shl 8) or u8(d, o + 1)
		private fun put16(d: ByteArray, o: Int, v: Int) {
			d[o] = (v shr 8).toByte()
			d[o + 1] = v.toByte()
		}

		private fun isMajor(d: ByteArray, o: Int, size: Int) = size >= MIN_SYNC_SIZE && TrueHdMatPacker.isMajorSync(d, o)
		private fun substreams(sync: ByteArray, o: Int = 0) = u8(sync, o + 20) shr 4

		private fun matches(unit: AccessUnit, silence: Silence): Boolean {
			val other = silence.units[0]
			return (FORMAT_START until FORMAT_END).all { unit.data[unit.offset + it] == other[it] } &&
				substreams(unit.data, unit.offset) == substreams(other)
		}

		private fun directoryStart(d: ByteArray, o: Int, size: Int): Int {
			if (!isMajor(d, o, size)) return 4
			return 4 + 28 + if (d[o + 29].toInt() and 1 != 0) 2 + (u8(d, o + 30) shr 4) * 2 else 0
		}

		/** Output timing in the first substream's restart header, or -1 when it has none or doesn't fit in the unit. */
		private fun outputTiming(unit: AccessUnit): Int {
			val end = unit.offset + unit.size
			var pos = unit.offset + directoryStart(unit.data, unit.offset, unit.size)
			repeat(substreams(unit.data, unit.offset)) {
				if (pos >= end) return -1
				pos += if (unit.data[pos] < 0) 4 else 2
			}
			if (pos + 4 > end || u8(unit.data, pos) shr 6 != 3) return -1
			return u16(unit.data, pos + 2)
		}

		private fun layout(unit: ByteArray, substreams: Int): Layout {
			var pos = directoryStart(unit, 0, unit.size)
			val words = IntArray(substreams) { u16(unit, pos).also { word -> pos += if (word and 0x8000 != 0) 4 else 2 } }
			var start = pos
			val subs = words.map { word ->
				val end = pos + (word and 0xFFF) * 2
				require(end >= start + 4 && end <= unit.size)
				Sub(start, end, word and 0x2000 != 0).also { start = end }
			}
			return Layout(pos, subs)
		}

		private fun headerNibble(unit: ByteArray, directoryEnd: Int): Int {
			var x = (u8(unit, 0) and 0xF) xor u8(unit, 1) xor u8(unit, 2) xor u8(unit, 3)
			for (i in directoryStart(unit, 0, unit.size) until directoryEnd) x = x xor u8(unit, i)
			return ((x shr 4) xor x) and 0xF xor 0xF
		}

		private fun putHeaderNibble(unit: ByteArray, directoryEnd: Int) {
			unit[0] = ((u8(unit, 0) and 0xF) or (headerNibble(unit, directoryEnd) shl 4)).toByte()
		}

		/** Parity and check sum that belong in the last two bytes of a substream, as one 16 bit value. */
		private fun endChecks(sub: ByteArray): Int {
			var parity = 0xA9
			var crc = 0x3C
			for (i in 0 until sub.size - 2) parity = parity xor u8(sub, i)
			for (i in 0 until sub.size - 3) crc = CRC_63[crc xor u8(sub, i)]
			return (parity shl 8) or (crc xor u8(sub, sub.size - 3))
		}

		/** Whether the sync header's own check sum (CRC-16, polynomial 0x2D) is right. */
		private fun hasIntactHeader(sync: ByteArray): Boolean {
			val end = directoryStart(sync, 0, sync.size)
			var crc = 0
			for (i in 4 until end - 4) {
				crc = crc xor (u8(sync, i) shl 8)
				repeat(8) { crc = if (crc and 0x8000 != 0) (crc shl 1 xor 0x2D) and 0xFFFF else crc shl 1 }
			}
			return crc xor u16(sync, end - 4) == u16(sync, end - 2)
		}

		private fun hasRestart(sub: ByteArray) = u8(sub, 0) shr 6 == 3

		/** Length in bits of the restart header at the start of [sub], without its check sum. */
		private fun restartBits(sub: ByteArray) = SOUND_CHECK + 8 + 16 + 6 * ((u8(sub, 5) shr 4) + 1)

		private fun restartChecksum(sub: ByteArray, end: Int): Int {
			val whole = end / 8
			var crc = CRC_1D[u8(sub, 0) and 0x3F]
			for (i in 1 until whole - 1) crc = CRC_1D[crc xor u8(sub, i)]
			crc = crc xor u8(sub, whole - 1)
			for (i in 0 until end % 8) {
				crc = crc shl 1
				if (crc and 0x100 != 0) crc = crc xor 0x11D
				crc = crc xor (u8(sub, whole) shr (7 - i) and 1)
			}
			return crc
		}

		private fun get8(d: ByteArray, bit: Int) = u16(d, bit shr 3) shr (8 - bit % 8) and 0xFF
		private fun put8(d: ByteArray, bit: Int, v: Int) {
			val shift = 8 - bit % 8
			put16(d, bit shr 3, u16(d, bit shr 3) and (0xFF shl shift).inv() or (v shl shift))
		}

		/** Whether every check in the unit that can be computed is right. */
		private fun isIntact(unit: ByteArray, substreams: Int): Boolean {
			val layout = layout(unit, substreams)
			if (headerNibble(unit, layout.directoryEnd) != u8(unit, 0) shr 4) return false
			if (isMajor(unit, 0, unit.size) && !hasIntactHeader(unit)) return false
			return layout.subs.all {
				val sub = unit.copyOfRange(it.start, it.end)
				(!it.checked || endChecks(sub) == u16(sub, sub.size - 2)) &&
					(!hasRestart(sub) || restartBits(sub).let { end -> restartChecksum(sub, end) == get8(sub, end) })
			}
		}

		private fun restartsEverywhere(sync: ByteArray) =
			layout(sync, substreams(sync)).subs.all { hasRestart(sync.copyOfRange(it.start, it.end)) }

		private fun soundChecks(sync: ByteArray) =
			layout(sync, substreams(sync)).subs.map { get8(sync.copyOfRange(it.start, it.end), SOUND_CHECK) }.toIntArray()

		/**
		 * The sound of [unit] with the film's own data around it: [header] when it is a major sync, and the second words
		 * (gain updates) of [film]'s directory. Data after the substreams is left out.
		 */
		private fun dressed(unit: ByteArray, film: ByteArray, header: ByteArray, substreams: Int): ByteArray {
			val layout = layout(unit, substreams)
			layout(film, substreams) // throws when the film's directory doesn't fit in its unit
			val out = ByteArray(unit.size + header.size + substreams * 2)
			unit.copyInto(out, 0, 0, 4)
			var size = 4
			if (isMajor(unit, 0, unit.size)) {
				header.copyInto(out, size)
				size += header.size
			}
			var from = directoryStart(unit, 0, unit.size)
			var extra = directoryStart(film, 0, film.size)
			repeat(substreams) {
				val word = u16(unit, from)
				from += if (word and 0x8000 != 0) 4 else 2
				val hasExtra = u16(film, extra) and 0x8000 != 0
				put16(out, size, (word and 0x7FFF) or (if (hasExtra) 0x8000 else 0))
				size += 2
				if (hasExtra) {
					put16(out, size, u16(film, extra + 2))
					size += 2
				}
				extra += if (hasExtra) 4 else 2
			}
			val directoryEnd = size
			unit.copyInto(out, size, layout.directoryEnd, layout.subs.last().end)
			size += layout.subs.last().end - layout.directoryEnd
			put16(out, 0, (size / 2) or (u8(out, 0) and 0xF0 shl 8))
			putHeaderNibble(out, directoryEnd)
			return out.copyOf(size)
		}

		/** [unit] with other timing, and in its restart headers other checks of the sound before when [checks] is given. */
		private fun retime(unit: ByteArray, substreams: Int, input: Int, output: Int, checks: IntArray?): ByteArray {
			val out = unit.copyOf()
			put16(out, 2, input)
			val layout = layout(out, substreams)
			layout.subs.forEachIndexed { k, it ->
				val sub = out.copyOfRange(it.start, it.end)
				if (!hasRestart(sub)) return@forEachIndexed
				if (checks != null) put8(sub, SOUND_CHECK, checks[k])
				put16(sub, 2, output)
				val end = restartBits(sub)
				put8(sub, end, restartChecksum(sub, end))
				if (it.checked) put16(sub, sub.size - 2, endChecks(sub))
				sub.copyInto(out, it.start)
			}
			putHeaderNibble(out, layout.directoryEnd)
			return out
		}

		/** [unit] with the mark for the end of a piece in every substream, before its check bytes. */
		private fun withEndMark(unit: ByteArray, substreams: Int): ByteArray {
			val layout = layout(unit, substreams)
			val out = ByteArray(unit.size + substreams * END_MARK.size)
			unit.copyInto(out, 0, 0, layout.directoryEnd)
			var word = directoryStart(unit, 0, unit.size)
			var pos = layout.directoryEnd
			layout.subs.forEachIndexed { k, it ->
				val sub = unit.copyOfRange(it.start, it.end).copyOf(it.end - it.start + END_MARK.size)
				END_MARK.copyInto(sub, it.end - it.start - 2)
				put16(sub, sub.size - 2, endChecks(sub))
				sub.copyInto(out, pos)
				pos += sub.size
				val old = u16(unit, word)
				put16(out, word, (old and 0xF000) or ((old and 0xFFF) + (k + 1) * END_MARK.size / 2))
				word += if (old and 0x8000 != 0) 4 else 2
			}
			unit.copyInto(out, pos, layout.subs.last().end)
			put16(out, 0, (out.size / 2) or (u8(out, 0) and 0xF0 shl 8))
			putHeaderNibble(out, layout.directoryEnd)
			return out
		}
	}
}
