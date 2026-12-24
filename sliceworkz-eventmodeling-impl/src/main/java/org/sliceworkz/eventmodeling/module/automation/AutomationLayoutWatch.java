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

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sliceworkz.eventmodeling.automation.Partition;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent;
import org.sliceworkz.eventmodeling.module.boundedcontext.BoundedContextEventEmitter;
import org.sliceworkz.eventmodeling.module.threading.Parking;
import org.sliceworkz.eventmodeling.module.threading.ProcessorIdentification;
import org.sliceworkz.eventstore.events.Lease;

/**
 * Watches the deployment for another partition layout of this context's automations.
 * <p>
 * Each partition of an automation holds a lease named by its processor —
 * {@code <context>/automation/<automation>~<index>of<count>[shared]}, or without the partition for the
 * whole — so an instance running the same automation under another count shows as a live lease of the
 * same automation under another count. Two layouts running at once both handle the same items, since
 * nothing about one layout's bookmarks and leases keeps the other off them. This does not stop anything:
 * it cannot tell which layout is the one meant. It reports what it sees — an
 * {@link BoundedContextEvent.AutomationLayoutConflictDetected} when the set of other layouts changes, an
 * {@link BoundedContextEvent.AutomationLayoutConflictResolved} when it empties, the layouts on every
 * partition's {@code AutomationStatus} for the health check, and a WARN line — and leaves the choice to
 * an operator.
 * <p>
 * A lease is live when its heartbeat plus its ttl reaches the newest heartbeat the storage reports:
 * expiry is the storage's clock's business, and the newest heartbeat is the nearest thing to that clock
 * a reader has. A released lease is backdated by the storage, so a layout stopped through the management
 * stream stops counting at once. A storage without leases reports none, and the watch stops looking.
 */
final class AutomationLayoutWatch implements Runnable {

	private static final Logger LOGGER = LoggerFactory.getLogger(AutomationLayoutWatch.class);

	/** How often the leases are looked at: often enough to notice a rolling deploy, rarely enough to cost nothing. */
	static final Duration DEFAULT_INTERVAL = Duration.ofMinutes(1);

	private final String boundedContext;
	private final Map<String, List<AutomationProcessor<?,?>>> processorsByAutomation = new LinkedHashMap<>();
	private final Supplier<List<Lease>> leases;
	private final Duration interval;
	private final BoundedContextEventEmitter eventEmitter;
	/**
	 * A lock and never a monitor: it is held while the leases are read from the storage, and on Java 21 through 23 a
	 * virtual thread waiting inside {@code synchronized} keeps its carrier (see {@link Parking}). On one processor
	 * nothing else then runs, the thread this one waits for included.
	 */
	private final ReentrantLock lock = new ReentrantLock();
	private final Parking parking = new Parking();
	private final Map<String, List<Integer>> reported = new LinkedHashMap<>();

	private volatile boolean running;
	private volatile boolean unsupported;
	private Thread thread;

	AutomationLayoutWatch ( String boundedContext, List<? extends AutomationProcessor<?,?>> processors, Supplier<List<Lease>> leases,
			Duration interval, BoundedContextEventEmitter eventEmitter ) {
		this.boundedContext = boundedContext;
		processors.forEach(p -> processorsByAutomation.computeIfAbsent(p.automationName(), name -> new ArrayList<>()).add(p));
		this.leases = leases;
		this.interval = interval;
		this.eventEmitter = eventEmitter;
	}

	void start ( ) {
		lock.lock();
		try {
			if ( running || unsupported ) {
				return;
			}
			running = true;
			thread = Thread.ofVirtual().name("automation-layout-watch/" + boundedContext).start(this);
		} finally {
			lock.unlock();
		}
	}

	void stop ( ) {
		lock.lock();
		try {
			running = false;
			parking.wake();
			thread = null;
		} finally {
			lock.unlock();
		}
	}

	@Override
	public void run ( ) {
		while ( running && !unsupported ) {
			lookOnce();
			try {
				parking.park(interval.toMillis(), () -> !running);
			} catch ( InterruptedException e ) {
				Thread.currentThread().interrupt();
				return;
			}
		}
	}

	/** Reads the leases once and reports what changed. */
	void lookOnce ( ) {
		lock.lock();
		try {
			if ( unsupported ) {
				return;
			}
			List<Lease> all;
			try {
				all = leases.get();
			} catch ( UnsupportedOperationException noLeases ) {
				// a storage without leases elects nobody: every instance runs everything, whatever its layout
				unsupported = true;
				return;
			} catch ( RuntimeException e ) {
				LOGGER.debug("could not read the leases to watch the automations' partition layouts of '{}': {}", boundedContext, e.getMessage());
				return;
			}
			Map<String, TreeSet<Integer>> others = otherLayouts(all);
			processorsByAutomation.forEach(( automation, processors ) -> {
				List<Integer> now = List.copyOf(others.getOrDefault(automation, new TreeSet<>()));
				List<Integer> before = reported.getOrDefault(automation, List.of());
				processors.forEach(p -> p.conflictingLayouts(now));
				if ( now.equals(before) ) {
					return;
				}
				reported.put(automation, now);
				AutomationProcessor<?,?> any = processors.get(0);
				int partitions = any.partition().count();
				BoundedContextEvent.FeatureSlice slice = eventEmitter.sliceFor(any.automation().getClass());
				if ( now.isEmpty() ) {
					LOGGER.info("automation '{}' of '{}' no longer sees another partition layout running", automation, boundedContext);
					eventEmitter.emit(new BoundedContextEvent.AutomationLayoutConflictResolved(boundedContext, automation, partitions, slice));
				} else {
					LOGGER.warn("automation '{}' of '{}' runs in {} partition(s) here, and is also running as {} partition(s) elsewhere: both handle the same items until the instances of one layout are stopped",
							automation, boundedContext, partitions, now);
					eventEmitter.emit(new BoundedContextEvent.AutomationLayoutConflictDetected(boundedContext, automation, partitions, now, slice));
				}
			});
		} finally {
			lock.unlock();
		}
	}

	/** Per automation of ours, the partition counts other than ours that a live lease names. */
	private Map<String, TreeSet<Integer>> otherLayouts ( List<Lease> all ) {
		Map<String, TreeSet<Integer>> result = new LinkedHashMap<>();
		if ( all == null || all.isEmpty() ) {
			return result;
		}
		Instant newest = all.stream().map(Lease::heartbeatAt).max(Instant::compareTo).orElseThrow();
		String prefix = boundedContext + "/" + ProcessorIdentification.TYPE_AUTOMATION + "/";
		String suffix = "[shared]";
		for ( Lease lease : all ) {
			String name = lease.leaseName();
			if ( name == null || !name.startsWith(prefix) || !name.endsWith(suffix) || lease.isExpiredAt(newest) ) {
				continue;
			}
			String id = name.substring(prefix.length(), name.length() - suffix.length());
			Partition.parse(id).ifPresent(named -> {
				List<AutomationProcessor<?,?>> ours = processorsByAutomation.get(named.automation());
				if ( ours != null && ours.get(0).partition().count() != named.partition().count() ) {
					result.computeIfAbsent(named.automation(), automation -> new TreeSet<>()).add(named.partition().count());
				}
			});
		}
		return result;
	}

}
