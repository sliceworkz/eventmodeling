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
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;

import org.sliceworkz.eventmodeling.automation.Automation;
import org.sliceworkz.eventmodeling.automation.AutomationContext;
import org.sliceworkz.eventmodeling.automation.AutomationStatus;
import org.sliceworkz.eventmodeling.automation.Partition;
import org.sliceworkz.eventmodeling.boundedcontext.AllCapabilities;
import org.sliceworkz.eventmodeling.boundedcontext.LifecycleCapability;
import org.sliceworkz.eventmodeling.events.Instance;
import org.sliceworkz.eventmodeling.events.Tracing;
import org.sliceworkz.eventmodeling.module.boundedcontext.BoundedContextEventEmitter;
import org.sliceworkz.eventmodeling.observability.BoundedContextObserver;
import org.sliceworkz.eventmodeling.module.threading.ProcessorMode;
import org.sliceworkz.eventmodeling.module.threading.ProcessorIdentification;
import org.sliceworkz.eventmodeling.module.threading.ProcessorNames;
import org.sliceworkz.eventmodeling.module.threading.ProcessorThreadManager;
import org.sliceworkz.eventstore.events.Lease;
import org.sliceworkz.eventstore.stream.EventStream;


public class AutomationModule<DOMAIN_EVENT_TYPE,INBOUND_EVENT_TYPE,OUTBOUND_EVENT_TYPE> implements LifecycleCapability {

	private EventStream<DOMAIN_EVENT_TYPE> domainEventStream;

	private String boundedContext;
	private AllCapabilities<DOMAIN_EVENT_TYPE,INBOUND_EVENT_TYPE,OUTBOUND_EVENT_TYPE> capabilitiesDelegate;
	private ProcessorThreadManager<DOMAIN_EVENT_TYPE> processorThreadManager;
	private final List<AutomationProcessor<?,DOMAIN_EVENT_TYPE>> automationProcessors;
	private final AutomationLayoutWatch layoutWatch;

	/** How often the leases are looked at for another partition layout, unless the builder says otherwise. */
	public static final Duration DEFAULT_LAYOUT_WATCH_INTERVAL = AutomationLayoutWatch.DEFAULT_INTERVAL;

	private Instance instance;
	private BoundedContextObserver observer;
	private BoundedContextEventEmitter eventEmitter;

	public AutomationModule ( String boundedContext, EventStream<DOMAIN_EVENT_TYPE> domainEventStream, Collection<Automation<?,DOMAIN_EVENT_TYPE>> automations, Instance instance, BoundedContextObserver observer, BoundedContextEventEmitter eventEmitter ) {
		this(boundedContext, domainEventStream, automations, instance, observer, eventEmitter, null, AutomationLayoutWatch.DEFAULT_INTERVAL);
	}

	/**
	 * @param leases what the storage reports of the leases in the deployment, to watch for another
	 *        partition layout of these automations; {@code null} watches nothing
	 * @param layoutWatchInterval how often the leases are looked at while the module runs
	 */
	public AutomationModule ( String boundedContext, EventStream<DOMAIN_EVENT_TYPE> domainEventStream, Collection<Automation<?,DOMAIN_EVENT_TYPE>> automations, Instance instance, BoundedContextObserver observer, BoundedContextEventEmitter eventEmitter,
			Supplier<List<Lease>> leases, Duration layoutWatchInterval ) {
		this.boundedContext = boundedContext;
		this.domainEventStream = domainEventStream;
		this.instance = instance;
		this.observer = observer;
		this.eventEmitter = eventEmitter;

		this.automationProcessors = createAutomationProcessors(automations);

		this.processorThreadManager = new ProcessorThreadManager<DOMAIN_EVENT_TYPE>(ProcessorIdentification.TYPE_AUTOMATION, automationProcessors);
		this.layoutWatch = leases == null || automationProcessors.isEmpty() ? null
				: new AutomationLayoutWatch(boundedContext, automationProcessors, leases, layoutWatchInterval, eventEmitter);
	}

	/**
	 * The state of every automation on this instance, in registration order.
	 *
	 * @see org.sliceworkz.eventmodeling.automation.AutomationAdminCapability#automations()
	 */
	/** The processors of this module, all leader-only by construction, for the leader elector. */
	public List<AutomationProcessor<?,DOMAIN_EVENT_TYPE>> leaderOnlyProcessors ( ) {
		return automationProcessors;
	}

	public List<AutomationStatus> automations ( ) {
		return automationProcessors.stream().map(AutomationProcessor::status).toList();
	}

	/**
	 * Restarts a stopped automation on this instance.
	 *
	 * @see org.sliceworkz.eventmodeling.automation.AutomationAdminCapability#restartAutomation(String)
	 */
	public boolean restartAutomation ( String automation ) {
		// every one of them, not the first that does something: a partitioned automation named by its
		// name restarts all its partitions
		boolean restarted = false;
		for ( AutomationProcessor<?,DOMAIN_EVENT_TYPE> processor : processors(automation) ) {
			restarted |= processor.restart();
		}
		return restarted;
	}

	/**
	 * Stops a running automation on this instance.
	 *
	 * @see org.sliceworkz.eventmodeling.automation.AutomationAdminCapability#stopAutomation(String)
	 */
	public boolean stopAutomation ( String automation ) {
		boolean stopped = false;
		for ( AutomationProcessor<?,DOMAIN_EVENT_TYPE> processor : processors(automation) ) {
			stopped |= processor.stopByOperator();
		}
		return stopped;
	}

	/**
	 * The processors an id names: the one whose id it is, or every partition of the partitioned
	 * automation whose name it is.
	 */
	private List<AutomationProcessor<?,DOMAIN_EVENT_TYPE>> processors ( String automation ) {
		List<AutomationProcessor<?,DOMAIN_EVENT_TYPE>> named = automationProcessors.stream()
				.filter(p -> p.automationId().equals(automation))
				.toList();
		if ( named.isEmpty() ) {
			named = automationProcessors.stream()
					.filter(p -> !p.partition().isWhole() && p.automationName().equals(automation))
					.toList();
		}
		if ( named.isEmpty() ) {
			throw new IllegalArgumentException("no automation '%s' is registered on bounded context '%s', known are %s".formatted(
					automation, boundedContext, automationProcessors.stream().map(AutomationProcessor::automationId).toList()));
		}
		return named;
	}

	public void setCapabilitiesDelegate ( AllCapabilities<DOMAIN_EVENT_TYPE, INBOUND_EVENT_TYPE, OUTBOUND_EVENT_TYPE> delegate ) {
		this.capabilitiesDelegate = delegate;
	}

	private AutomationContext<DOMAIN_EVENT_TYPE> createAutomationContext ( Tracing tracing ) {
		return new AutomationContextImpl<>(capabilitiesDelegate, tracing);
	}
	
	List<AutomationProcessor<?,DOMAIN_EVENT_TYPE>> createAutomationProcessors ( Collection<Automation<?,DOMAIN_EVENT_TYPE>> automations ) {
		List<AutomationProcessor<?,DOMAIN_EVENT_TYPE>> result = new ArrayList<>();

		// An automation's simple name is its identity: it keys the bookmark that records how far it has
		// got, the metric tags, and the id AutomationAdminCapability addresses it by - see ProcessorNames
		// for what a duplicate or an unstable one costs.
		ProcessorNames names = ProcessorNames.of(ProcessorIdentification.TYPE_AUTOMATION);
		automations.forEach(names::claim);

		// A partitioned automation is a processor per partition, each named by the automation's name and
		// its partition (Partition.idOf): its own bookmark, its own lease, its own thread. The whole of an
		// automation that is not partitioned keeps the automation's name, and so the bookmark and lease it
		// always had.
		automations.forEach(a->Partition.all(a.partitions()).forEach(partition->result.add(new AutomationProcessor<>(
				ProcessorIdentification.ProcessorIdentificationBuilder.newBuilder(instance)
					.context(boundedContext)
					.automation()
					.name(partition.idOf(a.getClass().getSimpleName()))
					.shared()
				.build(),
				// Must mirror the storage class the projector chose for this read model
				// (see ReadModelModule.createProjectorProcessors); otherwise the automation
				// watches a bookmark that nobody writes and handle() never fires. Both sides
				// derive it from the todo list itself, so they cannot drift apart.
				ProcessorIdentification.ProcessorIdentificationBuilder.newBuilder(instance)
					.context(boundedContext)
					.readmodel()
					.name(a.getTodoList().readmodelName())
					.storage(a.getTodoList().storage())
				.build(),
				domainEventStream, this::createAutomationContext, a, partition, ProcessorMode.RUNNING_ON_SINGLE_LEADER, instance, boundedContext, observer, eventEmitter)))
		);
		return result;
	}

	@Override
	public void start ( ) {
		this.processorThreadManager.start();
		if ( layoutWatch != null ) {
			layoutWatch.start();
		}
	}

	@Override
	public void stop ( ) {
		if ( layoutWatch != null ) {
			layoutWatch.stop();
		}
		this.processorThreadManager.stop();
	}

	@Override
	public void terminate ( ) {
		if ( layoutWatch != null ) {
			layoutWatch.stop();
		}
		this.processorThreadManager.terminate();
	}

	/** Looks at the leases once, as the watch does every interval; for tests. */
	public void watchLayoutsOnce ( ) {
		if ( layoutWatch != null ) {
			layoutWatch.lookOnce();
		}
	}

}
