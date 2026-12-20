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
package org.sliceworkz.eventmodeling.module.dcb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.sliceworkz.eventmodeling.Untyped;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContext;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextBuilder;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent.CommandRejected;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextStreams;
import org.sliceworkz.eventmodeling.commands.BusinessException;
import org.sliceworkz.eventmodeling.commands.BusinessMessage;
import org.sliceworkz.eventmodeling.commands.BusinessMessage.Argument;
import org.sliceworkz.eventmodeling.commands.BusinessMessage.Subject;
import org.sliceworkz.eventmodeling.commands.Command;
import org.sliceworkz.eventmodeling.commands.CommandContext;
import org.sliceworkz.eventmodeling.events.InstanceFactory;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockInboundEvent;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockOutboundEvent;
import org.sliceworkz.eventmodeling.rules.BusinessRule;
import org.sliceworkz.eventmodeling.rules.EnforcementLevel;
import org.sliceworkz.eventmodeling.rules.Evaluation;
import org.sliceworkz.eventmodeling.rules.RuleJudgement;
import org.sliceworkz.eventmodeling.rules.RuleViolation;
import org.sliceworkz.eventmodeling.rules.RuleViolationException;
import org.sliceworkz.eventstore.EventStore;
import org.sliceworkz.eventstore.events.Event;
import org.sliceworkz.eventstore.events.Tags;
import org.sliceworkz.eventstore.infra.inmem.InMemoryEventStorage;
import org.sliceworkz.eventstore.infra.inmem.shredding.InMemoryShreddingKeyStore;
import org.sliceworkz.eventstore.query.EventFilter;
import org.sliceworkz.eventstore.shredding.DataSubject;
import org.sliceworkz.eventstore.shredding.ErasureReason;
import org.sliceworkz.eventstore.spi.EventStorage;

/**
 * A {@link BusinessMessage} through a running bounded context: what the caller gets back (the code and the
 * arguments, personal data included), what a recorded violation stores (the personal data sealed under its
 * subject, unreadable once the subject is erased), what the monitoring record keeps (no personal data), and
 * that a context without shredding refuses to store a personal argument rather than storing it in the clear
 * — while registering its events, and storing every other message, as it always did.
 * <p>
 * A plain {@code @Test}: the sealing is the eventstore's and is pinned per backend there; what this pins is
 * that the framework hands it the message in the right form at each of those places.
 */
public class BusinessMessageThroughABoundedContextTest {

	private static final DataSubject SARA = DataSubject.of("driver", "d-7");

	private static final BusinessRule NO_EXIT_WHILE_IN_USE = BusinessRule.of("no-exit-while-in-use",
			"A vehicle leaves the fleet only when nobody uses it.").enforcedAt(EnforcementLevel.GUIDELINE);
	private static final BusinessRule ONE_CAR_PER_DRIVER = BusinessRule.of("one-car-per-driver", "A driver has one company car.");
	private static final BusinessRule SECOND_CAR = BusinessRule.of("second-car", "A second car is pre-authorized.")
			.enforcedAt(EnforcementLevel.PRE_AUTHORIZED_OVERRIDE);

	private static BusinessMessage usedBySara ( ) {
		return BusinessMessage.of("still-in-use", "The vehicle is still used by {driver} ({count} uses)")
				.personal("driver", "Sara Peeters", SARA)
				.count("count", 2);
	}

	/** The one event the context knows: a vehicle sold, with the violations the sale went ahead with. */
	public sealed interface FleetEvent {
		record VehicleSold ( String vehicleId, List<RuleViolation> ruleViolations ) implements FleetEvent { }
	}

	/** Sells a vehicle after checking whatever the test wants on the context. */
	record SellVehicle ( String vehicleId, Consumer<CommandContext<FleetEvent, FleetEvent>> rules ) implements Command<FleetEvent> {
		@Override
		public void execute ( CommandContext<FleetEvent, FleetEvent> context ) {
			var result = context.noDecisionModels();
			rules.accept(context);
			result.raiseEvent(new FleetEvent.VehicleSold(vehicleId, context.ruleViolations()), Tags.of("vehicle", vehicleId));
		}
	}

	private final List<AutoCloseable> toClose = new ArrayList<>();
	private final List<BoundedContextEvent> monitored = Collections.synchronizedList(new ArrayList<>());

	@AfterEach
	void release ( ) throws Exception {
		for ( int i = toClose.size() - 1; i >= 0; i-- ) {
			toClose.get(i).close();
		}
	}

	@Test
	void theCallerGetsTheCodeAndTheArgumentsPersonalDataIncluded ( ) {
		BoundedContext<FleetEvent, MockInboundEvent, MockOutboundEvent> fleet = fleet(storageWithShredding());

		Evaluation evaluation = fleet.evaluate(new SellVehicle("v-1", context -> context.check(NO_EXIT_WHILE_IN_USE, true, usedBySara())));

		RuleJudgement judgement = evaluation.judgementOf(NO_EXIT_WHILE_IN_USE).orElseThrow();
		assertEquals(usedBySara(), judgement.businessMessage());
		assertEquals("The vehicle is still used by Sara Peeters (2 uses)", judgement.message());
	}

	@Test
	void aRecordedViolationStoresItsPersonalArgumentSealedAndErasable ( ) {
		EventStorage storage = storageWithShredding();
		BoundedContext<FleetEvent, MockInboundEvent, MockOutboundEvent> fleet = fleet(storage);

		fleet.execute(new SellVehicle("v-1", context -> context.check(NO_EXIT_WHILE_IN_USE, true, usedBySara())));

		EventStore reader = reader(storage);
		String stored = reader.getRawEventStream(BoundedContextStreams.domain("fleet")).query(EventFilter.matchAll()).getFirst().data();
		assertFalse(stored.contains("Sara"), "the name is stored in the clear: " + stored);
		assertTrue(stored.contains("still-in-use") && stored.contains("sealed-personal"), stored);

		RuleViolation recorded = sold(reader).ruleViolations().getFirst();
		assertEquals("The vehicle is still used by [personal data] (2 uses)", recorded.message(), "the plain text carries no personal data");
		assertEquals(usedBySara(), recorded.businessMessage().opened(), "read back, the message opens into what a response carries");

		fleet.erase("driver", "d-7", ErasureReason.of("GDPR art.17"));

		BusinessMessage afterErasure = sold(reader).ruleViolations().getFirst().businessMessage().opened();
		assertEquals(new Argument.Omitted(Subject.of(SARA)), afterErasure.arguments().get("driver"));
		assertEquals(new Argument.Count(2), afterErasure.arguments().get("count"), "only the personal data goes");
		assertEquals("still-in-use", afterErasure.code());
	}

	@Test
	void theMonitoringRecordKeepsNoPersonalData ( ) {
		BoundedContext<FleetEvent, MockInboundEvent, MockOutboundEvent> fleet = fleet(storageWithShredding());

		BusinessException thrown = assertThrows(BusinessException.class,
				() -> fleet.execute(new SellVehicle("v-1", context -> BusinessException.because(usedBySara()))));
		assertTrue(thrown.getMessage().contains("Sara Peeters"), "the caller is told: " + thrown.getMessage());

		RuleViolationException violated = assertThrows(RuleViolationException.class,
				() -> fleet.execute(new SellVehicle("v-2", context -> context.check(ONE_CAR_PER_DRIVER, true, usedBySara()))));
		assertEquals(usedBySara(), violated.evaluation().judgements().getFirst().businessMessage());

		List<CommandRejected> rejections = monitored.stream().filter(CommandRejected.class::isInstance).map(CommandRejected.class::cast).toList();
		assertEquals(2, rejections.size(), monitored.toString());
		for ( CommandRejected rejection: rejections ) {
			assertFalse(rejection.toString().contains("Sara"), "the monitoring record keeps personal data: " + rejection);
		}
		assertEquals(usedBySara().withoutPersonalData(), rejections.get(0).businessMessage());
		assertEquals(usedBySara().withoutPersonalData(), rejections.get(1).ruleJudgements().getFirst().businessMessage());
		assertNull(rejections.get(1).businessMessage(), "a rejection on the rules says why in its judgements");
	}

	@Test
	void whyAnActorMayNotOverrideIsAMessageToo ( ) {
		BoundedContext<FleetEvent, MockInboundEvent, MockOutboundEvent> fleet = fleet(storageWithShredding());
		BusinessMessage onlyManagers = BusinessMessage.of("only-fleet-managers", "Only a fleet manager allows a second car");

		Evaluation evaluation = fleet.evaluate(new SellVehicle("v-1", context -> context.check(SECOND_CAR, true, usedBySara())
				.overridableWhen(false, onlyManagers)));

		RuleJudgement judgement = evaluation.judgementOf(SECOND_CAR).orElseThrow();
		assertEquals(onlyManagers, judgement.reasonMessage());
		assertEquals("Only a fleet manager allows a second car", judgement.reason());
	}

	@Test
	void withoutShreddingAPersonalArgumentIsRefusedAndEverythingElseWorksAsBefore ( ) {
		EventStorage storage = InMemoryEventStorage.newBuilder().build();
		toClose.add(storage);
		BoundedContext<FleetEvent, MockInboundEvent, MockOutboundEvent> fleet = fleet(storage);

		BusinessMessage withoutPersonalData = BusinessMessage.of("still-in-use-count", "{count} uses").count("count", 2);
		fleet.execute(new SellVehicle("v-1", context -> context.check(NO_EXIT_WHILE_IN_USE, true, withoutPersonalData)));
		fleet.execute(new SellVehicle("v-2", context -> context.check(NO_EXIT_WHILE_IN_USE, true, "plain text")));

		assertThrows(RuntimeException.class,
				() -> fleet.execute(new SellVehicle("v-3", context -> context.check(NO_EXIT_WHILE_IN_USE, true, usedBySara()))));

		List<Event<FleetEvent>> stored = reader(storage).getEventStream(BoundedContextStreams.domain("fleet"), FleetEvent.class).query(EventFilter.matchAll());
		assertEquals(2, stored.size(), "nothing of the refused sale was stored");
		assertEquals(withoutPersonalData, ((FleetEvent.VehicleSold) stored.get(0).data()).ruleViolations().getFirst().businessMessage());
		assertNull(((FleetEvent.VehicleSold) stored.get(1).data()).ruleViolations().getFirst().businessMessage(), "plain text is recorded as it always was");
	}

	private EventStorage storageWithShredding ( ) {
		EventStorage storage = InMemoryEventStorage.newBuilder().shredding(new InMemoryShreddingKeyStore()).build();
		toClose.add(storage);
		return storage;
	}

	@SuppressWarnings("unchecked")
	private BoundedContext<FleetEvent, MockInboundEvent, MockOutboundEvent> fleet ( EventStorage storage ) {
		BoundedContextBuilder<?> builder = BoundedContext.newBuilder(Untyped.class)
				.eventTypes(FleetEvent.class, MockInboundEvent.class, MockOutboundEvent.class)
				.name("fleet")
				.instance(InstanceFactory.determine("unittests"))
				.eventStorage(storage)
				.listener(event -> monitored.add(event.data()));
		BoundedContext<FleetEvent, MockInboundEvent, MockOutboundEvent> context = (BoundedContext<FleetEvent, MockInboundEvent, MockOutboundEvent>) builder.build();
		toClose.add(context::terminate);
		context.start();
		return context;
	}

	private EventStore reader ( EventStorage storage ) {
		EventStore reader = EventStore.on(storage).build();
		toClose.add(reader);
		return reader;
	}

	private static FleetEvent.VehicleSold sold ( EventStore reader ) {
		return (FleetEvent.VehicleSold) reader.getEventStream(BoundedContextStreams.domain("fleet"), FleetEvent.class)
				.query(EventFilter.matchAll()).getFirst().data();
	}

}
