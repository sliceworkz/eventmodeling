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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.sliceworkz.eventmodeling.capabilities.Audience.AGENTS;
import static org.sliceworkz.eventmodeling.capabilities.Audience.INTEGRATIONS;
import static org.sliceworkz.eventmodeling.capabilities.Audience.PERSONS;
import static org.sliceworkz.eventmodeling.capabilities.Channel.API;
import static org.sliceworkz.eventmodeling.capabilities.Channel.MCP;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContext;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextBuilder;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent.BoundedContextStarting;
import org.sliceworkz.eventmodeling.boundedcontext.StreamAppendingBoundedContextListener;
import org.sliceworkz.eventmodeling.capabilities.BusinessCapability;
import org.sliceworkz.eventmodeling.events.InstanceFactory;
import org.sliceworkz.eventmodeling.mock.boundedcontext.AbstractMockDomainTest;
import org.sliceworkz.eventmodeling.mock.boundedcontext.Mock;
import org.sliceworkz.eventmodeling.mock.capability.CapabilitySlices;
import org.sliceworkz.eventmodeling.mock.capability.countstock.CountStockFeatureSlice;
import org.sliceworkz.eventmodeling.mock.capability.crowded.OneOfTwoFeatureSlice;
import org.sliceworkz.eventmodeling.mock.capability.crowded.OtherOfTwoFeatureSlice;
import org.sliceworkz.eventmodeling.mock.capability.currentstock.CurrentStockFeatureSlice;
import org.sliceworkz.eventstore.events.Event;
import org.sliceworkz.eventstore.query.EventFilter;
import org.sliceworkz.eventstore.stream.EventStream;
import org.sliceworkz.eventstore.stream.EventStreamId;

/**
 * Pins what a slice says it offers outside the application's own screens: the declaration and what {@code build()}
 * refuses of it, which components it covers, and its announcement. Framework behaviour, so plain {@code @Test}s.
 */
public class BusinessCapabilityTest extends AbstractMockDomainTest {

	private static final Set<Class<?>> ALONE = Set.of(CurrentStockFeatureSlice.class, CountStockFeatureSlice.class);

	@AfterEach
	void declareNothing ( ) {
		CurrentStockFeatureSlice.declaration = builder -> { };
		CountStockFeatureSlice.declaration = builder -> { };
		OneOfTwoFeatureSlice.declaration = builder -> { };
		OtherOfTwoFeatureSlice.declaration = builder -> { };
	}

	private BoundedContextBuilder<Mock> builder ( Set<Class<?>> deployed ) {
		BoundedContextBuilder<Mock> builder = BoundedContext.newBuilder(Mock.class)
				.name("capabilities")
				.eventStorage(eventStorage())
				.instance(InstanceFactory.determine("unittests"));
		builder.features().rootPackage(CapabilitySlices.class.getPackage()).filter(slice -> deployed.contains(slice.getClass())).done();
		return builder;
	}

	private String refusal ( Consumer<BoundedContextBuilder<Mock>> declaration ) {
		CurrentStockFeatureSlice.declaration = declaration;
		return assertThrows(IllegalArgumentException.class, builder(ALONE)::build).getMessage();
	}

	@Test
	void aSliceSaysToWhomAndThroughWhat ( ) {
		CurrentStockFeatureSlice.declaration = builder -> builder.capability().forPersons(API).forIntegrations(API).forAgents(API, MCP);
		Mock context = buildBoundedContext(builder(ALONE));

		assertEquals(List.of(new BusinessCapability("mock/current-stock", "CurrentStock", "Capabilities",
				Map.of(PERSONS, Set.of(API), INTEGRATIONS, Set.of(API), AGENTS, Set.of(API, MCP)))), context.businessCapabilities());
		BusinessCapability capability = context.businessCapabilities().getFirst();
		assertTrue(capability.offeredTo(AGENTS, MCP));
		assertFalse(capability.offeredTo(PERSONS, MCP));
		assertTrue(capability.offeredThrough(MCP));
	}

	@Test
	void anEndpointIsOfTheSliceInItsPackage ( ) {
		CurrentStockFeatureSlice.declaration = builder -> builder.capability().forPersons(API);
		Mock context = buildBoundedContext(builder(ALONE));

		assertEquals(Optional.of("mock/current-stock"), context.businessCapabilityOf(CurrentStockFeatureSlice.handler().getClass()).map(BusinessCapability::id));
		assertEquals(Optional.empty(), context.businessCapabilityOf(CountStockFeatureSlice.handler().getClass()), "a slice that offers nothing");
		assertEquals(Optional.empty(), context.businessCapabilityOf(BusinessCapabilityTest.class), "a class of no slice");
		assertEquals(Optional.empty(), context.businessCapabilityOf(null));
	}

	@Test
	void aRenamedSliceKeepsItsId ( ) {
		CurrentStockFeatureSlice.declaration = builder -> builder.capability().id("stock-level").forPersons(API);
		assertEquals("mock/stock-level", buildBoundedContext(builder(ALONE)).businessCapabilities().getFirst().id());
	}

	@Test
	void whatCannotBeOfferedIsRefused ( ) {
		assertTrue(refusal(builder -> builder.capability().forIntegrations(API, MCP)).contains("CurrentStock is offered to integrations through MCP"));
		assertTrue(refusal(builder -> builder.capability()).contains("CurrentStock offers nothing"));
		assertTrue(refusal(builder -> builder.capability().id("Stock Level")).contains("kebab case"));
		assertTrue(refusal(builder -> builder.capability().id("one").id("two")).contains("two capability ids"));
		assertTrue(refusal(builder -> builder.capability().forPersons(API).forPersons(MCP)).contains("twice, differently"));
	}

	@Test
	void twoSlicesCannotHaveOneId ( ) {
		CountStockFeatureSlice.declaration = builder -> builder.capability().id("current-stock").forPersons(API);
		String message = refusal(builder -> builder.capability().forPersons(API));
		assertTrue(message.contains("both have id mock/current-stock"), message);
	}

	/** A package is how an endpoint is told to be a slice's: what one offered would open its neighbour's too. */
	@Test
	void aSliceSharingItsPackageCannotOfferAnythingEvenWhenTheOtherIsNotDeployed ( ) {
		OneOfTwoFeatureSlice.declaration = builder -> builder.capability().forPersons(API);
		String message = assertThrows(IllegalArgumentException.class, builder(Set.of(OneOfTwoFeatureSlice.class))::build).getMessage();
		assertTrue(message.contains("OneOfTwo shares package") && message.contains("with OtherOfTwo"), message);
	}

	@Test
	void onlyASliceDeclaresOne ( ) {
		assertThrows(IllegalStateException.class, () -> builder(ALONE).capability());
	}

	@Test
	void itIsAnnouncedAndReadBackFromAMonitoringStream ( ) {
		CurrentStockFeatureSlice.declaration = builder -> builder.capability().forAgents(MCP);
		EventStream<BoundedContextEvent> monitoring = eventStore().getEventStream(EventStreamId.forContext("monitoring"), BoundedContextEvent.class);
		Mock context = buildBoundedContext(builder(ALONE).listener(new StreamAppendingBoundedContextListener(monitoring)));

		BoundedContextStarting starting = monitoring.query(EventFilter.forTypes(BoundedContextStarting.class)).stream().map(Event::data)
				.map(BoundedContextStarting.class::cast).findFirst().orElseThrow();
		assertEquals(context.businessCapabilities(), starting.businessCapabilities());
		assertNull(new BoundedContextStarting("c", "l", "p", "x", Set.of(), Set.of(), Set.of(), List.of()).businessCapabilities(),
				"a start from before says nothing, which is not offering nothing");
	}

}
