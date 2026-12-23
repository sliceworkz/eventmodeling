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

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.Collections;
import java.util.stream.Stream;
import org.sliceworkz.eventmodeling.automation.Automation;
import org.sliceworkz.eventmodeling.automation.AutomationContext;
import org.sliceworkz.eventmodeling.automation.CorrelatedTodoItem;
import org.sliceworkz.eventmodeling.automation.TodoListReadModel;
import org.sliceworkz.eventmodeling.events.InstanceFactory;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockInboundEvent;
import org.sliceworkz.eventmodeling.mock.policy.SecondFromFirstPolicy;
import org.sliceworkz.eventmodeling.readmodels.ReadModelStorage;
import org.sliceworkz.eventstore.events.EphemeralEvent;
import org.sliceworkz.eventstore.events.EventReference;
import org.sliceworkz.eventstore.query.Limit;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContext;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextBuilder;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextStreams;
import org.sliceworkz.eventmodeling.events.InstanceFactory;
import org.sliceworkz.eventmodeling.commands.Command;
import org.sliceworkz.eventmodeling.commands.CommandContext;
import org.sliceworkz.eventmodeling.commands.Execution;
import org.sliceworkz.eventmodeling.commands.DecisionModel;
import org.sliceworkz.eventmodeling.events.Tracing;
import org.sliceworkz.eventmodeling.events.TracingScope;
import org.sliceworkz.eventmodeling.mock.boundedcontext.AbstractMockDomainTest;
import org.sliceworkz.eventmodeling.mock.boundedcontext.Mock;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockDomainEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockDomainEvent.FirstDomainEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockDomainEvent.SecondDomainEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockInboundEvent.SomeInboundEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockOutboundEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockPublisher;
import org.sliceworkz.eventmodeling.outbound.Dispatcher;
import org.sliceworkz.eventmodeling.observability.BoundedContextObserver;
import org.sliceworkz.eventmodeling.observability.Decision;
import org.sliceworkz.eventmodeling.observability.Observation;
import org.sliceworkz.eventmodeling.observability.Outcome;
import org.sliceworkz.eventmodeling.readmodels.PublishingReadModel;
import org.sliceworkz.eventmodeling.testing.RecordingBoundedContextObserver;
import org.sliceworkz.eventmodeling.testing.RecordingBoundedContextObserver.Recording;
import org.sliceworkz.eventstore.EventStore;
import org.sliceworkz.eventstore.events.Event;
import org.sliceworkz.eventstore.events.Tag;
import org.sliceworkz.eventstore.events.Tags;
import org.sliceworkz.eventstore.query.EventFilter;
import org.sliceworkz.eventstore.stream.EventStream;

/**
 * Following a flow: the mark on its tracing travels with the correlation id, over every hop and onto every event;
 * nothing is marked that nobody asked to follow; an observer can start following at the command or the read; and an
 * observer is told what a command decided on.
 */
public class FlowSamplingTest extends AbstractMockDomainTest {

	private final RecordingBoundedContextObserver observer = new RecordingBoundedContextObserver();
	private EventStream<MockDomainEvent> domainStream;

	@BeforeEach
	void openDomainStream ( ) {
		domainStream = EventStore.on(eventStorage()).build().getEventStream(BoundedContextStreams.domain("UnitTestBoundedContext"), MockDomainEvent.class);
	}

	@AfterEach
	void theScopeContractWasKept ( ) {
		releaseBoundedContext();
		assertEquals(List.of(), observer.violations());
	}

	@Test
	void aFollowedCommandMarksItsEventsAndAnOrdinaryOneDoesNot ( ) {
		Mock domain = buildBoundedContext(builder());

		domain.execute(new CorrelationPropagationTest.RaiseTwoEventsCommand("a", "b"));
		assertTrue(stored(FirstDomainEvent.class).stream().noneMatch(e -> e.tags().tag(Tracing.TAG_SAMPLED).isPresent()),
				"a flow nobody follows stores no mark");

		TracingScope.run(alice("flow-1").sampled(true), ( ) -> domain.execute(new CorrelationPropagationTest.RaiseTwoEventsCommand("c", "d")));
		assertEquals(2, stored(FirstDomainEvent.class).stream().filter(e -> Tracing.readFrom(e).sampled()).count());
	}

	@Test
	void theMarkReachesTranslationsPublicationsAndCorrelatedItems ( ) {
		FollowedTodoList todoList = new FollowedTodoList();
		BoundedContextBuilder<Mock> builder = builder();
		builder.inbound().translator(new CorrelationPropagationTest.SomeInboundTranslator());
		builder.outbound().publisher(new MockPublisher());
		builder.readmodel(todoList).eventuallyConsistent();
		builder.automation(new FollowingAutomation(todoList));
		Mock domain = buildBoundedContext(builder);

		TracingScope.run(alice("flow-2").sampled(true), ( ) -> domain.inbound().incoming(new SomeInboundEvent("go")));

		await().atMost(Duration.ofSeconds(30)).untilAsserted(( ) -> assertEquals(1, stored(SecondDomainEvent.class).size()));
		Tracing raisedByTheAutomation = Tracing.readFrom(stored(SecondDomainEvent.class).get(0));
		assertTrue(raisedByTheAutomation.sampled());
		assertEquals("flow-2", raisedByTheAutomation.correlationId());

		await().atMost(Duration.ofSeconds(30)).until(( ) -> observer.recordings(Observation.AutomationItem.class).stream().anyMatch(Recording::closed));
		Recording item = observer.last(Observation.AutomationItem.class);
		assertTrue(item.observation(Observation.AutomationItem.class).tracing().sampled());
		assertTrue(item.parent().orElseThrow().observation() instanceof Observation.AutomationRun);
		await().atMost(Duration.ofSeconds(30)).until(( ) -> observer.observations(Observation.Publication.class).stream()
				.anyMatch(p -> Tracing.readFrom(p.event()).sampled()));
	}

	@Test
	void theMarkReachesWhatAPolicyDoes ( ) {
		BoundedContextBuilder<Mock> builder = builder();
		builder.policy(new SecondFromFirstPolicy()).fromTheBeginning().stallOnRejection();
		Mock domain = buildBoundedContext(builder);

		TracingScope.run(alice("flow-3").sampled(true), ( ) -> domain.event(new FirstDomainEvent("go")));

		await().atMost(Duration.ofSeconds(30)).untilAsserted(( ) -> assertEquals(1, stored(SecondDomainEvent.class).size()));
		assertTrue(Tracing.readFrom(stored(SecondDomainEvent.class).get(0)).sampled());
	}

	@Test
	void anObserverFollowsTheCommandItChoosesAndABrokenOneFollowsNothing ( ) {
		Mock domain = buildBoundedContext(builder().observer(new BoundedContextObserver ( ) {
			@Override
			public <O extends Outcome> Observation.Scope<O> start ( Observation<O> observation ) {
				return observer.start(observation);
			}

			@Override
			public boolean follows ( Tracing tracing, String context, Class<?> component ) {
				if ( "broken".equals(tracing.actor()) ) {
					throw new IllegalStateException("no");
				}
				return context.equals("UnitTestBoundedContext") && component == DecidingCommand.class;
			}
		}));

		domain.execute(new CorrelationPropagationTest.RaiseTwoEventsCommand("a", "b"));
		assertFalse(Tracing.readFrom(stored(FirstDomainEvent.class).get(0)).sampled());

		domain.execute(new DecidingCommand());
		assertTrue(Tracing.readFrom(stored(SecondDomainEvent.class).get(0)).sampled());

		TracingScope.run(alice("x").actor("broken"), ( ) -> domain.execute(new DecidingCommand()));
		assertFalse(Tracing.readFrom(stored(SecondDomainEvent.class).get(1)).sampled(), "the command ran, unfollowed");
	}

	@Test
	void anObserverIsToldWhatACommandDecidedOn ( ) {
		Mock domain = buildBoundedContext(builder());
		domain.execute(new CorrelationPropagationTest.RaiseTwoEventsCommand("a", "b"));

		domain.execute(new DecidingCommand(), Execution.idempotent("key-7"));

		Decision decision = observer.last(Observation.CommandExecution.class).decision().orElseThrow();
		assertEquals(1, decision.decisionModels().size());
		Decision.DecisionModelRead model = decision.decisionModels().get(0);
		assertEquals(Counting.class, model.decisionModel());
		assertEquals(2, model.eventsStreamed());
		assertEquals(2, model.eventsHandled());
		assertEquals(EventFilter.forTypes(FirstDomainEvent.class), decision.boundary());
		assertTrue(decision.head().isPresent());
		assertEquals(Optional.of("key-7"), decision.idempotencyKey());
		assertEquals("SecondDomainEvent", decision.raised().get(0).type().name());
		assertTrue(decision.raised().get(0).tags().containsAll(Tags.of("subject", "s-1")));
		assertTrue(decision.raised().get(0).reference().isPresent());

		domain.evaluate(new DecidingCommand());
		Decision preview = observer.last(Observation.CommandEvaluation.class).decision().orElseThrow();
		assertEquals(1, preview.raised().size());
		assertTrue(preview.raised().get(0).reference().isEmpty(), "an evaluation stores nothing");
	}

	@Test
	void aReadOfARegisteredReadModelIsObservedWithHowFarItGot ( ) {
		BoundedContextBuilder<Mock> builder = builder();
		builder.readmodel(new Names()).eventuallyConsistent();
		Mock domain = buildBoundedContext(builder);
		var last = domain.execute(new CorrelationPropagationTest.RaiseTwoEventsCommand("a", "b"));
		await().atMost(Duration.ofSeconds(30)).until(( ) -> domain.read(Names.class).published().data() == 2);

		domain.read(Names.class);

		Recording read = observer.last(Observation.RegisteredRead.class);
		assertEquals(Names.class, read.observation(Observation.RegisteredRead.class).readModelClass());
		assertEquals(last, read.outcome(Outcome.HandedOut.class).upTo());
	}

	@Test
	void anObserverFollowsAnAutomationsItemThatNothingFollowedSetOff ( ) {
		FollowedTodoList todoList = new FollowedTodoList();
		BoundedContextBuilder<Mock> builder = following(FollowingAutomation.class);
		builder.readmodel(todoList).eventuallyConsistent();
		builder.automation(new FollowingAutomation(todoList));
		Mock domain = buildBoundedContext(builder);

		domain.event(new FirstDomainEvent("go"));

		await().atMost(Duration.ofSeconds(30)).untilAsserted(( ) -> assertEquals(1, stored(SecondDomainEvent.class).size()));
		Tracing raised = Tracing.readFrom(stored(SecondDomainEvent.class).get(0));
		assertTrue(raised.sampled(), "the item's handling is followed");
		assertEquals(Tracing.readFrom(stored(FirstDomainEvent.class).get(0)).correlationId(), raised.correlationId(),
				"in the flow the item names");
		assertFalse(Tracing.readFrom(stored(FirstDomainEvent.class).get(0)).sampled(), "what set it off is not marked in hindsight");
		await().atMost(Duration.ofSeconds(30)).until(( ) -> observer.recordings(Observation.AutomationItem.class).stream().anyMatch(Recording::closed));
		assertTrue(observer.last(Observation.AutomationItem.class).observation(Observation.AutomationItem.class).tracing().sampled());
	}

	@Test
	void aFollowedItemThatNamesNoFlowGetsAFlowOfItsOwn ( ) {
		PlainTodoList todoList = new PlainTodoList();
		BoundedContextBuilder<Mock> builder = following(PlainAutomation.class);
		builder.readmodel(todoList).eventuallyConsistent();
		builder.automation(new PlainAutomation(todoList));
		Mock domain = buildBoundedContext(builder);

		domain.event(new FirstDomainEvent("one"));
		domain.event(new FirstDomainEvent("two"));

		await().atMost(Duration.ofSeconds(30)).untilAsserted(( ) -> assertEquals(2, stored(SecondDomainEvent.class).size()));
		List<Tracing> raised = stored(SecondDomainEvent.class).stream().map(Tracing::readFrom).toList();
		assertTrue(raised.stream().allMatch(Tracing::sampled));
		assertFalse(raised.get(0).correlationId().equals(raised.get(1).correlationId()), "each item is a flow of its own");
		String run = observer.last(Observation.AutomationRun.class).observation(Observation.AutomationRun.class).tracing().correlationId();
		assertTrue(raised.stream().noneMatch(t -> t.correlationId().equals(run)), "not the run's, which the other items share");
	}

	@Test
	void anObserverFollowsATranslationThatNothingFollowedSetOff ( ) {
		BoundedContextBuilder<Mock> builder = following(CorrelationPropagationTest.SomeInboundTranslator.class);
		builder.inbound().translator(new CorrelationPropagationTest.SomeInboundTranslator());
		Mock domain = buildBoundedContext(builder);
		domain.inbound().incoming(new SomeInboundEvent("from outside"));
		await().atMost(Duration.ofSeconds(30)).untilAsserted(( ) -> assertEquals(1, stored(FirstDomainEvent.class).size()));
		assertTrue(Tracing.readFrom(stored(FirstDomainEvent.class).get(0)).sampled());
		assertTrue(observer.last(Observation.TranslatorInvocation.class).observation(Observation.TranslatorInvocation.class).tracing().sampled());
	}

	@Test
	void anObserverFollowsAReactionThatNothingFollowedSetOff ( ) {
		BoundedContextBuilder<Mock> reacting = following(SecondFromFirstPolicy.class);
		reacting.policy(new SecondFromFirstPolicy()).fromTheBeginning().stallOnRejection();
		Mock domain = buildBoundedContext(reacting);
		domain.event(new FirstDomainEvent("react"));
		await().atMost(Duration.ofSeconds(30)).untilAsserted(( ) -> assertEquals(1, stored(SecondDomainEvent.class).size()));
		assertTrue(Tracing.readFrom(stored(SecondDomainEvent.class).get(0)).sampled());
		assertTrue(observer.last(Observation.PolicyReaction.class).observation(Observation.PolicyReaction.class).tracing().sampled());
	}

	@Test
	void anObserverFollowsAPublicationAndADispatchThatNothingFollowedSetOff ( ) {
		ListeningDispatcher dispatcher = new ListeningDispatcher();
		BoundedContextBuilder<Mock> builder = builder().observer(new FollowingObserver(Set.of(MockPublisher.class, ListeningDispatcher.class)));
		builder.outbound().publisher(new MockPublisher()).dispatcher(dispatcher);
		Mock domain = buildBoundedContext(builder);

		domain.event(new FirstDomainEvent("publish"));

		await().atMost(Duration.ofSeconds(30)).until(( ) -> dispatcher.bound.size() == 1);
		assertTrue(observer.last(Observation.Publication.class).observation(Observation.Publication.class).tracing().sampled());
		assertTrue(observer.last(Observation.Dispatch.class).observation(Observation.Dispatch.class).tracing().sampled());
		assertTrue(dispatcher.bound.get(0).sampled(), "bound around the dispatcher's own code, for the ports it calls");
	}

	@Test
	void workThatIsFollowedAlreadyIsNotAskedAboutAgain ( ) {
		List<Class<?>> asked = Collections.synchronizedList(new ArrayList<>());
		BoundedContextBuilder<Mock> builder = builder().observer(new FollowingObserver(Set.of()) {
			@Override
			public boolean follows ( Tracing tracing, String context, Class<?> component ) {
				asked.add(component);
				return false;
			}
		});
		builder.policy(new SecondFromFirstPolicy()).fromTheBeginning().stallOnRejection();
		Mock domain = buildBoundedContext(builder);

		TracingScope.run(alice("flow-4").sampled(true), ( ) -> domain.event(new FirstDomainEvent("followed")));
		await().atMost(Duration.ofSeconds(30)).untilAsserted(( ) -> assertEquals(1, stored(SecondDomainEvent.class).size()));
		assertFalse(asked.contains(SecondFromFirstPolicy.class));

		domain.event(new FirstDomainEvent("not followed"));
		await().atMost(Duration.ofSeconds(30)).untilAsserted(( ) -> assertTrue(asked.contains(SecondFromFirstPolicy.class)));
	}

	private BoundedContextBuilder<Mock> following ( Class<?> component ) {
		return builder().observer(new FollowingObserver(Set.of(component)));
	}

	/** Records every scope, and follows the components it names. */
	private class FollowingObserver implements BoundedContextObserver {

		private final Set<Class<?>> components;

		FollowingObserver ( Set<Class<?>> components ) {
			this.components = components;
		}

		@Override
		public <O extends Outcome> Observation.Scope<O> start ( Observation<O> observation ) {
			return observer.start(observation);
		}

		@Override
		public boolean follows ( Tracing tracing, String context, Class<?> component ) {
			return components.contains(component);
		}
	}

	static class ListeningDispatcher implements Dispatcher<MockOutboundEvent> {

		final List<Tracing> bound = Collections.synchronizedList(new ArrayList<>());

		@Override
		public EventFilter eventFilter ( ) {
			return EventFilter.forTypes(MockOutboundEvent.SomeOutboundEvent.class);
		}

		@Override
		public void when ( Event<MockOutboundEvent> event ) {
			bound.add(TracingScope.current().orElseThrow());
		}
	}

	record PlainItem ( String value ) { }

	static class PlainTodoList implements TodoListReadModel<MockDomainEvent,PlainItem> {

		private final List<PlainItem> items = Collections.synchronizedList(new ArrayList<>());
		private volatile EventReference lastEventReference;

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
				case FirstDomainEvent f -> items.add(new PlainItem(f.value()));
				case SecondDomainEvent s -> items.removeIf(item -> item.value().equals(s.value()));
				default -> { }
			}
			lastEventReference = event.reference();
		}

		@Override
		public Stream<PlainItem> streamItems ( Limit limit ) {
			return List.copyOf(items).stream().limit(limit.isSet() ? limit.value() : Long.MAX_VALUE);
		}

		@Override
		public Optional<EventReference> lastEventReference ( ) {
			return Optional.ofNullable(lastEventReference);
		}
	}

	static class PlainAutomation implements Automation<PlainItem,MockDomainEvent> {

		private final PlainTodoList todoList;

		PlainAutomation ( PlainTodoList todoList ) {
			this.todoList = todoList;
		}

		@Override
		public TodoListReadModel<MockDomainEvent,PlainItem> getTodoList ( ) {
			return todoList;
		}

		@Override
		public Optional<EventReference> handle ( PlainItem todoItem, AutomationContext<MockDomainEvent> context ) {
			return context.event(EphemeralEvent.of(new SecondDomainEvent(todoItem.value()), Tags.none()).withIdempotencyKey("plain:" + todoItem.value()));
		}
	}

	private static Tracing alice ( String flow ) {
		return Tracing.actorAndChannel("alice", "api").correlationId(flow);
	}

	private List<? extends Event<MockDomainEvent>> stored ( Class<? extends MockDomainEvent> type ) {
		return domainStream.query(EventFilter.forTypes(type));
	}

	private BoundedContextBuilder<Mock> builder ( ) {
		return BoundedContext.newBuilder(Mock.class).name("UnitTestBoundedContext").eventStorage(eventStorage())
				.instance(InstanceFactory.determine("unittests")).observer(observer);
	}

	static class Counting implements DecisionModel<MockDomainEvent> {
		int events;

		@Override
		public EventFilter eventFilter ( ) {
			return EventFilter.forTypes(FirstDomainEvent.class);
		}

		@Override
		public void when ( Event<MockDomainEvent> event ) {
			events++;
		}
	}

	static class DecidingCommand implements Command<MockDomainEvent> {
		@Override
		public void execute ( CommandContext<MockDomainEvent, MockDomainEvent> context ) {
			Counting counting = new Counting();
			context.decisionModels(counting).raiseEvent(new SecondDomainEvent("counted " + counting.events), Tag.of("subject", "s-1"));
		}
	}

	static class Names extends PublishingReadModel<MockDomainEvent, Integer> {
		@Override
		protected Integer initialState ( ) {
			return 0;
		}

		@Override
		protected Integer apply ( Integer state, Event<MockDomainEvent> event ) {
			return state + 1;
		}

		@Override
		public EventFilter eventFilter ( ) {
			return EventFilter.forTypes(FirstDomainEvent.class);
		}
	}

	record FollowedItem ( String value, String correlationId, boolean sampled ) implements CorrelatedTodoItem { }

	static class FollowedTodoList implements TodoListReadModel<MockDomainEvent,FollowedItem> {

		private final List<FollowedItem> items = Collections.synchronizedList(new ArrayList<>());
		private volatile EventReference lastEventReference;

		@Override
		public String readmodelName ( ) {
			return "todo-followed";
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
				case FirstDomainEvent f -> items.add(new FollowedItem(f.value(), Tracing.readFrom(event).correlationId(), Tracing.readFrom(event).sampled()));
				case SecondDomainEvent s -> items.removeIf(item -> item.value().equals(s.value()));
				default -> { }
			}
			lastEventReference = event.reference();
		}

		@Override
		public Stream<FollowedItem> streamItems ( Limit limit ) {
			return List.copyOf(items).stream().limit(limit.isSet() ? limit.value() : Long.MAX_VALUE);
		}

		@Override
		public Optional<EventReference> lastEventReference ( ) {
			return Optional.ofNullable(lastEventReference);
		}
	}

	static class FollowingAutomation implements Automation<FollowedItem,MockDomainEvent> {

		private final FollowedTodoList todoList;

		FollowingAutomation ( FollowedTodoList todoList ) {
			this.todoList = todoList;
		}

		@Override
		public TodoListReadModel<MockDomainEvent,FollowedItem> getTodoList ( ) {
			return todoList;
		}

		@Override
		public Optional<EventReference> handle ( FollowedItem todoItem, AutomationContext<MockDomainEvent> context ) {
			return context.event(EphemeralEvent.of(new SecondDomainEvent(todoItem.value()), Tags.none()).withIdempotencyKey("handled:" + todoItem.value()));
		}
	}

}
