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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContext;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextBuilder;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent.BoundedContextStarting;
import org.sliceworkz.eventmodeling.events.InstanceFactory;
import org.sliceworkz.eventmodeling.mock.boundedcontext.AbstractMockDomainTest;
import org.sliceworkz.eventmodeling.mock.boundedcontext.Mock;
import org.sliceworkz.eventstore.EventStore;
import org.sliceworkz.eventstore.events.EventType;
import org.sliceworkz.eventstore.events.Tags;
import org.sliceworkz.eventstore.query.EventFilter;
import org.sliceworkz.eventstore.spi.EventStorage.EventToStore;
import org.sliceworkz.eventstore.stream.AppendCriteria;
import org.sliceworkz.eventstore.stream.EventStream;
import org.sliceworkz.eventstore.stream.EventStreamId;

/**
 * A bounded context announces the version of the application it runs in on {@link BoundedContextStarting}, when the
 * application gave one to the builder, so a reader such as the dashboard can tell which build each instance runs.
 */
public class ApplicationVersionAnnouncementTest extends AbstractMockDomainTest {

	private static final String CONTEXT_NAME = "ApplicationVersionAnnouncementTestBoundedContext";

	private final List<BoundedContextEvent> received = Collections.synchronizedList(new ArrayList<>());

	@Test
	void theVersionGivenToTheBuilderIsAnnounced ( ) {
		assertEquals("1.4.2-SNAPSHOT", announced(builder().applicationVersion("  1.4.2-SNAPSHOT ")));
	}

	@Test
	void aContextGivenNoVersionAnnouncesNone ( ) {
		assertNull(announced(builder()));
	}

	@Test
	void aBlankVersionIsRefused ( ) {
		assertThrows(IllegalArgumentException.class, ( ) -> builder().applicationVersion(" "));
		assertThrows(IllegalArgumentException.class, ( ) -> builder().applicationVersion(null));
	}

	@Test
	void aStartingEventStoredBeforeTheAnnouncementReadsAsUnknownAndANewOneRoundTrips ( ) {
		EventStreamId streamId = EventStreamId.forContext(CONTEXT_NAME).withPurpose("kernel");
		eventStorage().append(AppendCriteria.none(), streamId, List.of(
				new EventToStore(streamId, EventType.of(BoundedContextStarting.class),
						"{\"boundedContext\":\"orders\",\"logical\":\"orders\",\"physical\":\"orders-1\",\"process\":\"p1\"}", Tags.none(), null),
				new EventToStore(streamId, EventType.of(BoundedContextStarting.class),
						"{\"boundedContext\":\"orders\",\"logical\":\"orders\",\"physical\":\"orders-1\",\"process\":\"p2\","
								+ "\"applicationVersion\":\"2.0.0\"}", Tags.none(), null)));

		EventStream<BoundedContextEvent> stream = EventStore.on(eventStorage()).build().getEventStream(streamId, BoundedContextEvent.class);
		List<BoundedContextEvent> read = stream.query(EventFilter.matchAll()).stream().map(e -> e.data()).toList();

		assertNull(((BoundedContextStarting) read.get(0)).applicationVersion());
		assertEquals("2.0.0", ((BoundedContextStarting) read.get(1)).applicationVersion());
	}

	private BoundedContextBuilder<Mock> builder ( ) {
		return BoundedContext.newBuilder(Mock.class)
				.name(CONTEXT_NAME)
				.eventStorage(eventStorage())
				.instance(InstanceFactory.determine("unittests"))
				.listener(event -> received.add(event.data()));
	}

	private String announced ( BoundedContextBuilder<Mock> builder ) {
		buildBoundedContext(builder);
		return received.stream().filter(BoundedContextStarting.class::isInstance).map(BoundedContextStarting.class::cast)
				.findFirst().orElseThrow().applicationVersion();
	}

}
