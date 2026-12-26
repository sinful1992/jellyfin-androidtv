package org.jellyfin.playback.media3.exoplayer

import android.util.Log
import androidx.media3.exoplayer.audio.AudioSink
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

/**
 * The samples are short cuts of real films (48 kHz Atmos, in the two stream formats seen). join-hole-0229 and join-hole-0406
 * (Monsters University) have a unit missing after a join, join-clean-0351 has a join with none missing. In join-lost-cars
 * and rata-100m51s the piece after the join has lost its own first sync. The sums are those of task278/tools/fillrun.py's
 * output for the same input, which FFmpeg decodes without an error or warning.
 */
private class Hole(val name: String, val run: IntRange, val sha: String)

private val holes = listOf(
	Hole("join-hole-0229", 132 until 256, "fe427cfc4436a25b4ca6714d0fcc4e85988f60936b3bac8e4d5b78fe7f14cd45"),
	Hole("join-hole-0406", 192 until 256, "e69ad54518c4f626c643bea64ebf22b87cc54e76ed54c3eef18999f8d543a0a3"),
	Hole("join-lost-cars", 261 until 383, "c7eaea94c4a5dd980e616f2f2b84a3bd57dfca32d62cb6bacaac917a5e7d356d"),
	Hole("rata-100m51s", 257 until 383, "d397a7ee4807cbbe13565edaef5582aa6c801889e3f7f1b4f07c00fe453e1772"),
)

private fun sample(name: String) = checkNotNull(TrueHdJoinRepairTests::class.java.getResourceAsStream("/$name.thd")).use { it.readBytes() }
private val silenceFiles = listOf("0017", "0027").map { File("src/main/res/raw/truehd_silence_48k_$it.thd") }
private val stored = silenceFiles.map { checkNotNull(TrueHdJoinRepair.Silence.parse(it.readBytes())) }
private fun split(d: ByteArray) = Thd.units(d).map { (pos, size) -> d.copyOfRange(pos, pos + size) }.toList()
private fun join(units: List<ByteArray>) = units.fold(ByteArray(0)) { a, b -> a + b }

/** The check sum of a sync header of 32 bytes (CRC-16, polynomial 0x2D), as its last two bytes hold it. */
private fun headerSum(sync: ByteArray): List<Byte> {
	var crc = 0
	for (i in 4 until 32) {
		crc = crc xor (sync[i].toInt() and 0xFF shl 8)
		repeat(8) { crc = if (crc and 0x8000 != 0) (crc shl 1 xor 0x2D) and 0xFFFF else crc shl 1 }
	}
	return listOf((crc shr 8 xor sync[32].toInt()).toByte(), (crc xor sync[33].toInt()).toByte())
}

private class Repaired(val units: List<ByteArray>, val times: List<Long>, val fills: List<Pair<Long, Int>>) {
	val bytes get() = join(units)
}

private fun repair(units: List<ByteArray>, silences: List<TrueHdJoinRepair.Silence> = stored, release: Boolean = true): Repaired {
	val out = ArrayList<ByteArray>()
	val times = ArrayList<Long>()
	val fills = ArrayList<Pair<Long, Int>>()
	val emit = { u: TrueHdJoinRepair.AccessUnit ->
		out += u.data.copyOfRange(u.offset, u.offset + u.size)
		times += u.timeUs
	}
	val repair = TrueHdJoinRepair(silences) { time, count -> fills += time to count }
	units.forEachIndexed { k, u -> repair.push(TrueHdJoinRepair.AccessUnit(u, 0, u.size, k.toLong()), emit) }
	if (release) repair.release(emit)
	return Repaired(out, times, fills)
}

class TrueHdJoinRepairTests : FunSpec({
	beforeSpec {
		mockkStatic(Log::class)
		every { Log.i(any(), any<String>()) } returns 0
	}
	afterSpec { unmockkStatic(Log::class) }

	fun unchanged(units: List<ByteArray>) {
		val out = repair(units)
		out.bytes.contentEquals(join(units)).shouldBeTrue()
		out.fills shouldBe emptyList()
	}

	fun sink(inner: InnerSink) =
		TrueHdMatAudioSink(inner.sink, TrueHdMatOutput { true }, silences = stored).apply { configure(trueHd()) }

	/** What the inner sink got, without the silent burst the sink puts first. */
	fun InnerSink.sent() = bytes.toByteArray().let { it.copyOfRange(TrueHdMatPacker.MAT_SIZE, it.size) }

	test("silence: the stored run is usable and as long as the longest stretch between two syncs") {
		stored.map { it.units.size } shouldBe listOf(128, 128)
	}

	test("silence: damaged, cut, empty or not starting with a sync is refused") {
		val good = silenceFiles[0].readBytes()
		val parse = TrueHdJoinRepair.Silence::parse
		parse(good.copyOf().also { it[good.size / 2] = (it[good.size / 2] + 1).toByte() }).shouldBeNull()
		parse(good.copyOf(good.size - 1)).shouldBeNull()
		parse(ByteArray(0)).shouldBeNull()
		parse(ByteArray(1)).shouldBeNull()
		parse(join(split(good).drop(1))).shouldBeNull()
		parse(good + good).shouldBeNull() // a second sync
	}

	for (hole in holes) {
		test("repair: ${hole.name} becomes byte for byte what fillrun.py makes, each unit at its own time") {
			val film = split(sample(hole.name))
			val out = repair(film, release = false)
			sha256(out.bytes) shouldBe hole.sha
			out.times shouldBe film.indices.map { it.toLong() }
			out.fills shouldBe listOf(hole.run.first.toLong() to hole.run.count())
			// Outside the run only the sync after it differs (its check of the sound before).
			film.indices.filter { !out.units[it].contentEquals(film[it]) } shouldBe (hole.run.first..hole.run.last + 1).toList()
		}

		test("repair: what comes out of ${hole.name} needs no second repair") {
			unchanged(repair(split(sample(hole.name))).units)
		}

		test("repair: ${hole.name} without silence passes as it is") {
			val film = sample(hole.name)
			repair(split(film), silences = emptyList()).bytes.contentEquals(film).shouldBeTrue()
		}

		test("sink: ${hole.name} goes out repaired, 20 ms apart and without a discontinuity, however it is fed") {
			val film = sample(hole.name)
			val expected = packAll(TrueHdMatPacker(), repair(split(film)).bytes)
			expected.first shouldBe 0
			expected.second.contentEquals(packAll(TrueHdMatPacker(), film).second).shouldBeFalse()
			for (group in listOf(1, 7, 16)) for (refuse in listOf(0.0, 0.5)) {
				val inner = InnerSink(seed = group, refuse = refuse)
				feed(sink(inner), film, startUs = 100_000_000L, group = group)
				inner.sent().contentEquals(expected.second).shouldBeTrue()
				inner.pts.zipWithNext().all { (a, b) -> b - a == 20_000L }.shouldBeTrue()
				inner.calls shouldNotContain "handleDiscontinuity"
			}
		}
	}

	test("repair: a join with no unit missing passes untouched") {
		unchanged(split(sample("join-clean-0351")))
	}

	test("repair: a jump in input timing with no unit missing passes untouched") {
		val film = split(sample("join-lost-cars"))
		unchanged(film.take(262) + film.drop(261))
	}

	test("repair: one stream after another in the other format is filled with its own silence") {
		val films = holes.map { split(sample(it.name)) }
		val out = repair(films[0] + films[2])
		out.fills.map { it.second } shouldBe listOf(holes[0].run.count(), holes[2].run.count())
		sha256(join(out.units.drop(films[0].size))) shouldBe holes[2].sha
		repair(films[2], silences = stored.take(1)).bytes.contentEquals(join(films[2])).shouldBeTrue()
	}

	test("repair: a jump right before a sync, a second jump in the same stretch and a jump back are handled") {
		fun retimed(from: Int, by: Int) = { k: Int, u: ByteArray ->
			if (k < from) u else u.copyOf().also {
				val time = ((it[2].toInt() and 0xFF shl 8) or (it[3].toInt() and 0xFF)) + by
				it[2] = (time shr 8).toByte()
				it[3] = time.toByte()
			}
		}
		val film = split(sample("join-lost-cars"))
		// Only the damaged run's own units get the second jump: their header sums are not looked at when they are replaced.
		repair(film.mapIndexed(retimed(300, 3000))).units.size shouldBe film.size
		repair(film.mapIndexed(retimed(300, -5000))).units.size shouldBe film.size
		val short = film.take(261) + film.subList(382, film.size) // the sync comes one unit after the jump
		repair(short).times shouldBe short.indices.map { it.toLong() }
	}

	for (hole in holes) test("repair: in ${hole.name} the filler has the film's own level, gain and rate, not the stored silence's") {
		// From 0x8000 on, a directory entry has a second word with a gain update.
		fun gains(u: ByteArray): List<Int> {
			fun word(o: Int) = (u[o].toInt() and 0xFF shl 8) or (u[o + 1].toInt() and 0xFF)
			var pos = if (TrueHdMatPacker.isMajorSync(u, 0)) 36 else 4 // a sync header of 32 bytes in all samples
			return List(4) { (if (u[pos] < 0) word(pos + 2) else -1).also { gain -> pos += if (gain >= 0) 4 else 2 } }
		}
		val film = split(sample(hole.name))
		val out = repair(film).units
		hole.run.map { gains(out[it]) } shouldBe hole.run.map { gains(film[it]) }
		hole.run.any { k -> gains(film[k]).any { it >= 0 } }.shouldBeTrue()
		val first = hole.run.first
		val sync = if (TrueHdMatPacker.isMajorSync(film[first], 0)) first else hole.run.last + 1
		out[first].copyOfRange(4, 36).toList() shouldBe film[sync].copyOfRange(4, 36).toList()
		stored.none { it.units[0].copyOfRange(4, 36).contentEquals(film[sync].copyOfRange(4, 36)) }.shouldBeTrue()
		hole.run.filter { TrueHdMatPacker.isMajorSync(out[it], 0) } shouldBe listOf(first)
	}

	test("repair: a sync after the hole with a damaged level field is not copied") {
		val film = split(sample("join-lost-cars"))
		unchanged(film.mapIndexed { k, u -> if (k == 383) u.copyOf().also { it[25] = (it[25] + 1).toByte() } else u })
	}

	test("repair: held units are its own copies, whatever happens to the player's buffer") {
		for (hole in holes) {
			val film = split(sample(hole.name)).take(hole.run.last)
			val out = ArrayList<ByteArray>()
			val emit = { u: TrueHdJoinRepair.AccessUnit -> out += u.data.copyOfRange(u.offset, u.offset + u.size) }
			val repair = TrueHdJoinRepair(stored)
			val shared = ByteArray(8192)
			for (u in film) {
				u.copyInto(shared)
				repair.push(TrueHdJoinRepair.AccessUnit(shared, 0, u.size, 0), emit)
			}
			repair.release(emit)
			join(out).contentEquals(join(film)).shouldBeTrue()
		}
	}

	test("repair: three syncs in a row, the last one with the hole, are repaired from the last one") {
		val film = split(sample("join-hole-0406"))
		val at = holes[1].run.first
		val out = repair(film.take(at) + listOf(film[at - 1]) + film.drop(at))
		out.fills shouldBe listOf(at + 1L to holes[1].run.count())
	}

	test("repair: up to 8 units missing are filled, more are another kind of splice") {
		val film = split(sample("join-hole-0406"))
		val from = holes[1].run.first + 10
		fun without(n: Int) = film.take(from) + film.drop(from + n) // one is missing already
		repair(without(7)).fills.single().second shouldBe holes[1].run.count() - 7
		unchanged(without(8))
		unchanged(without(40))
	}

	/** The film with bit 0x10 of byte [at] flipped in every sync, and the sync header's own check sum right again. */
	fun otherFormat(at: Int) = split(sample("join-hole-0406")).map { u ->
		if (!TrueHdMatPacker.isMajorSync(u, 0)) return@map u
		headerSum(u) shouldBe u.copyOfRange(34, 36).toList() // the sum below is the film's own kind
		u.copyOf().also {
			it[at] = (it[at].toInt() xor 0x10).toByte()
			headerSum(it).forEachIndexed { k, byte -> it[34 + k] = byte }
		}
	}

	// Only the comparison of the formats refuses these: every check sum in them is right.
	for (at in listOf(9, 10, 11, 12, 13, 14, 15, 16, 17)) test("repair: another stream format (byte $at) passes untouched") {
		unchanged(otherFormat(at))
	}

	test("repair: another sample rate or number of substreams passes untouched") {
		for (at in listOf(8, 20)) unchanged(otherFormat(at))
	}

	test("repair: a hole at the very start of the track, not after a join, passes untouched") {
		val film = split(sample("join-hole-0406")).drop(192)
		unchanged(film)
	}

	test("repair: a damaged sync on either side of the hole passes untouched") {
		val film = split(sample("join-hole-0406"))
		for (at in listOf(holes[1].run.first, holes[1].run.last + 1)) {
			unchanged(film.mapIndexed { k, u -> if (k == at) u.copyOf().also { it[u.size / 2] = (it[u.size / 2] + 1).toByte() } else u })
		}
	}

	test("repair: random damage never throws, loses a unit or changes the order") {
		val film = split(sample("join-hole-0406")).subList(180, 300)
		val random = Random(278)
		repeat(3000) {
			val hit = film.toMutableList()
			repeat(random.nextInt(1, 4)) {
				val k = random.nextInt(hit.size)
				hit[k] = hit[k].copyOf().also { u -> u[random.nextInt(2, minOf(u.size, 80))] = random.nextInt().toByte() }
			}
			repair(hit).times shouldBe hit.indices.map { it.toLong() }
		}
	}

	test("repair: when no sync follows within a full stretch, the held units go out as they came") {
		val film = split(sample("join-hole-0229"))
		val run = holes[0].run
		val long = film.subList(0, run.last + 1) + film.subList(run.first + 1, run.last + 1)
		val out = repair(long, release = false)
		out.bytes.contentEquals(join(long)).shouldBeTrue()
	}

	for (hole in listOf(holes[0], holes[2])) test("sink: ${hole.name} ending while units are held plays them, also when the sink refuses at first") {
		val cut = join(split(sample(hole.name)).take(hole.run.last))
		val inner = InnerSink(seed = 3, refuse = 0.8)
		val sink = sink(inner)
		feed(sink, cut, startUs = 100_000_000L)
		val before = inner.pts.size
		var passes = 0
		while ("playToEndOfStream" !in inner.calls) {
			sink.playToEndOfStream()
			check(passes++ < 1000) { "never ends" }
		}
		(inner.pts.size > before).shouldBeTrue()
		inner.sent().contentEquals(packAll(TrueHdMatPacker(), cut).second).shouldBeTrue()
	}

	test("sink: held units don't count as pending, so a starved player buffers instead of standing still") {
		val inner = InnerSink()
		val sink = sink(inner)
		feed(sink, join(split(sample(holes[0].name)).take(holes[0].run.last)), startUs = 100_000_000L)
		sink.hasPendingData().shouldBeFalse()
	}

	for ((what, clear) in listOf<Pair<String, (AudioSink) -> Unit>>(
		"a seek" to { it.flush() },
		"a reset" to { it.reset(); it.configure(trueHd()) },
		"a new stream" to { it.configure(trueHd()) },
	)) for (hole in listOf(holes[0], holes[2])) test("sink: $what while units of ${hole.name} are held forgets them") {
		val film = sample(hole.name)
		val inner = InnerSink()
		val sink = sink(inner)
		feed(sink, join(split(film).take(hole.run.last)), startUs = 100_000_000L)
		clear(sink)
		inner.bytes.reset()
		inner.pts.clear()
		feed(sink, film, startUs = 50_000_000L)
		inner.pts[0] shouldBe 49_980_000L
		inner.sent().contentEquals(packAll(TrueHdMatPacker(), repair(split(film)).bytes).second).shouldBeTrue()
	}

	test("sink: a seek to the second sync of a join starts there and leaves the run as it is") {
		val hole = holes[1]
		val from = join(split(sample(hole.name)).drop(hole.run.first))
		val inner = InnerSink()
		feed(sink(inner), from, startUs = 100_000_000L)
		inner.sent().contentEquals(packAll(TrueHdMatPacker(), from).second).shouldBeTrue()
	}

	test("sink: a seek into a run after a lost sync drops up to the next sync, as before, and plays from there") {
		val film = split(sample("join-lost-cars"))
		val inner = InnerSink()
		feed(sink(inner), join(film.drop(300)), startUs = 100_000_000L)
		inner.sent().contentEquals(packAll(TrueHdMatPacker(), join(film.drop(383))).second).shouldBeTrue()
	}

	test("sink: a buffer reused by the player after it was taken doesn't change held units") {
		val film = sample(holes[0].name)
		val inner = InnerSink()
		val sink = sink(inner)
		val units = split(film)
		units.chunked(16).forEachIndexed { k, chunk ->
			val bytes = join(chunk)
			val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
			sink.handleBuffer(buffer, 100_000_000L + (k * 16 * Thd.UNIT_US).toLong(), chunk.size).shouldBeTrue()
			bytes.fill(0)
		}
		inner.sent().contentEquals(packAll(TrueHdMatPacker(), repair(units).bytes).second).shouldBeTrue()
	}
})
