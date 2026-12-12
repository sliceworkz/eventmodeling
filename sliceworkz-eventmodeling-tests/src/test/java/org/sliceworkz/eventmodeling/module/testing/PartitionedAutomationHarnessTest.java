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
package org.sliceworkz.eventmodeling.module.testing;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.sliceworkz.eventmodeling.automation.Automation;
import org.sliceworkz.eventmodeling.automation.AutomationContext;
import org.sliceworkz.eventmodeling.automation.Partition;
import org.sliceworkz.eventmodeling.automation.PartitionedTodoItem;
import org.sliceworkz.eventmodeling.automation.TodoListReadModel;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockDomainEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockDomainEvent.FirstDomainEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockDomainEvent.SecondDomainEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockInboundEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockOutboundEvent;
import org.sliceworkz.eventmodeling.testing.AutomationTest;
import org.sliceworkz.eventstore.events.EphemeralEvent;
import org.sliceworkz.eventstore.events.Event;
import org.sliceworkz.eventstore.events.EventReference;
import org.sliceworkz.eventstore.events.Tags;
import org.sliceworkz.eventstore.query.EventFilter;
import org.sliceworkz.eventstore.query.Limit;
import org.sliceworkz.eventstore.testing.ForEachBackend;

/**
 * The published {@link AutomationTest} with a partitioned automation: a round runs a batch of every
 * partition, each over its own items, and one partition can be run alone.
 */
public class PartitionedAutomationHarnessTest extends AutomationTest<PartitionedAutomationHarnessTest.Item, MockDomainEvent, MockInboundEvent, MockOutboundEvent> {

	public record Item ( String key, String id ) implements PartitionedTodoItem {
		@Override
		public String partitionKey ( ) {
			return key;
		}
	}

	/** {@code FirstDomainEvent("key|id")} puts an item on, {@code SecondDomainEvent("id")} takes it off. */
	static class TodoList implements TodoListReadModel<MockDomainEvent, Item> {

		private final Map<String, Item> outstanding = new LinkedHashMap<>();
		private EventReference last;

		@Override
		public EventFilter eventFilter ( ) {
			return EventFilter.forTypes(FirstDomainEvent.class, SecondDomainEvent.class);
		}

		@Override
		public void when ( Event<MockDomainEvent> event ) {
			switch ( event.data() ) {
				case FirstDomainEvent first -> {
					String[] parts = first.value().split("\\|");
					outstanding.put(parts[1], new Item(parts[0], parts[1]));
				}
				case SecondDomainEvent second -> outstanding.remove(second.value());
				default -> { }
			}
			last = event.reference();
		}

		@Override
		public Stream<Item> streamItems ( Limit limit ) {
			Stream<Item> items = List.copyOf(outstanding.values()).stream();
			return limit.isSet() ? items.limit(limit.value()) : items;
		}

		@Override
		public Optional<EventReference> lastEventReference ( ) {
			return Optional.ofNullable(last);
		}
	}

	static class TestAutomation implements Automation<Item, MockDomainEvent> {

		private final TodoList todoList = new TodoList();
		private int batchSize = Automation.DEFAULT_BATCH_SIZE;

		@Override
		public TodoListReadModel<MockDomainEvent, Item> getTodoList ( ) {
			return todoList;
		}

		@Override
		public int partitions ( ) {
			return 4;
		}

		@Override
		public int batchSize ( ) {
			return batchSize;
		}

		@Override
		public Optional<EventReference> handle ( Item item, AutomationContext<MockDomainEvent> context ) {
			if ( item.id().startsWith("poison") ) {
				throw new IllegalStateException("cannot handle " + item);
			}
			return context.event(EphemeralEvent.of(new SecondDomainEvent(item.id()), Tags.none()).withIdempotencyKey("handled:" + item.id()));
		}
	}

	private final TestAutomation automation = new TestAutomation();

	private static final String IN_0 = keyIn(0);
	private static final String IN_1 = keyIn(1);

	private static String keyIn ( int index ) {
		return IntStream.range(0, 1000).mapToObj(i -> "key-" + i).filter(key -> Partition.indexOf(key, 4) == index).findFirst().orElseThrow();
	}

	private static FirstDomainEvent item ( String key, String id ) {
		return new FirstDomainEvent(key + "|" + id);
	}

	@Override
	public Class<MockDomainEvent> domainEventType ( ) {
		return MockDomainEvent.class;
	}

	@Override
	public Class<MockInboundEvent> inboundEventType ( ) {
		return MockInboundEvent.class;
	}

	@Override
	public Class<MockOutboundEvent> outboundEventType ( ) {
		return MockOutboundEvent.class;
	}

	@Override
	public Automation<Item, MockDomainEvent> automation ( ) {
		return automation;
	}

	@ForEachBackend
	void aRoundHandlesTheItemsOfEveryPartitionInPartitionOrder ( ) {
		given(item(IN_1, "b"), item(IN_0, "a"))
			.whenBatchRuns()
			.itemsHandled(2)
			.events(new SecondDomainEvent("a"), new SecondDomainEvent("b"))
			.and()
			.expectNoTodoItems();
	}

	@ForEachBackend
	void aRedeliveredPartitionedItemAppendsNothing ( ) {
		given(item(IN_0, "a"), item(IN_1, "b"))
			.whenBatchRuns()
			.itemsHandled(2)
			.and()
			.whenItemsAreRedelivered()
			.itemsHandled(2)
			.noEvents();
	}

	@Test
	void onePartitionCanBeRunAlone ( ) {
		given(item(IN_0, "a"), item(IN_1, "b"))
			.whenBatchRunsInPartition(1)
			.itemsHandled(1)
			.events(new SecondDomainEvent("b"))
			.and()
			.expectTodoItems(new Item(IN_0, "a"));
	}

	@Test
	void aFailureInOnePartitionDoesNotHoldUpAnother ( ) {
		given(item(IN_0, "poison"), item(IN_0, "behind-poison"), item(IN_1, "b"))
			.whenBatchRuns()
			.itemsFailed(1)
			.itemsHandled(1)
			.events(new SecondDomainEvent("b"))
			.and()
			.expectTodoItems(new Item(IN_0, "poison"), new Item(IN_0, "behind-poison"));
	}

	@Test
	void theBatchSizeBoundsEachPartitionsBatch ( ) {
		automation.batchSize = 1;
		given(item(IN_0, "a1"), item(IN_0, "a2"), item(IN_1, "b1"))
			.whenBatchRuns()
			.itemsHandled(2)
			.events(new SecondDomainEvent("a1"), new SecondDomainEvent("b1"))
			.and()
			.whenBatchRuns()
			.itemsHandled(1)
			.events(new SecondDomainEvent("a2"));
	}

}
