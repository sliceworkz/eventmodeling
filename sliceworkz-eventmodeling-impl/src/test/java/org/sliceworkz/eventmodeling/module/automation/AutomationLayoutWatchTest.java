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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.LockSupport;

import org.junit.jupiter.api.Test;

import jdk.jfr.consumer.RecordingStream;

/**
 * The watch reads the leases from the storage on a virtual thread. Holding a monitor meanwhile would keep
 * that thread's carrier on Java 21 through 23, and on one processor nothing else would run, whoever this
 * read waits for included. What the watch reports is pinned by {@code PartitionedAutomationTest}.
 */
public class AutomationLayoutWatchTest {

	@Test
	void readingTheLeasesKeepsNoCarrier ( ) throws Exception {
		List<String> kept = new CopyOnWriteArrayList<>();
		try ( RecordingStream recording = new RecordingStream() ) {
			recording.enable("jdk.VirtualThreadPinned").withStackTrace().withoutThreshold();
			recording.onEvent("jdk.VirtualThreadPinned", event -> {
				String stack = String.valueOf(event.getStackTrace());
				if ( stack.contains("AutomationLayoutWatch") ) {
					kept.add(stack);
				}
			});
			recording.startAsync();
			AutomationLayoutWatch watch = new AutomationLayoutWatch("context", List.of(), ( ) -> {
				LockSupport.parkNanos(Duration.ofMillis(50).toNanos());
				return List.of();
			}, Duration.ofMinutes(1), null);
			Thread.ofVirtual().start(watch::lookOnce).join();
			recording.stop();
		}
		assertEquals(List.of(), kept);
	}

}
