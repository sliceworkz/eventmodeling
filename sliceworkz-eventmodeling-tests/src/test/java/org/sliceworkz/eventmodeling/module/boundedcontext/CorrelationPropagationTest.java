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
package org.sliceworkz.eventmodeling.module.boundedcontext;

import org.sliceworkz.eventmodeling.module.boundedcontext.BoundTracing;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sliceworkz.eventmodeling.automation.Automation;
import org.sliceworkz.eventmodeling.automation.AutomationContext;
import org.sliceworkz.eventmodeling.automation.CorrelatedTodoItem;
import org.sliceworkz.eventmodeling.automation.TodoListReadModel;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContext;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextBuilder;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextStreams;
import org.sliceworkz.eventmodeling.commands.Command;
import org.sliceworkz.eventmodeling.commands.CommandContext;
import org.sliceworkz.eventmodeling.events.InstanceFactory;
import org.sliceworkz.eventmodeling.events.Caller;
import org.sliceworkz.eventmodeling.events.Entry;
import org.sliceworkz.eventmodeling.events.Tracing;
import org.sliceworkz.eventmodeling.inbound.Translator;
import org.sliceworkz.eventmodeling.inbound.TranslatorContext;
import org.sliceworkz.eventmodeling.mock.boundedcontext.AbstractMockDomainTest;
import org.sliceworkz.eventmodeling.mock.boundedcontext.Mock;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockDomainEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockDomainEvent.FirstDomainEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockDomainEvent.SecondDomainEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockDomainEvent.ThirdDomainEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockPublisher;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockOutboundEvent.SomeOutboundEvent;
import org.sliceworkz.eventmodeling.outbound.Dispatcher;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockInboundEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockInboundEvent.SomeInboundEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockOutboundEvent;
import org.sliceworkz.eventmodeling.readmodels.ReadModelStorage;
import org.sliceworkz.eventstore.EventStore;
import org.sliceworkz.eventstore.events.EphemeralEvent;
import org.sliceworkz.eventstore.events.Event;
import org.sliceworkz.eventstore.events.EventReference;
import org.sliceworkz.eventstore.events.Tags;
import org.sliceworkz.eventstore.query.EventFilter;
import org.sliceworkz.eventstore.query.Limit;
import org.sliceworkz.eventstore.stream.EventStream;

/**
 * One correlation id names one flow, reused - never re-minted - across every step: command → domain
 * event → todo list → automation → raised event, translators on both paths, and the monitoring
 * events observing it all. These scenarios pin each hop; they are framework behaviour, not storage
 * behaviour, so they are plain {@code @Test}s against the in-memory store.
 */
public class CorrelationPropagationTest extends AbstractMockDomainTest {

	private EventStream<MockDomainEvent> domainStream;

	@BeforeEach
	void openDomainStream ( ) {
		domainStream = EventStore.on(eventStorage()).build()
				.getEventStream(BoundedContextStreams.domain("UnitTestBoundedContext"),
						MockDomainEvent.class);
	}

	@Test
	void aCommandsRaisedEventsAllCarryOneMintedCorrelationId ( ) {
		Mock domain = buildBoundedContext(baseBuilder());

		domain.execute(new RaiseTwoEventsCommand("a", "b"));

		List<? extends Event<MockDomainEvent>> events = domainEvents();
		assertEquals(2, events.size());
		String first = correlationIdOf(events.get(0));
		String second = correlationIdOf(events.get(1));
		assertNotNull(first, "a no-tracing execute still mints a correlation id at the edge");
		assertEquals(first, second, "both events of one command belong to one flow");
	}

	@Test
	void twoExecutionsAreTwoFlows ( ) {
		Mock domain = buildBoundedContext(baseBuilder());

		domain.execute(new RaiseTwoEventsCommand("a", "b"));
		domain.execute(new RaiseTwoEventsCommand("c", "d"));

		List<? extends Event<MockDomainEvent>> events = domainEvents();
		assertEquals(4, events.size());
		assertNotEquals(correlationIdOf(events.get(0)), correlationIdOf(events.get(2)),
				"each execution mints its own flow id");
	}

	@Test
	void anExplicitTracingsCorrelationIdIsReusedNotReplaced ( ) {
		Mock domain = buildBoundedContext(baseBuilder());

		BoundTracing.call(Tracing.actorAndChannel("alice", null).through(IN).correlationId("flow-42"), ( ) -> domain.execute(new RaiseTwoEventsCommand("a", "b")));

		assertEquals("flow-42", correlationIdOf(domainEvents().get(0)));
	}

	@Test
	void interactiveTranslationCarriesTheCallersCorrelationId ( ) {
		Mock domain = buildBoundedContext(baseBuilder().inbound().translator(new SomeInboundTranslator()).done());

		BoundTracing.call(Tracing.actorAndChannel("alice", null).through(IN).correlationId("flow-t"), ( ) -> domain.inbound().translate(new SomeInboundEvent("hello")));

		assertEquals(IN, Tracing.readFrom(domainEvents().get(0)).enteredThrough());
		assertEquals("flow-t", correlationIdOf(domainEvents().get(0)),
				"the domain event a translator raises continues the caller's flow");
	}

	@Test
	void asyncTranslationCarriesTheInboundEventsCorrelationId ( ) {
		Mock domain = buildBoundedContext(baseBuilder().inbound().translator(new SomeInboundTranslator()).done());

		BoundTracing.run(Tracing.actorAndChannel("alice", null).through(IN).correlationId("flow-in"),
				() -> domain.inbound().incoming(new SomeInboundEvent("hello")));

		await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertEquals(1, domainEvents().size()));
		assertEquals(IN, Tracing.readFrom(domainEvents().get(0)).enteredThrough());
		assertEquals("flow-in", correlationIdOf(domainEvents().get(0)),
				"the translation of an inbound event continues the flow the inbound event carries");
	}

	@Test
	void aCorrelatedTodoItemStampsItsFlowOnWhatItsHandlingRaises ( ) {
		CorrelatedTodoList todoList = new CorrelatedTodoList();
		var builder = baseBuilder();
		builder.readmodel(todoList).eventuallyConsistent();
		builder.automation(new RecordingAutomation(todoList));
		Mock domain = buildBoundedContext(builder);

		BoundTracing.call(Tracing.actorAndChannel("alice", null).through(IN).correlationId("flow-auto"), ( ) -> domain.execute(new RaiseTwoEventsCommand("go", "on")));

		await().atMost(Duration.ofSeconds(30)).untilAsserted(
				() -> assertEquals(2, stored(SecondDomainEvent.class).size()));
		for ( Event<MockDomainEvent> raised : stored(SecondDomainEvent.class) ) {
			assertEquals(IN, Tracing.readFrom(raised).enteredThrough());
			assertEquals("flow-auto", correlationIdOf(raised),
					"the event an automation raises for an item carries the flow of the event that caused the item");
		}
	}

	/*
	 * A component that calls out of its own context - a port whose adapter executes a command on another bounded
	 * context - is not calling through the context that binds its tracing. The command it causes must still run in
	 * the flow it belongs to, with the component as actor: the framework binds the component's tracing to the
	 * thread for as long as its code runs. Here the "port" executes on the context itself, which is what an
	 * adapter does on another one.
	 */

	@Test
	void aCommandAnAutomationCausesThroughAPortContinuesTheItemsFlow ( ) {
		AtomicReference<Mock> port = new AtomicReference<>();
		CorrelatedTodoList todoList = new CorrelatedTodoList();
		var builder = baseBuilder();
		builder.readmodel(todoList).eventuallyConsistent();
		builder.automation(new PortCallingAutomation(todoList, port));
		Mock domain = buildBoundedContext(builder);
		port.set(domain);

		BoundTracing.call(Tracing.actorAndChannel("alice", null).through(IN).correlationId("flow-port"), ( ) -> domain.execute(new RaiseTwoEventsCommand("go", "on")));

		await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertEquals(2, stored(SecondDomainEvent.class).size()));
		assertEquals(2, stored(ThirdDomainEvent.class).size());
		for ( Event<MockDomainEvent> caused : stored(ThirdDomainEvent.class) ) {
			Tracing tracing = Tracing.readFrom(caused);
			assertEquals(IN, tracing.enteredThrough());
			assertEquals("flow-port", tracing.correlationId(), "the command the port ran belongs to the item's flow");
			assertEquals("PortCallingAutomation", tracing.actor(), "and the automation is who caused it");
			assertEquals("automation", tracing.channel());
		}
	}

	@Test
	void aCommandATranslatorCausesThroughAPortContinuesTheInboundEventsFlow ( ) {
		AtomicReference<Mock> port = new AtomicReference<>();
		Mock domain = buildBoundedContext(baseBuilder().inbound().translator(new PortCallingTranslator(port)).done());
		port.set(domain);

		BoundTracing.run(Tracing.actorAndChannel("alice", null).through(IN).correlationId("flow-in-port"),
				() -> domain.inbound().incoming(new SomeInboundEvent("hello")));

		await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertEquals(1, stored(ThirdDomainEvent.class).size()));
		Tracing tracing = Tracing.readFrom(stored(ThirdDomainEvent.class).get(0));
		assertEquals(IN, tracing.enteredThrough());
		assertEquals("flow-in-port", tracing.correlationId());
		assertEquals("PortCallingTranslator", tracing.actor());
		assertEquals("translation", tracing.channel());
	}

	@Test
	void aCommandADispatcherCausesThroughAPortContinuesThePublishedEventsFlow ( ) {
		AtomicReference<Mock> port = new AtomicReference<>();
		var builder = baseBuilder();
		builder.outbound().publisher(new MockPublisher());
		builder.outbound().dispatcher(new PortCallingDispatcher(port));
		Mock domain = buildBoundedContext(builder);
		port.set(domain);

		BoundTracing.call(Tracing.actorAndChannel("alice", null).through(IN).correlationId("flow-out-port"), ( ) -> domain.execute(new RaiseTwoEventsCommand("a", "b")));

		await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertEquals(2, stored(ThirdDomainEvent.class).size()));
		for ( Event<MockDomainEvent> caused : stored(ThirdDomainEvent.class) ) {
			Tracing tracing = Tracing.readFrom(caused);
			assertEquals(IN, tracing.enteredThrough());
			assertEquals("flow-out-port", tracing.correlationId());
			assertEquals("PortCallingDispatcher", tracing.actor());
			assertEquals("dispatch", tracing.channel());
		}
	}

	@Test
	void monitoringEventsCarryTheFlowsCorrelationId ( ) {
		List<EphemeralEvent<BoundedContextEvent>> observed = Collections.synchronizedList(new ArrayList<>());
		Mock domain = buildBoundedContext(baseBuilder().listener(observed::add));

		BoundTracing.call(Tracing.actorAndChannel("alice", null).through(IN).key("key-1", Caller.INTEGRATION).correlationId("flow-mon"), ( ) -> domain.execute(new RaiseTwoEventsCommand("a", "b")));

		EphemeralEvent<BoundedContextEvent> commandExecuted = observed.stream()
				.filter(e -> e.data() instanceof BoundedContextEvent.CommandExecuted)
				.findFirst().orElseThrow();
		assertEquals("flow-mon",
				commandExecuted.tags().tag(Tracing.TAG_CORRELATION_ID).orElseThrow().value(),
				"the observability record of a command is correlated with the domain events it reports on");
		assertEquals("key-1", commandExecuted.tags().tag(Tracing.TAG_KEY_ID).orElseThrow().value());
		assertEquals("INTEGRATION", commandExecuted.tags().tag(Tracing.TAG_CALLER).orElseThrow().value());
		assertEquals("UI/back-office", commandExecuted.tags().tag(Tracing.TAG_ENTERED_THROUGH).orElseThrow().value());
	}

	// ════════════════════════════════════════════════════════════════════
	// helpers
	// ════════════════════════════════════════════════════════════════════

	/** Where every flow of these tests came in: each step of it says so. */
	private static final Entry IN = Entry.ui("back-office");

	private String correlationIdOf ( Event<?> event ) {
		return event.tags().tag(Tracing.TAG_CORRELATION_ID).map(t -> t.value()).orElse(null);
	}

	private List<? extends Event<MockDomainEvent>> domainEvents ( ) {
		return domainStream.query(EventFilter.matchAll());
	}

	private List<? extends Event<MockDomainEvent>> stored ( Class<? extends MockDomainEvent> type ) {
		return domainStream.query(EventFilter.forTypes(type));
	}

	private BoundedContextBuilder<Mock> baseBuilder ( ) {
		return BoundedContext.newBuilder(Mock.class)
				.name("UnitTestBoundedContext")
				.eventStorage(eventStorage())
				.instance(InstanceFactory.determine("unittests"));
	}

	static class RaiseTwoEventsCommand implements Command<MockDomainEvent> {

		private final String one;
		private final String two;

		RaiseTwoEventsCommand ( String one, String two ) {
			this.one = one;
			this.two = two;
		}

		@Override
		public void execute ( CommandContext<MockDomainEvent,MockDomainEvent> context ) {
			context.noDecisionModels()
					.raiseEvent(new FirstDomainEvent(one), Tags.none())
					.raiseEvent(new FirstDomainEvent(two), Tags.none());
		}
	}

	static class SomeInboundTranslator implements Translator<MockInboundEvent,MockDomainEvent> {

		@Override
		public EventFilter eventFilter ( ) {
			return EventFilter.forTypes(SomeInboundEvent.class);
		}

		@Override
		public void translate ( Event<MockInboundEvent> event, TranslatorContext<MockInboundEvent,MockDomainEvent> context ) {
			switch ( event.data() ) {
				case SomeInboundEvent e -> context.event(new FirstDomainEvent(e.someValue()));
				default -> { }
			}
		}
	}

	static class RaiseThirdCommand implements Command<MockDomainEvent> {

		private final String value;

		RaiseThirdCommand ( String value ) {
			this.value = value;
		}

		@Override
		public void execute ( CommandContext<MockDomainEvent,MockDomainEvent> context ) {
			context.noDecisionModels().raiseEvent(new ThirdDomainEvent(value), Tags.none());
		}
	}

	/** Calls the "port" from its own code, not through its context, then resolves the item through it. */
	static class PortCallingAutomation implements Automation<CorrelatedItem,MockDomainEvent> {

		private final CorrelatedTodoList todoList;
		private final AtomicReference<Mock> port;

		PortCallingAutomation ( CorrelatedTodoList todoList, AtomicReference<Mock> port ) {
			this.todoList = todoList;
			this.port = port;
		}

		@Override
		public TodoListReadModel<MockDomainEvent,CorrelatedItem> getTodoList ( ) {
			return todoList;
		}

		@Override
		public Optional<EventReference> handle ( CorrelatedItem todoItem, AutomationContext<MockDomainEvent> context ) {
			port.get().execute(new RaiseThirdCommand(todoItem.value()));
			return context.event(EphemeralEvent.of(new SecondDomainEvent(todoItem.value()), Tags.none()).withIdempotencyKey("handled:" + todoItem.value()));
		}
	}

	static class PortCallingTranslator implements Translator<MockInboundEvent,MockDomainEvent> {

		private final AtomicReference<Mock> port;

		PortCallingTranslator ( AtomicReference<Mock> port ) {
			this.port = port;
		}

		@Override
		public EventFilter eventFilter ( ) {
			return EventFilter.forTypes(SomeInboundEvent.class);
		}

		@Override
		public void translate ( Event<MockInboundEvent> event, TranslatorContext<MockInboundEvent,MockDomainEvent> context ) {
			if ( event.data() instanceof SomeInboundEvent e ) {
				port.get().execute(new RaiseThirdCommand(e.someValue()));
			}
		}
	}

	static class PortCallingDispatcher implements Dispatcher<MockOutboundEvent> {

		private final AtomicReference<Mock> port;

		PortCallingDispatcher ( AtomicReference<Mock> port ) {
			this.port = port;
		}

		@Override
		public EventFilter eventFilter ( ) {
			return EventFilter.forTypes(SomeOutboundEvent.class);
		}

		@Override
		public void when ( Event<MockOutboundEvent> event ) {
			port.get().execute(new RaiseThirdCommand(((SomeOutboundEvent) event.data()).someValue()));
		}
	}

	/** The item carries the flow of the event that put it on the list. */
	record CorrelatedItem ( String value, String correlationId, Entry enteredThrough ) implements CorrelatedTodoItem { }

	static class CorrelatedTodoList implements TodoListReadModel<MockDomainEvent,CorrelatedItem> {

		private final List<CorrelatedItem> items = Collections.synchronizedList(new ArrayList<>());
		private volatile EventReference lastEventReference;

		@Override
		public String readmodelName ( ) {
			return "todo-correlated";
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
			switch ( event.data() ) {
				// the flow an item belongs to is visible exactly here, on the triggering event's tags
				case FirstDomainEvent f -> items.add(new CorrelatedItem(f.value(), Tracing.readFrom(event).correlationId(), Tracing.readFrom(event).enteredThrough()));
				case SecondDomainEvent s -> items.removeIf(item -> item.value().equals(s.value()));
				default -> { }
			}
			lastEventReference = event.reference();
		}

		@Override
		public Stream<CorrelatedItem> streamItems ( Limit limit ) {
			return List.copyOf(items).stream().limit(limit.isSet() ? limit.value() : Long.MAX_VALUE);
		}

		@Override
		public Optional<EventReference> lastEventReference ( ) {
			return Optional.ofNullable(lastEventReference);
		}
	}

	/** Named rather than anonymous: an automation's bookmark is keyed on its simple name. */
	static class RecordingAutomation implements Automation<CorrelatedItem,MockDomainEvent> {

		private final CorrelatedTodoList todoList;

		RecordingAutomation ( CorrelatedTodoList todoList ) {
			this.todoList = todoList;
		}

		@Override
		public TodoListReadModel<MockDomainEvent,CorrelatedItem> getTodoList ( ) {
			return todoList;
		}

		@Override
		public Optional<EventReference> handle ( CorrelatedItem todoItem, AutomationContext<MockDomainEvent> context ) {
			return context.event(EphemeralEvent.of(new SecondDomainEvent(todoItem.value()), Tags.none()).withIdempotencyKey("handled:" + todoItem.value()));
		}
	}

}
