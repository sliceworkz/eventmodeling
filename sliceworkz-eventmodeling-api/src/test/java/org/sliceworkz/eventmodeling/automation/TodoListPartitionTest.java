/*
 * Sliceworkz Event Modeling - an opinionated Event Modeling framework in Java
 * Copyright © 2025-2026 Sliceworkz / XTi (info@sliceworkz.org)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package org.sliceworkz.eventmodeling.automation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.sliceworkz.eventstore.events.Event;
import org.sliceworkz.eventstore.events.EventReference;
import org.sliceworkz.eventstore.query.EventFilter;
import org.sliceworkz.eventstore.query.Limit;

/**
 * What a partition's processor reads of a todo list that does not select partitions itself: its own
 * items, in the list's order, at most the batch.
 */
class TodoListPartitionTest {

	record Work ( String key, String id ) implements PartitionedTodoItem {
		@Override
		public String partitionKey ( ) {
			return key;
		}
	}

	static class ListOf<T> implements TodoListReadModel<Object, T> {

		final List<T> items;
		final List<Limit> asked = new ArrayList<>();

		ListOf ( List<T> items ) {
			this.items = items;
		}

		@Override
		public Stream<T> streamItems ( Limit limit ) {
			asked.add(limit);
			return limit.isSet() ? items.stream().limit(limit.value()) : items.stream();
		}

		@Override
		public Optional<EventReference> lastEventReference ( ) {
			return Optional.empty();
		}

		@Override
		public EventFilter eventFilter ( ) {
			return EventFilter.matchNone();
		}

		@Override
		public void when ( Event<Object> event ) {
		}
	}

	private static List<Work> work ( int count ) {
		return IntStream.range(0, count).mapToObj(i -> new Work("key-" + ( i % 7 ), "item-" + i)).toList();
	}

	@Test
	void aPartitionReadsItsOwnItemsInTheListsOrder ( ) {
		ListOf<Work> list = new ListOf<>(work(100));
		List<Work> all = new ArrayList<>();
		for ( Partition partition : Partition.all(4) ) {
			List<Work> mine = list.streamItems(Limit.none(), partition).toList();
			assertTrue(mine.stream().allMatch(w -> partition.contains(w.key())), "only its own items");
			assertEquals(list.items.stream().filter(w -> partition.contains(w.key())).toList(), mine, "in the list's order");
			all.addAll(mine);
		}
		assertEquals(100, all.size(), "every item in exactly one partition");
		assertEquals(100, all.stream().distinct().count());
	}

	@Test
	void theBatchLimitsTheItemsOfThePartitionNotOfTheList ( ) {
		ListOf<Work> list = new ListOf<>(work(100));
		Partition partition = new Partition(1, 4);
		long inPartition = list.items.stream().filter(w -> partition.contains(w.key())).count();
		assertTrue(inPartition > 3);

		assertEquals(3, list.streamItems(Limit.to(3), partition).count());
		assertEquals(Limit.none(), list.asked.get(0), "the list is read whole and the partition kept, then limited");
	}

	@Test
	void theWholeIsTheListAsItIs ( ) {
		ListOf<String> list = new ListOf<>(List.of("a", "b", "c"));
		assertEquals(List.of("a", "b"), list.streamItems(Limit.to(2), Partition.whole()).toList());
		assertEquals(List.of(Limit.to(2)), list.asked, "no item of an unpartitioned automation needs a key");
	}

	@Test
	void anItemWithoutAKeyFailsThePartitionsRead ( ) {
		ListOf<String> list = new ListOf<>(List.of("a"));
		IllegalStateException refused = assertThrows(IllegalStateException.class, () -> list.streamItems(Limit.none(), new Partition(0, 2)).toList());
		assertTrue(refused.getMessage().contains("PartitionedTodoItem"), refused.getMessage());

		ListOf<Work> nullKey = new ListOf<>(List.of(new Work(null, "x")));
		IllegalStateException nullRefused = assertThrows(IllegalStateException.class, () -> nullKey.streamItems(Limit.none(), new Partition(0, 2)).toList());
		assertTrue(nullRefused.getMessage().contains("null partition key"), nullRefused.getMessage());
	}

	@Test
	void anAutomationIsNotPartitionedUnlessItSaysSo ( ) {
		Automation<String,Object> automation = new Automation<>() {
			@Override
			public TodoListReadModel<Object,String> getTodoList ( ) {
				return null;
			}

			@Override
			public Optional<EventReference> handle ( String todoItem, AutomationContext<Object> context ) {
				return Optional.empty();
			}
		};
		assertEquals(1, automation.partitions());
	}

	@Test
	void aStatusFromBeforePartitionsIsTheWhole ( ) {
		AutomationStatus status = new AutomationStatus("X", "X", true, true, 0, 0, null, null);
		assertEquals(0, status.partition());
		assertEquals(1, status.partitions());
		assertEquals(List.of(), status.conflictingLayouts());

		AutomationStatus normalised = new AutomationStatus("X", "X", true, true, 0, 0, null, null, 0, 0, null);
		assertEquals(1, normalised.partitions(), "a status read without a count is the whole");
		assertEquals(List.of(), normalised.conflictingLayouts());
	}

}
