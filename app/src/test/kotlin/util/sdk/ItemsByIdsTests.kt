package org.jellyfin.androidtv.util.sdk

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import org.jellyfin.androidtv.data.repository.ItemRepository
import java.util.UUID

private data class Item(val id: UUID)

private fun ids(n: Int) = List(n) { UUID(0L, it.toLong() + 1) }

/** Request line of GET /Items?ids=…&fields=… as the SDK sends it (ids without dashes, comma-joined). */
private fun requestLineLength(chunk: List<UUID>): Int {
	val idsParam = chunk.joinToString(",") { it.toString().replace("-", "") }
	val fieldsParam = ItemRepository.itemFields.joinToString(",") { it.serialName }
	return "GET /Items?ids=$idsParam&fields=$fieldsParam HTTP/1.1".length
}

class ItemsByIdsTests : FunSpec({
	test("250 ids (a long series sent by a remote Play) go in requests that stay under the server's 8 KB line") {
		val all = ids(250)
		// The old single request: over the limit, the server answered 414 and the app crashed.
		(requestLineLength(all) > 8192) shouldBe true

		val chunks = mutableListOf<List<UUID>>()
		fetchByIds(all, Item::id) { chunk -> chunks += chunk; chunk.map(::Item) }
		chunks.size shouldBe 3
		chunks.forEach { requestLineLength(it) shouldBeLessThan 8192 }
	}

	test("items come back in the order of the ids, whatever order the server answers in") {
		val all = ids(230)
		val result = fetchByIds(all, Item::id) { chunk -> chunk.reversed().map(::Item) }
		result.map(Item::id) shouldBe all
	}

	test("an id the server does not return is left out, the rest keep their order") {
		val all = ids(5)
		val result = fetchByIds(all, Item::id) { chunk -> chunk.filter { it != all[2] }.map(::Item) }
		result.map(Item::id) shouldBe listOf(all[0], all[1], all[3], all[4])
	}

	test("a repeated id is fetched once and keeps each of its places") {
		val a = ids(2)
		val asked = mutableListOf<UUID>()
		val result = fetchByIds(listOf(a[0], a[1], a[0]), Item::id) { chunk -> asked += chunk; chunk.map(::Item) }
		asked shouldBe a
		result.map(Item::id) shouldBe listOf(a[0], a[1], a[0])
	}

	test("no ids: no request") {
		var calls = 0
		fetchByIds(emptyList(), Item::id) { calls++; emptyList<Item>() }.shouldBeEmpty()
		calls shouldBe 0
	}

	test("exactly one full request, and one more id makes a second") {
		var calls = 0
		fetchByIds(ids(ITEM_IDS_PER_REQUEST), Item::id) { calls++; it.map(::Item) }
		calls shouldBe 1
		calls = 0
		fetchByIds(ids(ITEM_IDS_PER_REQUEST + 1), Item::id) { calls++; it.size shouldBeLessThanOrEqual ITEM_IDS_PER_REQUEST; it.map(::Item) }
		calls shouldBe 2
	}

	test("a failing request fails the whole fetch (the caller shows a message instead of crashing)") {
		shouldThrow<IllegalStateException> {
			fetchByIds(ids(150), Item::id) { chunk -> if (chunk.size < ITEM_IDS_PER_REQUEST) error("414") else chunk.map(::Item) }
		}
	}

	test("a zero chunk size is refused") {
		shouldThrow<IllegalArgumentException> { fetchByIds(ids(1), Item::id, perRequest = 0) { emptyList<Item>() } }
	}
})
