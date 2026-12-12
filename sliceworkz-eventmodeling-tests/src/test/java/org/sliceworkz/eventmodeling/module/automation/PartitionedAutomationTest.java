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
package org.sliceworkz.eventmodeling.module.automation;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.sliceworkz.eventmodeling.automation.Automation;
import org.sliceworkz.eventmodeling.automation.AutomationContext;
import org.sliceworkz.eventmodeling.automation.AutomationStatus;
import org.sliceworkz.eventmodeling.automation.Partition;
import org.sliceworkz.eventmodeling.automation.PartitionedTodoItem;
import org.sliceworkz.eventmodeling.automation.TodoListReadModel;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContext;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextBuilder;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextHealth;
import org.sliceworkz.eventmodeling.events.InstanceFactory;
import org.sliceworkz.eventmodeling.mock.boundedcontext.AbstractMockDomainTest;
import org.sliceworkz.eventmodeling.mock.boundedcontext.Mock;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockDomainEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockDomainEvent.FirstDomainEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockDomainEvent.SecondDomainEvent;
import org.sliceworkz.eventmodeling.readmodels.ReadModelStorage;
import org.sliceworkz.eventstore.events.Event;
import org.sliceworkz.eventstore.events.EventReference;
import org.sliceworkz.eventstore.events.Lease;
import org.sliceworkz.eventstore.observability.HealthStatus;
import org.sliceworkz.eventstore.query.EventFilter;
import org.sliceworkz.eventstore.query.Limit;
import org.sliceworkz.eventstore.spi.EventStorage.LeaseRequest;
import org.sliceworkz.eventstore.spi.EventStorage.LeaseStatus;
import org.sliceworkz.eventstore.testing.ForEachBackend;

/**
 * An automation spread over partitions: a processor per partition, each with its own lease and bookmark,
 * each handling the items whose key falls in it, the partitions in parallel and the order kept per key.
 */
public class PartitionedAutomationTest extends AbstractMockDomainTest {

	private static final String CONTEXT = "PartitionedContext";
	private static final String WATCH_PROPERTY = "sliceworkz.eventmodeling.automation.layout.watch.ms";

	private final List<Mock> contexts = new ArrayList<>();
	private final List<BoundedContextEvent> events = new CopyOnWriteArrayList<>();
	private String previousWatchInterval;

	@AfterEach
	void terminateContexts ( ) {
		contexts.forEach(BoundedContext::terminate);
		contexts.clear();
		if ( previousWatchInterval == null ) {
			System.clearProperty(WATCH_PROPERTY);
		} else {
			System.setProperty(WATCH_PROPERTY, previousWatchInterval);
		}
	}

	// ------------------------------------------------------------------ the shape of the work

	/** An item: what it is about (its key, and so its partition) and which one it is. */
	record Work ( String key, String id ) implements PartitionedTodoItem {
		@Override
		public String partitionKey ( ) {
			return key;
		}
	}

	/** {@code FirstDomainEvent("key|id")} puts an item on the list, {@code SecondDomainEvent("id")} takes it off. */
	static class WorkTodoList implements TodoListReadModel<MockDomainEvent, Work> {

		private final Map<String, Work> items = new LinkedHashMap<>();
		private volatile EventReference lastEventReference;

		@Override
		public String readmodelName ( ) {
			return "WorkTodoList";
		}

		@Override
		public ReadModelStorage storage ( ) {
			return ReadModelStorage.EPHEMERAL;
		}

		@Override
		public EventFilter eventFilter ( ) {
			return EventFilter.forTypes(FirstDomainEvent.class, SecondDomainEvent.class);
		}

		@Override
		public void when ( Event<MockDomainEvent> event ) {
			synchronized ( items ) {
				switch ( event.data() ) {
					case FirstDomainEvent f -> {
						String[] parts = f.value().split("\\|");
						items.put(parts[1], new Work(parts[0], parts[1]));
					}
					case SecondDomainEvent s -> items.remove(s.value());
					default -> { }
				}
			}
			lastEventReference = event.reference();
		}

		@Override
		public Stream<Work> streamItems ( Limit limit ) {
			List<Work> snapshot;
			synchronized ( items ) {
				snapshot = List.copyOf(items.values());
			}
			return limit.isSet() ? snapshot.stream().limit(limit.value()) : snapshot.stream();
		}

		@Override
		public Optional<EventReference> lastEventReference ( ) {
			return Optional.ofNullable(lastEventReference);
		}
	}

	interface Handler {
		void handle ( Work work ) throws Exception;
	}

	/** Records every item it handled, then takes it off the list. */
	static class WorkAutomation implements Automation<Work, MockDomainEvent> {

		private final WorkTodoList todoList;
		private final int partitions;
		private final List<Work> handled;
		volatile Handler handler = work -> { };

		WorkAutomation ( WorkTodoList todoList, int partitions, List<Work> handled ) {
			this.todoList = todoList;
			this.partitions = partitions;
			this.handled = handled;
		}

		@Override
		public TodoListReadModel<MockDomainEvent, Work> getTodoList ( ) {
			return todoList;
		}

		@Override
		public int partitions ( ) {
			return partitions;
		}

		@Override
		public Duration idlePollInterval ( ) {
			return Duration.ofMillis(200);
		}

		@Override
		public Duration delayBeforeNextBatch ( int consecutiveFailedBatches, Throwable lastFailure ) {
			return Duration.ofMillis(100);
		}

		@Override
		public Optional<EventReference> handle ( Work todoItem, AutomationContext<MockDomainEvent> context ) {
			try {
				handler.handle(todoItem);
			} catch ( RuntimeException e ) {
				throw e;
			} catch ( Exception e ) {
				throw new IllegalStateException(e);
			}
			handled.add(todoItem);
			return context.event(new SecondDomainEvent(todoItem.id()));
		}
	}

	// ------------------------------------------------------------------ harness

	private BoundedContextBuilder<Mock> builder ( String node ) {
		return BoundedContext.newBuilder(Mock.class)
				.name(CONTEXT)
				.eventStorage(eventStorage())
				.instance(InstanceFactory.determine("partitions", node))
				.leadershipIntervals(Duration.ofMillis(100), Duration.ofMillis(400))
				.listener(event -> events.add(event.data()));
	}

	private Mock start ( String node, int partitions, List<Work> handled ) {
		return start(node, new WorkAutomation(new WorkTodoList(), partitions, handled));
	}

	private Mock start ( String node, WorkAutomation automation ) {
		BoundedContextBuilder<Mock> builder = builder(node);
		builder.readmodel(automation.getTodoList()).eventuallyConsistent();
		builder.automation(automation);
		Mock context = builder.build();
		contexts.add(context);
		context.start();
		return context;
	}

	private static void add ( Mock context, String key, String id ) {
		context.event(new FirstDomainEvent(key + "|" + id));
	}

	/** A key that falls in the given partition. */
	private static String keyIn ( int index, int count, String prefix ) {
		return IntStream.range(0, 10_000).mapToObj(i -> prefix + i)
				.filter(key -> Partition.indexOf(key, count) == index).findFirst().orElseThrow();
	}

	private static List<String> ids ( List<Work> works ) {
		return works.stream().map(Work::id).toList();
	}

	private <T extends BoundedContextEvent> List<T> eventsOf ( Class<T> type ) {
		return events.stream().filter(type::isInstance).map(type::cast).toList();
	}

	// ------------------------------------------------------------------ handling

	@ForEachBackend
	void everyItemIsHandledOnceByThePartitionItsKeyFallsIn ( ) {
		List<Work> handled = new CopyOnWriteArrayList<>();
		Mock context = start("node-a", 4, handled);

		List<String> keys = IntStream.range(0, 8).mapToObj(i -> "customer-" + i).toList();
		List<String> added = new ArrayList<>();
		for ( int seq = 0; seq < 5; seq++ ) {
			for ( String key : keys ) {
				String id = key + "-" + seq;
				add(context, key, id);
				added.add(id);
			}
		}

		await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertEquals(40, handled.size(), "handled: " + ids(handled)));
		assertEquals(new TreeSet<>(added), new TreeSet<>(ids(handled)), "every item, once");
		for ( String key : keys ) {
			List<String> ofKey = handled.stream().filter(w -> w.key().equals(key)).map(Work::id).toList();
			assertEquals(IntStream.range(0, 5).mapToObj(seq -> key + "-" + seq).toList(), ofKey, "the items of one key in their order");
		}

		List<AutomationStatus> statuses = context.automations();
		assertEquals(List.of("WorkAutomation~0of4", "WorkAutomation~1of4", "WorkAutomation~2of4", "WorkAutomation~3of4"),
				statuses.stream().map(AutomationStatus::automation).toList());
		for ( int i = 0; i < 4; i++ ) {
			assertEquals(i, statuses.get(i).partition());
			assertEquals(4, statuses.get(i).partitions());
			assertTrue(statuses.get(i).running() && statuses.get(i).leader());
			assertEquals("WorkAutomation", statuses.get(i).automationClass());
		}
		assertEquals(4, eventsOf(BoundedContextEvent.AutomationStarted.class).size(), "each partition announces its start");
	}

	@ForEachBackend
	void eachPartitionHoldsALeaseOfItsOwn ( ) {
		start("node-a", 4, new CopyOnWriteArrayList<>());
		Set<String> leases = eventStorage().getLeases().stream().map(Lease::leaseName)
				.filter(name -> name.startsWith(CONTEXT + "/automation/")).collect(Collectors.toCollection(TreeSet::new));
		assertEquals(new TreeSet<>(Set.of(
				CONTEXT + "/automation/WorkAutomation~0of4[shared]", CONTEXT + "/automation/WorkAutomation~1of4[shared]",
				CONTEXT + "/automation/WorkAutomation~2of4[shared]", CONTEXT + "/automation/WorkAutomation~3of4[shared]")), leases);
	}

	@Test
	void anAutomationThatIsNotPartitionedKeepsItsName ( ) {
		List<Work> handled = new CopyOnWriteArrayList<>();
		Mock context = start("node-a", 1, handled);
		add(context, "k", "one");
		await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertEquals(List.of("one"), ids(handled)));

		AutomationStatus status = context.automations().get(0);
		assertEquals("WorkAutomation", status.automation());
		assertEquals(0, status.partition());
		assertEquals(1, status.partitions());
		assertTrue(eventStorage().getLeases().stream().anyMatch(l -> l.leaseName().equals(CONTEXT + "/automation/WorkAutomation[shared]")));
	}

	@Test
	void thePartitionsRunInParallel ( ) throws Exception {
		List<Work> handled = new CopyOnWriteArrayList<>();
		WorkAutomation automation = new WorkAutomation(new WorkTodoList(), 4, handled);
		String slow = keyIn(0, 4, "slow-");
		String fast = keyIn(2, 4, "fast-");
		CountDownLatch release = new CountDownLatch(1);
		CountDownLatch slowStarted = new CountDownLatch(1);
		automation.handler = work -> {
			if ( work.key().equals(slow) ) {
				slowStarted.countDown();
				assertTrue(release.await(20, TimeUnit.SECONDS));
			}
		};
		Mock context = start("node-a", automation);

		add(context, slow, "s1");
		add(context, slow, "s2");
		assertTrue(slowStarted.await(10, TimeUnit.SECONDS), "the slow partition took its first item");
		add(context, fast, "f1");
		add(context, fast, "f2");

		await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertEquals(List.of("f1", "f2"), ids(handled),
				"another partition goes on while one is busy"));
		release.countDown();
		await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertEquals(List.of("f1", "f2", "s1", "s2"), ids(handled)));
	}

	@Test
	void aFailingItemHoldsUpItsOwnPartitionOnly ( ) {
		List<Work> handled = new CopyOnWriteArrayList<>();
		WorkAutomation automation = new WorkAutomation(new WorkTodoList(), 4, handled);
		String poisoned = keyIn(1, 4, "poisoned-");
		String healthy = keyIn(3, 4, "healthy-");
		automation.handler = work -> {
			if ( work.id().equals("bad") ) {
				throw new IllegalStateException("the dependency of this item is down");
			}
		};
		Mock context = start("node-a", automation);

		add(context, poisoned, "bad");
		add(context, poisoned, "behind-bad");
		add(context, healthy, "h1");

		await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
			assertEquals(List.of("h1"), ids(handled), "the other partitions carry on");
			assertTrue(context.automations().get(1).consecutiveFailedBatches() > 0, "the failing partition reports its stall");
		});
		assertFalse(ids(handled).contains("behind-bad"), "an item behind the failing one, in its partition, waits for it");
		assertEquals(0, context.automations().get(3).consecutiveFailedBatches(), "a healthy partition reports nothing");
		assertTrue(eventsOf(BoundedContextEvent.AutomationFailed.class).stream().allMatch(e -> e.automation().equals("WorkAutomation~1of4")));

		automation.handler = work -> { };
		await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertEquals(List.of("h1", "bad", "behind-bad"), ids(handled)));
	}

	// ------------------------------------------------------------------ operating

	@Test
	void anOperatorStopsAndRestartsEveryPartitionByTheAutomationsName ( ) {
		List<Work> handled = new CopyOnWriteArrayList<>();
		Mock context = start("node-a", 4, handled);

		assertTrue(context.stopAutomation("WorkAutomation"));
		assertTrue(context.automations().stream().noneMatch(AutomationStatus::running), "every partition stopped");
		assertFalse(context.stopAutomation("WorkAutomation"), "stopping them again does nothing");
		await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertEquals(
				Set.of("WorkAutomation~0of4", "WorkAutomation~1of4", "WorkAutomation~2of4", "WorkAutomation~3of4"),
				eventsOf(BoundedContextEvent.AutomationStopped.class).stream().map(BoundedContextEvent.AutomationStopped::automation).collect(Collectors.toSet())));

		IntStream.range(0, 8).forEach(i -> add(context, "key-" + i, "item-" + i));
		await().pollDelay(Duration.ofMillis(600)).atMost(Duration.ofSeconds(2)).until(() -> true);
		assertEquals(List.of(), handled, "nothing is handled while stopped");

		assertTrue(context.restartAutomation("WorkAutomation"));
		assertTrue(context.automations().stream().allMatch(AutomationStatus::running), "every partition running again");
		await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertEquals(8, handled.size()));
	}

	@Test
	void anOperatorStopsOnePartitionByItsId ( ) {
		List<Work> handled = new CopyOnWriteArrayList<>();
		Mock context = start("node-a", 4, handled);
		String inStopped = keyIn(1, 4, "stopped-");
		String inRunning = keyIn(2, 4, "running-");

		assertTrue(context.stopAutomation("WorkAutomation~1of4"));
		assertEquals(List.of(true, false, true, true), context.automations().stream().map(AutomationStatus::running).toList());

		add(context, inStopped, "waits");
		add(context, inRunning, "goes");
		await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertEquals(List.of("goes"), ids(handled)));
		await().pollDelay(Duration.ofMillis(500)).atMost(Duration.ofSeconds(2)).until(() -> true);
		assertEquals(List.of("goes"), ids(handled), "the stopped partition's item waits");

		assertTrue(context.restartAutomation("WorkAutomation~1of4"));
		assertFalse(context.restartAutomation("WorkAutomation"), "every partition already runs");
		await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertEquals(List.of("goes", "waits"), ids(handled)));
	}

	@Test
	void anUnknownNameIsRefusedNamingThePartitions ( ) {
		Mock context = start("node-a", 2, new CopyOnWriteArrayList<>());
		IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> context.stopAutomation("WorkAutomation~2of2"));
		assertTrue(refused.getMessage().contains("WorkAutomation~0of2") && refused.getMessage().contains("WorkAutomation~1of2"), refused.getMessage());
	}

	// ------------------------------------------------------------------ deployments

	/**
	 * Two instances of one layout share its partitions, each partition led on one of them, and every
	 * item is handled once in the deployment.
	 */
	@ForEachBackend
	void twoInstancesShareThePartitionsAndHandleEveryItemOnce ( ) {
		List<Work> handled = new CopyOnWriteArrayList<>();
		Mock nodeA = start("node-a", 16, handled);
		Mock nodeB = start("node-b", 16, handled);

		await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
			for ( int i = 0; i < 16; i++ ) {
				int index = i;
				long leaders = Stream.of(nodeA, nodeB).filter(c -> c.automations().get(index).leader()).count();
				assertEquals(1, leaders, "partition " + i + " is led on exactly one instance");
			}
			assertTrue(nodeA.automations().stream().anyMatch(AutomationStatus::leader), "node-a leads some partitions");
			assertTrue(nodeB.automations().stream().anyMatch(AutomationStatus::leader), "node-b leads some partitions");
		});

		IntStream.range(0, 64).forEach(i -> add(i % 2 == 0 ? nodeA : nodeB, "key-" + ( i % 20 ), "item-" + i));

		await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertEquals(64, new TreeSet<>(ids(handled)).size()));
		await().pollDelay(Duration.ofMillis(500)).atMost(Duration.ofSeconds(2)).until(() -> true);
		assertEquals(64, handled.size(), "no item handled twice: " + ids(handled));
	}

	/**
	 * Changing the count with the automation stopped everywhere — the context terminated, started again
	 * under the new count — hands nothing the old layout resolved to the new one, and loses nothing it
	 * left outstanding. Counts up and down, including to and from one.
	 */
	@ForEachBackend
	void changingTheCountWithEveryInstanceStoppedHandlesEveryItemOnce ( ) {
		List<Work> handled = new CopyOnWriteArrayList<>();
		List<String> added = new ArrayList<>();
		int round = 0;
		for ( int count : new int[] { 1, 4, 8, 2, 1 } ) {
			Mock context = start("node-a", count, handled);
			for ( int i = 0; i < 12; i++ ) {
				String id = "round-%d-item-%d".formatted(round, i);
				add(context, "key-" + ( i % 5 ), id);
				added.add(id);
			}
			int expected = added.size();
			await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertEquals(expected, handled.size(), "count " + count));
			contexts.remove(context);
			context.terminate();
			round++;
		}
		assertEquals(new TreeSet<>(added), new TreeSet<>(ids(handled)));
		assertEquals(added.size(), handled.size(), "nothing handled twice over the changes: " + ids(handled));
	}

	@Test
	void anItemLeftOutstandingByTheOldLayoutIsHandledByTheNewOne ( ) {
		List<Work> handled = new CopyOnWriteArrayList<>();
		Mock old = start("node-a", 2, handled);
		assertTrue(old.stopAutomation("WorkAutomation"));
		add(old, "k1", "left-1");
		add(old, "k2", "left-2");
		contexts.remove(old);
		old.terminate();

		start("node-a", 4, handled);
		await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertEquals(Set.of("left-1", "left-2"), Set.copyOf(ids(handled))));
		assertEquals(2, handled.size());
	}

	// ------------------------------------------------------------------ another layout running

	@ForEachBackend
	void aLiveLeaseOfAnotherLayoutIsReportedUntilItIsReleased ( ) {
		previousWatchInterval = System.setProperty(WATCH_PROPERTY, "100");
		Mock context = start("node-a", 4, new CopyOnWriteArrayList<>());
		String oldLayoutLease = CONTEXT + "/automation/WorkAutomation[shared]";
		assertEquals(LeaseStatus.LEADER, eventStorage().requestLease(new LeaseRequest(oldLayoutLease, "old-version", 0, Duration.ofMinutes(1))).status());

		await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
			List<BoundedContextEvent.AutomationLayoutConflictDetected> detected = eventsOf(BoundedContextEvent.AutomationLayoutConflictDetected.class);
			assertEquals(1, detected.size());
			assertEquals("WorkAutomation", detected.get(0).automation());
			assertEquals(4, detected.get(0).partitions());
			assertEquals(List.of(1), detected.get(0).otherLayouts());
		});
		assertTrue(context.automations().stream().allMatch(s -> s.conflictingLayouts().equals(List.of(1))), "every partition reports it");
		var check = context.health().check(BoundedContextHealth.AUTOMATIONS).orElseThrow();
		assertEquals(HealthStatus.DEGRADED, check.status());
		assertTrue(check.message().contains("WorkAutomation") && check.message().contains("[1]"), check.message());

		eventStorage().releaseLease(oldLayoutLease, "old-version");
		await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
				assertEquals(1, eventsOf(BoundedContextEvent.AutomationLayoutConflictResolved.class).size()));
		assertTrue(context.automations().stream().allMatch(s -> s.conflictingLayouts().isEmpty()));
		assertEquals(HealthStatus.UP, context.health().check(BoundedContextHealth.AUTOMATIONS).orElseThrow().status());
		assertEquals(1, eventsOf(BoundedContextEvent.AutomationLayoutConflictDetected.class).size(), "reported once while it lasted");
	}

	@Test
	void aLeaseOfAnotherLayoutStopsCountingOnceItExpires ( ) {
		previousWatchInterval = System.setProperty(WATCH_PROPERTY, "100");
		start("node-a", 2, new CopyOnWriteArrayList<>());
		eventStorage().requestLease(new LeaseRequest(CONTEXT + "/automation/WorkAutomation~3of8[shared]", "crashed", 0, Duration.ofSeconds(1)));

		await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
				assertEquals(1, eventsOf(BoundedContextEvent.AutomationLayoutConflictResolved.class).size(),
						"a lease nobody renews stops counting when it expires, measured on our own leases' heartbeats"));
	}

	@Test
	void leasesOfOtherAutomationsOrContextsAreNoConflict ( ) {
		previousWatchInterval = System.setProperty(WATCH_PROPERTY, "100");
		Mock context = start("node-a", 2, new CopyOnWriteArrayList<>());
		eventStorage().requestLease(new LeaseRequest(CONTEXT + "/automation/OtherAutomation~0of4[shared]", "x", 0, Duration.ofMinutes(1)));
		eventStorage().requestLease(new LeaseRequest("OtherContext/automation/WorkAutomation~0of4[shared]", "x", 0, Duration.ofMinutes(1)));
		eventStorage().requestLease(new LeaseRequest(CONTEXT + "/readmodel/WorkAutomation[shared]", "x", 0, Duration.ofMinutes(1)));

		await().pollDelay(Duration.ofMillis(800)).atMost(Duration.ofSeconds(2)).until(() -> true);
		assertEquals(List.of(), eventsOf(BoundedContextEvent.AutomationLayoutConflictDetected.class));
		assertTrue(context.automations().stream().allMatch(s -> s.conflictingLayouts().isEmpty()));
	}

	// ------------------------------------------------------------------ what build() refuses

	@Test
	void aCountThatIsNoPowerOfTwoIsRefused ( ) {
		for ( int count : new int[] { 0, 3, 6, 128 } ) {
			WorkAutomation automation = new WorkAutomation(new WorkTodoList(), count, new CopyOnWriteArrayList<>());
			BoundedContextBuilder<Mock> builder = builder("node-a");
			builder.readmodel(automation.getTodoList()).eventuallyConsistent();
			builder.automation(automation);
			IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, builder::build, "count " + count);
			assertTrue(refused.getMessage().contains("WorkAutomation") && refused.getMessage().contains("power of two"), refused.getMessage());
		}
	}

	/** Items of a type that can never name a key: a String here. */
	static class StringAutomation implements Automation<String, MockDomainEvent> {

		private final AutomationFailureRecoveryTest.TodoList todoList;

		StringAutomation ( AutomationFailureRecoveryTest.TodoList todoList ) {
			this.todoList = todoList;
		}

		@Override
		public TodoListReadModel<MockDomainEvent, String> getTodoList ( ) {
			return todoList;
		}

		@Override
		public int partitions ( ) {
			return 2;
		}

		@Override
		public Optional<EventReference> handle ( String todoItem, AutomationContext<MockDomainEvent> context ) {
			return Optional.empty();
		}
	}

	@Test
	void aPartitionedAutomationWhoseItemsCanNameNoKeyIsRefused ( ) {
		AutomationFailureRecoveryTest.TodoList todoList = new AutomationFailureRecoveryTest.TodoList("strings");
		BoundedContextBuilder<Mock> builder = builder("node-a");
		builder.readmodel(todoList).eventuallyConsistent();
		builder.automation(new StringAutomation(todoList));
		IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, builder::build);
		assertTrue(refused.getMessage().contains("StringAutomation") && refused.getMessage().contains("PartitionedTodoItem")
				&& refused.getMessage().contains("java.lang.String"), refused.getMessage());
	}

	sealed interface SealedItem permits KeyedItem, UnkeyedItem { }
	record KeyedItem ( String key ) implements SealedItem, PartitionedTodoItem {
		@Override
		public String partitionKey ( ) {
			return key;
		}
	}
	record UnkeyedItem ( String key ) implements SealedItem { }

	sealed interface FullyKeyed extends PartitionedTodoItem permits FullyKeyedItem { }
	record FullyKeyedItem ( String partitionKey ) implements FullyKeyed { }

	/** An open item type: any implementation may name its key, so the build cannot tell. */
	interface OpenItem { }

	static class GenericAutomation<T> implements Automation<T, MockDomainEvent> {
		private final TodoListReadModel<MockDomainEvent, T> todoList;
		GenericAutomation ( TodoListReadModel<MockDomainEvent, T> todoList ) {
			this.todoList = todoList;
		}
		@Override
		public TodoListReadModel<MockDomainEvent, T> getTodoList ( ) {
			return todoList;
		}
		@Override
		public int partitions ( ) {
			return 4;
		}
		@Override
		public Optional<EventReference> handle ( T todoItem, AutomationContext<MockDomainEvent> context ) {
			return Optional.empty();
		}
	}

	static class EmptyList<T> implements TodoListReadModel<MockDomainEvent, T> {
		private final String name;
		EmptyList ( String name ) {
			this.name = name;
		}
		@Override
		public String readmodelName ( ) {
			return name;
		}
		@Override
		public EventFilter eventFilter ( ) {
			return EventFilter.forTypes(FirstDomainEvent.class);
		}
		@Override
		public void when ( Event<MockDomainEvent> event ) {
		}
		@Override
		public Stream<T> streamItems ( Limit limit ) {
			return Stream.empty();
		}
		@Override
		public Optional<EventReference> lastEventReference ( ) {
			return Optional.empty();
		}
	}

	static class SealedAutomation extends GenericAutomation<SealedItem> {
		SealedAutomation ( ) {
			super(new EmptyList<SealedItem>("sealed") { });
		}
	}

	static class FullyKeyedAutomation extends GenericAutomation<FullyKeyed> {
		FullyKeyedAutomation ( ) {
			super(new EmptyList<FullyKeyed>("fully-keyed") { });
		}
	}

	static class OpenAutomation extends GenericAutomation<OpenItem> {
		OpenAutomation ( ) {
			super(new EmptyList<OpenItem>("open") { });
		}
	}

	private Mock buildWith ( Automation<?, MockDomainEvent> automation ) {
		BoundedContextBuilder<Mock> builder = builder("node-a");
		builder.readmodel(automation.getTodoList()).eventuallyConsistent();
		builder.automation(automation);
		Mock context = builder.build();
		contexts.add(context);
		return context;
	}

	@Test
	void aSealedItemTypeIsRefusedWhenOneOfItsTypesCannotNameAKey ( ) {
		IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> buildWith(new SealedAutomation()));
		assertTrue(refused.getMessage().contains("SealedAutomation"), refused.getMessage());
	}

	@Test
	void anItemTypeThatNamesItsKeyOrMayIsAccepted ( ) {
		buildWith(new FullyKeyedAutomation());
		buildWith(new OpenAutomation());
	}

	@Test
	void everyAutomationThatCannotBePartitionedIsNamedAtOnce ( ) {
		BoundedContextBuilder<Mock> builder = builder("node-a");
		SealedAutomation sealed = new SealedAutomation();
		WorkAutomation three = new WorkAutomation(new WorkTodoList(), 3, new CopyOnWriteArrayList<>());
		builder.readmodel(sealed.getTodoList()).eventuallyConsistent();
		builder.readmodel(three.getTodoList()).eventuallyConsistent();
		builder.automation(sealed);
		builder.automation(three);
		IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, builder::build);
		assertTrue(refused.getMessage().contains("SealedAutomation") && refused.getMessage().contains("WorkAutomation"), refused.getMessage());
	}


}
