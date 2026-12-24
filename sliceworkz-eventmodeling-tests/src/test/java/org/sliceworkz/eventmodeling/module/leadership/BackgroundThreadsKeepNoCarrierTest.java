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
package org.sliceworkz.eventmodeling.module.leadership;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContext;
import org.sliceworkz.eventmodeling.events.InstanceFactory;
import org.sliceworkz.eventmodeling.mock.boundedcontext.AbstractMockDomainTest;
import org.sliceworkz.eventmodeling.mock.boundedcontext.Mock;
import org.sliceworkz.eventmodeling.mock.boundedcontext.MockDomainEvent;
import org.sliceworkz.eventmodeling.module.readmodels.CustomerValuesReadModel;
import org.sliceworkz.eventmodeling.readmodels.CachePolicy;
import org.sliceworkz.eventmodeling.readmodels.ReadModel;
import org.sliceworkz.eventmodeling.readmodels.ReadModelStorage;
import org.sliceworkz.eventstore.events.Event;
import org.sliceworkz.eventstore.query.EventFilter;

import jdk.jfr.consumer.RecordingStream;

/**
 * The threads a bounded context runs beside its processors wait on a lock and never in a monitor. On Java 21
 * through 23 a virtual thread that waits holding a monitor keeps its carrier: the elector then holds one for
 * as long as the storage takes to answer, and on one processor the request it waits for cannot run either, so
 * every heartbeat stops everything for half a heartbeat.
 */
public class BackgroundThreadsKeepNoCarrierTest extends AbstractMockDomainTest {

	private static final List<String> THREADS = List.of("LeaderElector.run", "CachedReadModelReporter.run", "AutomationLayoutWatch.run");

	@Test
	void electingAndReportingKeepNoCarrier ( ) throws Exception {
		List<String> kept = new CopyOnWriteArrayList<>();
		List<Object> reported = new CopyOnWriteArrayList<>();
		CustomerValuesReadModel cached = new CustomerValuesReadModel(CachePolicy.maxEntries(10).reportEvery(Duration.ofSeconds(1)));
		try ( RecordingStream recording = new RecordingStream() ) {
			recording.enable("jdk.VirtualThreadPinned").withStackTrace().withoutThreshold();
			recording.onEvent("jdk.VirtualThreadPinned", event -> {
				if ( event.getStackTrace() != null ) {
					event.getStackTrace().getFrames().stream()
							.map(frame -> frame.getMethod().getType().getName().replaceAll(".*\\.", "") + "." + frame.getMethod().getName())
							.filter(THREADS::contains).forEach(kept::add);
				}
			});
			recording.startAsync();
			Mock mock = buildBoundedContext(BoundedContext.newBuilder(Mock.class)
					.name("UnitTestBoundedContext")
					.instance(InstanceFactory.determine("unit-test"))
					.eventStorage(new LeaderElectionTest.SlowLeaseStorage(eventStorage(), Duration.ofMillis(30)))
					.leadershipIntervals(Duration.ofMillis(200), Duration.ofMillis(800))
					.listener(event -> {
						if ( event.data() instanceof BoundedContextEvent.CachedReadModelSummarized ) {
							// a listener writing to a database waits like this
							sleep(30);
							reported.add(event.data());
						}
					})
					.readmodel(new Shared()).eventuallyConsistent()
					.readmodel(cached).eventuallyConsistent());
			mock.read(CustomerValuesReadModel.class).get(CustomerValuesReadModel.CUSTOMER.id("c1"));
			waitBecauseOfEventualConsistency(( ) -> !reported.isEmpty(), Duration.ofSeconds(5));
			recording.stop();
		}
		assertEquals(List.of(), kept);
	}

	private static void sleep ( long millis ) {
		try {
			Thread.sleep(millis);
		} catch ( InterruptedException e ) {
			Thread.currentThread().interrupt();
		}
	}

	/** Projected by the elected leader, so there is a lease to ask for. */
	static class Shared implements ReadModel<MockDomainEvent> {

		@Override
		public ReadModelStorage storage ( ) {
			return ReadModelStorage.SHARED;
		}

		@Override
		public EventFilter eventFilter ( ) {
			return EventFilter.matchAll();
		}

		@Override
		public void when ( Event<MockDomainEvent> event ) { }
	}

}
