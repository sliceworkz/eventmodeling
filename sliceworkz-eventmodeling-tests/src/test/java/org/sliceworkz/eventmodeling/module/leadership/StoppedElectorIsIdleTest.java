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

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContext;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent.LeadershipAcquired;
import org.sliceworkz.eventmodeling.events.InstanceFactory;
import org.sliceworkz.eventmodeling.mock.boundedcontext.AbstractMockDomainTest;
import org.sliceworkz.eventmodeling.mock.boundedcontext.Mock;

/**
 * The elector of a stopped context waits for the next start and does nothing meanwhile. Its rounds are
 * spaced from the start of the last one, which stands still while it is paused: waiting for that moment
 * again would be no wait at all, and a processor kept busy per stopped context.
 */
public class StoppedElectorIsIdleTest extends AbstractMockDomainTest {

	private static final Duration HEARTBEAT = Duration.ofMillis(100);

	@Test
	void aStoppedContextUsesNoProcessorAndElectsAgainOnceStarted ( ) throws InterruptedException {
		List<BoundedContextEvent> events = new CopyOnWriteArrayList<>();
		Mock mock = buildBoundedContext(BoundedContext.newBuilder(Mock.class)
				.name("UnitTestBoundedContext")
				.instance(InstanceFactory.determine("unit-test"))
				.eventStorage(eventStorage())
				.leadershipIntervals(HEARTBEAT, Duration.ofMillis(400))
				.listener(event -> events.add(event.data()))
				.readmodel(new BackgroundThreadsKeepNoCarrierTest.Shared()).eventuallyConsistent());
		waitBecauseOfEventualConsistency(( ) -> acquired(events) == 1, Duration.ofSeconds(5));

		mock.stop();
		Thread.sleep(HEARTBEAT.multipliedBy(3));

		long before = processorNanos();
		Thread.sleep(1000);
		long used = processorNanos() - before;
		assertTrue(used < Duration.ofMillis(500).toNanos(), "a stopped context used %d ms of processor time in a second".formatted(used / 1_000_000));

		mock.start();
		waitBecauseOfEventualConsistency(( ) -> acquired(events) == 2, Duration.ofSeconds(5));

		// and its heartbeat goes on: the lease is still held well past its ttl
		Thread.sleep(1000);
		assertTrue(events.stream().filter(BoundedContextEvent.LeadershipReleased.class::isInstance).count() == 1, "only the stop released it");
	}

	private static long acquired ( List<BoundedContextEvent> events ) {
		return events.stream().filter(LeadershipAcquired.class::isInstance).count();
	}

	private static long processorNanos ( ) {
		return ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getProcessCpuTime();
	}
}
