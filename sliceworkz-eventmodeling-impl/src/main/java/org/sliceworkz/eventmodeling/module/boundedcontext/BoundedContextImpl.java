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

import java.time.Duration;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sliceworkz.eventmodeling.capabilities.BusinessCapability;
import org.sliceworkz.eventmodeling.module.timing.Elapsed;
import org.sliceworkz.eventmodeling.aggregates.Aggregate;
import org.sliceworkz.eventmodeling.automation.AutomationStatus;
import org.sliceworkz.eventmodeling.boundedcontext.AllCapabilities;
import org.sliceworkz.eventmodeling.boundedcontext.PrivacyCapability;
import org.sliceworkz.eventmodeling.commands.Command;
import org.sliceworkz.eventmodeling.commands.CommandExecutionResult;
import org.sliceworkz.eventmodeling.commands.CommandWithResult;
import org.sliceworkz.eventmodeling.commands.Execution;
import org.sliceworkz.eventmodeling.module.dcb.RetryOnConflict;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent.BoundedContextStarted;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent.BoundedContextStarting;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextHealth;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextState;
import org.sliceworkz.eventmodeling.boundedcontext.ProcessorKind;
import org.sliceworkz.eventmodeling.boundedcontext.ProcessorStatus;
import org.sliceworkz.eventmodeling.events.Instance;
import org.sliceworkz.eventmodeling.events.Tracing;
import org.sliceworkz.eventmodeling.events.TracingScope;
import org.sliceworkz.eventmodeling.rules.BusinessRule;
import org.sliceworkz.eventmodeling.rules.Evaluation;
import org.sliceworkz.eventmodeling.observability.BoundedContextObserver;
import org.sliceworkz.eventmodeling.observability.Observation;
import org.sliceworkz.eventmodeling.observability.Outcome;
import org.sliceworkz.eventmodeling.module.aggregates.AggregateModule;
import org.sliceworkz.eventmodeling.module.automation.AutomationModule;
import org.sliceworkz.eventmodeling.module.dcb.DCBModule;
import org.sliceworkz.eventmodeling.module.health.HealthReporter;
import org.sliceworkz.eventmodeling.module.inbound.InboundModule;
import org.sliceworkz.eventmodeling.module.leadership.LeaderElector;
import org.sliceworkz.eventmodeling.module.management.ManagementModule;
import org.sliceworkz.eventmodeling.module.ports.PortReporter;
import org.sliceworkz.eventmodeling.module.outbound.OutboundModule;
import org.sliceworkz.eventmodeling.module.outbound.PublisherModule;
import org.sliceworkz.eventmodeling.module.policy.PolicyModule;
import org.sliceworkz.eventstore.events.EventId;
import org.sliceworkz.eventmodeling.module.readmodels.ReadModelModule;
import org.sliceworkz.eventmodeling.inbound.InboundCapabilities;
import org.sliceworkz.eventmodeling.outbound.OutboundCapabilities;
import org.sliceworkz.eventmodeling.readmodels.ReadModel;
import org.sliceworkz.eventmodeling.readmodels.UnboundedReadModelCapability;
import org.sliceworkz.eventmodeling.slices.Aspect;
import org.sliceworkz.eventmodeling.slices.Slice;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContext;
import org.sliceworkz.eventstore.EventStore;
import org.sliceworkz.eventstore.shredding.DataSubject;
import org.sliceworkz.eventstore.shredding.ErasureReason;
import org.sliceworkz.eventstore.shredding.ErasureReport;
import org.sliceworkz.eventstore.shredding.SubjectErasureReport;
import org.sliceworkz.eventstore.events.EphemeralEvent;
import org.sliceworkz.eventstore.events.Event;
import org.sliceworkz.eventstore.events.EventReference;
import org.sliceworkz.eventstore.events.EventType;
import org.sliceworkz.eventstore.events.Tags;
import org.sliceworkz.eventstore.stream.AppendCriteria;
import org.sliceworkz.eventstore.stream.EventStream;


/**
 * The bounded context itself.
 * <p>
 * It implements {@link BoundedContext} rather than only the capability interfaces that make it up, and
 * that is load bearing rather than tidiness. A context is handed to the caller as a
 * {@link java.lang.reflect.Proxy} over their own context interface, and the proxy forwards by
 * {@code Method.invoke(this, args)} — which requires this object to be an instance of the interface
 * <em>declaring</em> the method. {@link BoundedContext#name()} is declared on {@code BoundedContext} and
 * nowhere else, so anything this class does not implement is a method no proxied context can call.
 */
public class BoundedContextImpl<DOMAIN_EVENT_TYPE,INBOUND_EVENT_TYPE,OUTBOUND_EVENT_TYPE> implements BoundedContext<DOMAIN_EVENT_TYPE, INBOUND_EVENT_TYPE, OUTBOUND_EVENT_TYPE>, AllCapabilities<DOMAIN_EVENT_TYPE, INBOUND_EVENT_TYPE, OUTBOUND_EVENT_TYPE>, UnboundedReadModelCapability<DOMAIN_EVENT_TYPE> {

	private static final Logger LOGGER = LoggerFactory.getLogger(BoundedContextImpl.class);

	/**
	 * The store this context runs on, built by the builder over the storage the caller supplied. Held
	 * only to close it on {@link #terminate()}: it is ours, the storage under it is not.
	 */
	private EventStore eventStore;

	private EventStream<DOMAIN_EVENT_TYPE> domainEventStream;

	private ReadModelModule<DOMAIN_EVENT_TYPE> readmodelModule;
	private ReadModelModule<INBOUND_EVENT_TYPE> inboundReadmodelModule;
	private ReadModelModule<OUTBOUND_EVENT_TYPE> outboundReadmodelModule;
	/** {@code inbound()} and {@code outbound()}: made once, since a caller may keep the narrow reference it narrows them to. */
	private final InboundCapabilities<INBOUND_EVENT_TYPE> inboundCapabilities = new InboundCapabilitiesImpl();
	private final OutboundCapabilities<OUTBOUND_EVENT_TYPE> outboundCapabilities = new OutboundCapabilitiesImpl();
	private DCBModule<DOMAIN_EVENT_TYPE> dcbDomainModule;
	private AggregateModule<DOMAIN_EVENT_TYPE> aggregateModule;
	private AutomationModule<DOMAIN_EVENT_TYPE,INBOUND_EVENT_TYPE,OUTBOUND_EVENT_TYPE> automationModule;
	private InboundModule<DOMAIN_EVENT_TYPE,INBOUND_EVENT_TYPE,OUTBOUND_EVENT_TYPE> inboundModule;
	private OutboundModule<OUTBOUND_EVENT_TYPE> outboundModule;
	private PublisherModule<DOMAIN_EVENT_TYPE,OUTBOUND_EVENT_TYPE> publisherModule;
	private PolicyModule<DOMAIN_EVENT_TYPE> policyModule;
	private LeaderElector leaderElector;
	/** The operator's channel into this instance, or {@code null} when the builder was given no instruction stream. */
	private ManagementModule managementModule;
	
	private List<? extends Slice<? extends BoundedContext<?,?,?>>> deployedFeatureSlices;
	private List<? extends Slice<? extends BoundedContext<?,?,?>>> undeployedFeatureSlices;

	/** The context as each slice's {@code start...} methods are handed it, one per slice, kept across restarts. */
	private final Map<Slice<?>, BoundedContext<?,?,?>> sliceViews = new IdentityHashMap<>();

	private boolean startCommands;
	private boolean startQueries;
	private boolean startAutomations;
	private boolean startProjections;

	private BoundedContext<?,?,?> selfReference;

	private String name;
	private Instance instance;
	private BoundedContextEventEmitter eventEmitter;

	/**
	 * BUILT → STARTING → RUNNING ⇄ STOPPED → TERMINATED. The stop() → start() restart path is
	 * supported; TERMINATED is terminal. Transitions are decided under this object's monitor, but the
	 * module work of start() and stop() runs outside it: start() blocks until the ephemeral read models
	 * are projected (minutes, worst case), and terminate() runs from a JVM shutdown hook — a lock held
	 * across that wait would park the shutdown behind it. STARTING is that wait, a state of its own so a
	 * readiness probe can tell it from RUNNING; stop() and terminate() treat it as started.
	 */
	private volatile BoundedContextState lifecycleState = BoundedContextState.BUILT;

	/**
	 * The start in progress, from the moment a start sets STARTING until it is over: what a second start()
	 * or startInBackground() waits on instead of beginning one of its own. Guarded by this object's monitor,
	 * as is startGeneration, which tells a start that a stop() and a new start came in during its wait, so
	 * that it leaves the new start's state alone.
	 */
	private CompletableFuture<Void> startInProgress;
	private long startGeneration;
	/**
	 * Whether the slices' {@code start...} methods have run. They run at the first start only: nothing undoes
	 * what they wire (routes, schedulers, subscriptions), so it all outlives a stop, and running them again
	 * would register it twice. Guarded by this object's monitor.
	 */
	private boolean slicesWired;
	private final HealthReporter healthReporter;
	private final Thread shutdownHook;
	/** How this context writes Shreddable values, announced on {@code BoundedContextStarting}. */
	private final BoundedContextEvent.ShreddableValueSettings shreddableValues;
	/** The version of the application this context runs in, as the builder was given it; {@code null} when it was not. */
	private final String applicationVersion;

	private BoundedContextObserver observer;

	private AdapterRegistry adapterRegistry;
	/** Reports the calls of the monitored ports; its thread runs only for a context summarizing a port. */
	private PortReporter portReporter;
	private boolean summarizingPorts;

	/** The rulebook declared on the builder, announced on {@code BoundedContextStarting}. */
	private final List<BusinessRule> businessRules;
	private final BusinessCapabilities businessCapabilities;

	public BoundedContextImpl (
			String name,
			List<? extends Slice<? extends BoundedContext<?,?,?>>> deployedFeatureSlices,
			List<? extends Slice<? extends BoundedContext<?,?,?>>> undeployedFeatureSlices,
			boolean startCommands,
			boolean startQueries,
			boolean startAutomations,
			boolean startProjections,
			EventStore eventStore,
			EventStream<DOMAIN_EVENT_TYPE> domainEventStream,
			EventStream<INBOUND_EVENT_TYPE> inboundEventStream,
			EventStream<OUTBOUND_EVENT_TYPE> outboundEventStream,
			BoundedContextEventEmitter eventEmitter,
			DCBModule<DOMAIN_EVENT_TYPE> dcbModule,
			AggregateModule<DOMAIN_EVENT_TYPE> aggregateModule,
			ReadModelModule<DOMAIN_EVENT_TYPE> readmodelModule,
			ReadModelModule<INBOUND_EVENT_TYPE> inboundReadmodelModule,
			ReadModelModule<OUTBOUND_EVENT_TYPE> outboundReadmodelModule,
			AutomationModule<DOMAIN_EVENT_TYPE,INBOUND_EVENT_TYPE,OUTBOUND_EVENT_TYPE> automationModule,
			InboundModule<DOMAIN_EVENT_TYPE,INBOUND_EVENT_TYPE,OUTBOUND_EVENT_TYPE> inboundModule,
			OutboundModule<OUTBOUND_EVENT_TYPE> outboundModule,
			PublisherModule<DOMAIN_EVENT_TYPE,OUTBOUND_EVENT_TYPE> publisherModule,
			PolicyModule<DOMAIN_EVENT_TYPE> policyModule,
			LeaderElector leaderElector,
			ManagementModule managementModule,
			Instance instance,
			BoundedContextObserver observer,
			AdapterRegistry adapterRegistry,
			PortReporter portReporter,
			boolean summarizingPorts,
			List<BusinessRule> businessRules,
			BusinessCapabilities businessCapabilities,
			HealthReporter healthReporter,
			BoundedContextEvent.ShreddableValueSettings shreddableValues,
			String applicationVersion) {
		this.name = name;
		this.shreddableValues = shreddableValues;
		this.applicationVersion = applicationVersion;
		this.instance = instance;
		this.observer = observer;
		this.deployedFeatureSlices = deployedFeatureSlices;
		this.undeployedFeatureSlices = undeployedFeatureSlices;
		this.startCommands = startCommands;
		this.startQueries = startQueries;
		this.startAutomations = startAutomations;
		this.startProjections = startProjections;

		this.eventStore = eventStore;
		this.domainEventStream = domainEventStream;
		
		this.readmodelModule = readmodelModule;
		this.inboundReadmodelModule = inboundReadmodelModule;
		this.outboundReadmodelModule = outboundReadmodelModule;
		this.inboundModule = inboundModule;
		this.dcbDomainModule = dcbModule;
		this.automationModule = automationModule;

		this.aggregateModule = aggregateModule;

		this.outboundModule = outboundModule;
		this.publisherModule = publisherModule;
		this.policyModule = policyModule;
		this.leaderElector = leaderElector;
		this.managementModule = managementModule;

		this.adapterRegistry = adapterRegistry;
		this.portReporter = portReporter;
		this.summarizingPorts = summarizingPorts;
		this.businessRules = List.copyOf(businessRules);
		this.businessCapabilities = businessCapabilities;
		this.healthReporter = healthReporter;
		this.instance = instance;
		this.eventEmitter = eventEmitter;

		// single per-bounded-context JVM shutdown hook drives the orderly shutdown (Stopping -> stop
		// modules / drain threads -> Stopped); replaces the per-processor-thread-manager hooks. Kept in
		// a field so terminate() can deregister it, see there.
		this.shutdownHook = new Thread(this::terminate, "bc-shutdown/" + name);
		Runtime.getRuntime().addShutdownHook(shutdownHook);
	}
	
	void setSelfReference(BoundedContext<?,?,?> selfReference) {
		this.selfReference = selfReference;
	}

	@Override
	public String name ( ) {
		return name;
	}

	private Set<BoundedContextEvent.FeatureSlice> map ( List<? extends Slice<? extends BoundedContext<?,?,?>>> featureSlices ) {
		return featureSlices.stream().map(eventEmitter::describe).collect(Collectors.toSet());
	}

	/**
	 * The aspects of its feature slices this deployment runs. Together with the aspect each member was
	 * registered in, this is what tells a reader where a given component actually runs - the same slice
	 * can have its queries served here and its projections kept up to date elsewhere.
	 */
	private Set<Aspect> deployedAspects ( ) {
		Set<Aspect> aspects = EnumSet.noneOf(Aspect.class);
		if ( startCommands ) aspects.add(Aspect.COMMAND);
		if ( startQueries ) aspects.add(Aspect.QUERY);
		if ( startAutomations ) aspects.add(Aspect.AUTOMATION);
		if ( startProjections ) aspects.add(Aspect.PROJECTION);
		return aspects;
	}

	@Override
	public void start ( ) {
		Starting starting = beginStart();
		if ( starting.alreadyStarting() != null ) {
			starting.alreadyStarting().join(); // a background start is under way: this caller waits for it
			return;
		}
		if ( starting.generation() >= 0 ) {
			finishStart(starting);
		}
	}

	@Override
	public CompletableFuture<Void> startInBackground ( ) {
		Starting starting = beginStart();
		if ( starting.alreadyStarting() != null ) {
			return starting.alreadyStarting();
		}
		if ( starting.generation() < 0 ) {
			return CompletableFuture.completedFuture(null); // already running
		}
		Thread.ofVirtual().name("starting/" + name).start(() -> finishStart(starting));
		return starting.done();
	}

	/**
	 * A start under way: which one ({@code generation}, negative when this call began none), the moment it
	 * began, and the future it completes -- or the future of another start this call found in progress.
	 */
	private record Starting ( long generation, long startedAt, CompletableFuture<Void> done, CompletableFuture<Void> alreadyStarting ) { }

	/**
	 * Everything a start does but wait for the in-memory read models: the transition to STARTING, the
	 * announcement, every slice's wiring, one election round and every processor running. On return the
	 * processors are working and the context can be reached; it is not yet fit to serve an eventually
	 * consistent read.
	 */
	@SuppressWarnings({"unchecked", "rawtypes"})
	private Starting beginStart ( ) {
		long generation;
		boolean wireSlices;
		CompletableFuture<Void> done = new CompletableFuture<>();
		synchronized (this) {
			if (lifecycleState == BoundedContextState.TERMINATED) {
				// same rule as the eventstore's "start() on a closed storage throws": a terminated
				// context has closed its EventStore and its processor threads are gone for good, so
				// starting it would hand back a context that looks started and does nothing
				throw new IllegalStateException("bounded context '" + name + "' has been terminated; terminate() is terminal - build a new context instead");
			}
			if (lifecycleState == BoundedContextState.STARTING) {
				// a start is under way -- in the background, most likely: wait for that one rather than
				// re-emitting the starting events and re-running every slice's wiring
				LOGGER.debug("bounded context '{}' is already starting - waiting for that start", name);
				return new Starting(-1, 0, null, startInProgress);
			}
			if (lifecycleState == BoundedContextState.RUNNING) {
				// idempotent, matching terminate()'s tolerance: a second start would re-emit the
				// starting/started events, re-run every slice's wiring and block on the ephemeral
				// projection wait again, for a context that is already running
				LOGGER.warn("bounded context '{}' is already started - ignoring this start()", name);
				return new Starting(-1, 0, null, null);
			}
			lifecycleState = BoundedContextState.STARTING;
			generation = ++startGeneration;
			startInProgress = done;
			wireSlices = !slicesWired;
		}
		LOGGER.info("starting bounded context '{}' ...", name);
		long startedAt = Elapsed.start();
		try {
			eventEmitter.emit(new BoundedContextStarting(name, instance.logical(), instance.physical(), instance.process(),
					map(deployedFeatureSlices), map(undeployedFeatureSlices), deployedAspects(), businessRules, adapterRegistry.describe(), shreddableValues, applicationVersion, businessCapabilities.all()));
			if (summarizingPorts) {
				portReporter.start();
			}
			if (wireSlices) {
				for (var slice : deployedFeatureSlices) {
					Slice raw = (Slice) slice;
					BoundedContext<?,?,?> view = sliceView(raw);
					if (startCommands) raw.startCommand(view);
					if (startQueries) raw.startQuery(view);
					if (startAutomations) raw.startAutomation(view);
					if (startProjections) raw.startProjection(view);
				}
				// only once all of them ran: a start after a failed one must not skip what was never wired
				synchronized (this) {
					slicesWired = true;
				}
			}
			// one synchronous election round before any processor takes its first loop pass, so a single
			// instance -- or the preferred one on a quiet deployment -- leads from the start instead of a
			// heartbeat interval later. Renewals continue on the elector's own thread, never on any
			// processing path.
			this.leaderElector.start();
			this.inboundModule.start();
			this.outboundModule.start();
			this.publisherModule.start();
			this.policyModule.start();
			this.dcbDomainModule.start();
			this.automationModule.start();
			// the read models' processors run from here; finishStart waits for the ephemeral ones
			this.readmodelModule.startProcessors();
			this.inboundReadmodelModule.startProcessors();
			this.outboundReadmodelModule.startProcessors();
			if (managementModule != null) {
				// idempotent: subscribed once, at the stream's head, and kept across stop()/start() so an
				// instruction can start a stopped context again -- or stop one that is still starting
				managementModule.start();
			}
		} catch ( RuntimeException | Error e ) {
			// a slice's wiring threw: the start is over, and whoever waits for it hears why
			done.completeExceptionally(e);
			throw e;
		}
		return new Starting(generation, startedAt, done, null);
	}

	/**
	 * The rest of a start: waits for the ephemeral read models -- unless a stop() or terminate() ends the
	 * start first -- and then sets RUNNING and announces it. Runs on the caller's thread for start(), on a
	 * virtual thread of its own for startInBackground().
	 */
	private void finishStart ( Starting starting ) {
		try {
			this.readmodelModule.awaitEphemeralReadModelsProjected(() -> isStillStarting(starting.generation()));
			this.inboundReadmodelModule.awaitEphemeralReadModelsProjected(() -> isStillStarting(starting.generation()));
			this.outboundReadmodelModule.awaitEphemeralReadModelsProjected(() -> isStillStarting(starting.generation()));
			boolean reachedRunning;
			synchronized (this) {
				// unless a stop() or terminate() came in during the wait, which has the last word
				reachedRunning = lifecycleState == BoundedContextState.STARTING && startGeneration == starting.generation();
				if (reachedRunning) {
					lifecycleState = BoundedContextState.RUNNING;
				}
			}
			if (reachedRunning) {
				long startupDurationMicros = Elapsed.microsSince(starting.startedAt());
				eventEmitter.emit(new BoundedContextStarted(name, instance.logical(), instance.physical(), instance.process(), startupDurationMicros));
				LOGGER.info("started bounded context '{}' in {}.", name, Elapsed.describe(startupDurationMicros));
			} else {
				LOGGER.info("start of bounded context '{}' ended before it was running: it is {}", name, lifecycleState);
			}
			starting.done().complete(null);
		} catch ( RuntimeException | Error e ) {
			starting.done().completeExceptionally(e);
			throw e;
		}
	}

	private synchronized boolean isStillStarting ( long generation ) {
		return lifecycleState == BoundedContextState.STARTING && startGeneration == generation;
	}

	@Override
	public void stop ( ) {
		synchronized (this) {
			if (lifecycleState != BoundedContextState.STARTING && lifecycleState != BoundedContextState.RUNNING) {
				// never started, already stopped, or terminated (which stopped everything): nothing to do
				LOGGER.debug("bounded context '{}' is not started ({}) - ignoring this stop()", name, lifecycleState);
				return;
			}
			lifecycleState = BoundedContextState.STOPPED;
		}
		LOGGER.info("stopping bounded context '{}'...", name);
		// said as a stop that can be undone: the process lives on, still listening for the instruction to
		// start again, and a reader of the monitoring stream must not take it for a process going away
		eventEmitter.emit(new BoundedContextEvent.BoundedContextStopping(name, instance.logical(), instance.physical(), instance.process(), true));
		this.inboundModule.stop();
		this.outboundModule.stop();
		this.publisherModule.stop();
		this.policyModule.stop();
		this.dcbDomainModule.stop();
		this.automationModule.stop();
		this.readmodelModule.stop();
		this.inboundReadmodelModule.stop();
		this.outboundReadmodelModule.stop();
		// after the processors have stopped, so the leases are handed over once nothing here still
		// works on them -- a stopped instance holding leases would stall the whole deployment
		this.leaderElector.stop();
		// the windows counted so far, the unfinished ones included: a stopped context may not be started
		// again, and a window kept for a start that never comes is a window lost
		portReporter.flush();
		eventEmitter.emit(new BoundedContextEvent.BoundedContextStopped(name, instance.logical(), instance.physical(), instance.process(), true));
		LOGGER.info("stopped bounded context '{}'.", name);
	}
	
	@Override
	public synchronized void terminate ( ) {
		if (lifecycleState == BoundedContextState.TERMINATED) {
			return;
		}
		lifecycleState = BoundedContextState.TERMINATED;
		// Deregister the hook now that we are shutting down by hand: it holds a reference to this
		// context, so a JVM that builds contexts and terminates them -- a test suite, above all --
		// would keep every one of them, and everything it reaches, alive until it exits.
		try {
			Runtime.getRuntime().removeShutdownHook(shutdownHook);
		} catch (IllegalStateException weAreTheHook) {
			// terminate() was called *by* the hook, during shutdown: nothing left to deregister
		}
		LOGGER.info("terminating bounded context '{}'...", name);
		eventEmitter.emit(new BoundedContextEvent.BoundedContextStopping(name, instance.logical(), instance.physical(), instance.process()));
		this.inboundModule.terminate();
		this.outboundModule.terminate();
		this.publisherModule.terminate();
		this.policyModule.terminate();
		this.dcbDomainModule.terminate();
		this.automationModule.terminate();
		this.readmodelModule.terminate();
		this.inboundReadmodelModule.terminate();
		this.outboundReadmodelModule.terminate();
		// releases the held leases once the processor threads are drained, so a standby instance takes
		// over promptly instead of waiting out the lease ttl. Leases live on the storage, which stays
		// open: only the store below is ours to close.
		this.leaderElector.terminate();
		if (managementModule != null) {
			// the one thing that ends the instruction subscription: stop() deliberately does not
			managementModule.terminate();
		}
		// once the processors are drained, so no call is left to count, and before the context says it stopped
		portReporter.terminate();
		eventEmitter.emit(new BoundedContextEvent.BoundedContextStopped(name, instance.logical(), instance.physical(), instance.process()));
		// The store is ours: the builder created it over the storage it was handed, and nothing outside
		// this context holds it. Closing it releases the notification machinery it started -- left
		// running, its executors and their listener registration outlive the context that needed them.
		// The storage stays open: it is the caller's, it can back other stores, and it usually outlives
		// this context. Closing the store no longer takes it down with it, which is what makes this
		// safe to do here at all. Last of all, because every stream handed to the modules above throws
		// EventStorageClosedException from the moment the store closes.
		this.eventStore.close();
		LOGGER.info("terminated bounded context '{}'.", name);
	}
	/*
	 * PRIVACY
	 */

	/**
	 * Destroys every key protecting a person's personal data, whatever the category, delegating to the
	 * store this context built. Nothing in the event log is written; see {@link PrivacyCapability} for
	 * what that means for read models, which keep their copies until they are rebuilt.
	 */
	@Override
	public SubjectErasureReport erase ( String subjectType, String subjectId, ErasureReason reason ) {
		SubjectErasureReport report = eventStore.erase(subjectType, subjectId, reason);
		// Logged by the context as well as by the store: an erasure is irreversible, the events record
		// nothing about it, and "which bounded context was asked" is the part the store cannot say.
		LOGGER.info("bounded context '{}' erased data subject {}/{} across {}: {} key(s) shredded ({})",
				name, subjectType, subjectId, report.categoriesErased(), report.keysShredded(), reason);
		return report;
	}

	@Override
	public ErasureReport eraseCategory ( DataSubject subject, ErasureReason reason ) {
		ErasureReport report = eventStore.eraseCategory(subject, reason);
		LOGGER.info("bounded context '{}' erased data subject {}: {} key(s) shredded ({})",
				name, subject, report.keysShredded(), reason);
		return report;
	}

	/*
	 * READ MODEL CONSULTATION: a live projection, or the registered instance of an eventually consistent one
	 */

	// traced variant: a capability takes no tracing; the no-tracing overload binds one
	private <READ_MODEL extends ReadModel<? extends DOMAIN_EVENT_TYPE>> READ_MODEL read ( Class<READ_MODEL> readModelClass, Tracing tracing, Object... params ) {
		return readmodelModule.read(readModelClass, tracing.instance(instance), params);
	}

	@Override
	public <READ_MODEL extends ReadModel<? extends DOMAIN_EVENT_TYPE>> READ_MODEL read ( Class<READ_MODEL> readModelClass, Object... params ) {
		rejectATracingAmong(readModelClass, params);
		return readmodelModule.read(readModelClass, callerTracing(readModelClass), params);
	}

	/**
	 * A read takes no tracing, and a {@link Tracing} among its parameters is not one: it would be handed to the
	 * read model's constructor, where no read model expects it. Refused with the remedy, since the call
	 * compiles — {@code Object...} takes a {@code Tracing} as readily as an id.
	 */
	private static void rejectATracingAmong ( Class<?> readModelClass, Object[] params ) {
		if ( params != null && java.util.Arrays.stream(params).anyMatch(Tracing.class::isInstance) ) {
			throw new IllegalArgumentException(("a read of %s was handed a Tracing among its parameters; a read takes no tracing: "
				+ "bind it around the read with TracingScope.call(tracing, () -> read(%s.class, ...))").formatted(readModelClass.getSimpleName(), readModelClass.getSimpleName()));
		}
	}

	@Override
	public <READ_MODEL extends ReadModel<? extends DOMAIN_EVENT_TYPE>> READ_MODEL readUnbounded ( Class<READ_MODEL> readModelClass, Object... params ) {
		rejectATracingAmong(readModelClass, params);
		return readmodelModule.liveModelUnbounded(readModelClass, callerTracing(readModelClass), params);
	}

	// traced variant: a capability takes no tracing; the no-tracing overload binds one
	private <READ_MODEL extends ReadModel<? extends DOMAIN_EVENT_TYPE>> READ_MODEL readUnbounded ( Class<READ_MODEL> readModelClass, Tracing tracing, Object... params ) {
		return readmodelModule.liveModelUnbounded(readModelClass, tracing.instance(instance), params);
	}

	/*
	 * AUTOMATION ADMINISTRATION
	 */

	@Override
	public List<AutomationStatus> automations ( ) {
		return automationModule.automations();
	}

	@Override
	public boolean restartAutomation ( String automation ) {
		return automationModule.restartAutomation(automation);
	}

	@Override
	public boolean stopAutomation ( String automation ) {
		return automationModule.stopAutomation(automation);
	}

	/** Whether {@link #start()} has been called and neither {@link #stop()} nor {@link #terminate()} since. */
	public boolean isStarted ( ) {
		return lifecycleState == BoundedContextState.STARTING || lifecycleState == BoundedContextState.RUNNING;
	}

	/*
	 * HEALTH
	 */

	@Override
	public BoundedContextState state ( ) {
		return lifecycleState;
	}

	@Override
	public BoundedContextHealth health ( Duration timeout ) {
		return healthReporter.health(lifecycleState, timeout);
	}

	/*
	 * PROCESSOR ADMINISTRATION (read model projectors, translators, dispatchers)
	 */

	@Override
	public List<ProcessorStatus> processors ( ) {
		List<ProcessorStatus> result = new ArrayList<>();
		result.addAll(readmodelModule.processorStatuses());
		result.addAll(inboundReadmodelModule.processorStatuses());
		result.addAll(outboundReadmodelModule.processorStatuses());
		result.addAll(inboundModule.processorStatuses());
		result.addAll(outboundModule.processorStatuses());
		result.addAll(publisherModule.processorStatuses());
		result.addAll(policyModule.processorStatuses());
		return result;
	}

	@Override
	public boolean restartProcessor ( ProcessorKind kind, String name ) {
		return switch ( kind ) {
			case READ_MODEL -> readmodelModule.restartProcessor(name);
			case INBOUND_READ_MODEL -> inboundReadmodelModule.restartProcessor(name);
			case OUTBOUND_READ_MODEL -> outboundReadmodelModule.restartProcessor(name);
			case TRANSLATOR -> inboundModule.restartProcessor(name);
			case DISPATCHER -> outboundModule.restartProcessor(name);
			case PUBLISHER -> publisherModule.restartProcessor(name);
			case POLICY -> policyModule.restartProcessor(name);
		};
	}

	@Override
	public boolean stopProcessor ( ProcessorKind kind, String name ) {
		return switch ( kind ) {
			case READ_MODEL -> readmodelModule.stopProcessor(name);
			case INBOUND_READ_MODEL -> inboundReadmodelModule.stopProcessor(name);
			case OUTBOUND_READ_MODEL -> outboundReadmodelModule.stopProcessor(name);
			case TRANSLATOR -> inboundModule.stopProcessor(name);
			case DISPATCHER -> outboundModule.stopProcessor(name);
			case PUBLISHER -> publisherModule.stopProcessor(name);
			case POLICY -> policyModule.stopProcessor(name);
		};
	}

	@Override
	public boolean skipStalledEvent ( ProcessorKind kind, String name, EventId event ) {
		if ( kind != ProcessorKind.POLICY ) {
			throw new IllegalArgumentException("only a policy stalls on a domain event it can be moved past; a %s processor retries its batch until the cause clears".formatted(kind));
		}
		return policyModule.skipStalledEvent(name, event);
	}

	/*
	 * SYNC EVENT STORING
	 */

	@Override
	public Optional<EventReference> event(DOMAIN_EVENT_TYPE event) {
		return event(event, callerTracing());
	}

	// traced variant: a capability takes no tracing; the no-tracing overload binds one
	private Optional<EventReference> event(DOMAIN_EVENT_TYPE event, Tracing tracing ) {
		return event(event, Tags.none(), tracing.instance(instance));
	}

	@Override
	public Optional<EventReference> event ( EphemeralEvent<? extends DOMAIN_EVENT_TYPE> event ) {
		return event(event.data(), event.tags(), event.idempotencyKey(), callerTracing());
	}

	// traced variant: a capability takes no tracing; the no-tracing overload binds one
	private Optional<EventReference> event(DOMAIN_EVENT_TYPE event, Tags tags, Tracing tracing ) {
		return event(event, tags, null, tracing);
	}

	// traced variant: a capability takes no tracing; the no-tracing overload binds one
	private Optional<EventReference> event(DOMAIN_EVENT_TYPE event, Tags tags, String idempotencyKey, Tracing tracing ) {
		tracing = tracing.instance(instance);

		try ( Observation.Scope<Outcome.Provided> scope = observer.start(new Observation.ProvidedEvent(name, EventType.of(event.getClass()), tracing)) ) {
			try {
				// store event, no append criteria as we don't have any context for it. An idempotency key already
				// used on this stream makes storage ignore the append silently, which comes back as an empty result
				EphemeralEvent<DOMAIN_EVENT_TYPE> ephemeral = Event.of(event, tags);
				if ( idempotencyKey != null ) {
					ephemeral = ephemeral.withIdempotencyKey(idempotencyKey);
				}
				List<? extends Event<? extends DOMAIN_EVENT_TYPE>> result = domainEventStream.append(AppendCriteria.none(), Collections.singletonList(tracing.storeOn(ephemeral)));
				Optional<EventReference> reference = result.stream().findFirst().map(Event::reference);
				scope.completed(new Outcome.Provided(reference));
				return reference;
			} catch ( RuntimeException e ) {
				scope.failed(e);
				throw e;
			}
		}
	}

	/*
	 * INBOUND INTEGRATION, and the read models over the inbound and outbound streams
	 */

	@Override
	public InboundCapabilities<INBOUND_EVENT_TYPE> inbound ( ) {
		return inboundCapabilities;
	}

	@Override
	public OutboundCapabilities<OUTBOUND_EVENT_TYPE> outbound ( ) {
		return outboundCapabilities;
	}

	/**
	 * {@code inbound()}: this context's own methods for the inbound stream, so a call through it picks up the
	 * caller's {@code TracingScope} and reports to the observer exactly as a call on the context did.
	 */
	private class InboundCapabilitiesImpl implements InboundCapabilities<INBOUND_EVENT_TYPE> {

		@Override
		public void incoming ( INBOUND_EVENT_TYPE event ) {
			BoundedContextImpl.this.incoming(event);
		}

		@Override
		public void incoming ( INBOUND_EVENT_TYPE event, String idempotencyKey ) {
			BoundedContextImpl.this.incoming(event, idempotencyKey);
		}

		@Override
		public List<EventReference> translate ( INBOUND_EVENT_TYPE event ) {
			return BoundedContextImpl.this.translate(event);
		}

		@Override
		public <READ_MODEL extends ReadModel<? extends INBOUND_EVENT_TYPE>> READ_MODEL read ( Class<READ_MODEL> readModelClass, Object... params ) {
			rejectATracingAmong(readModelClass, params);
			return inboundReadmodelModule.read(readModelClass, callerTracing(readModelClass), params);
		}

		@Override
		public String toString ( ) {
			return "inbound of bounded context '%s'".formatted(name);
		}
	}

	/** {@code outbound()}: the read models over the outbound stream. */
	private class OutboundCapabilitiesImpl implements OutboundCapabilities<OUTBOUND_EVENT_TYPE> {

		@Override
		public <READ_MODEL extends ReadModel<? extends OUTBOUND_EVENT_TYPE>> READ_MODEL read ( Class<READ_MODEL> readModelClass, Object... params ) {
			rejectATracingAmong(readModelClass, params);
			return outboundReadmodelModule.read(readModelClass, callerTracing(readModelClass), params);
		}

		@Override
		public String toString ( ) {
			return "outbound of bounded context '%s'".formatted(name);
		}
	}

	private void incoming(INBOUND_EVENT_TYPE event) {
		this.incoming ( event, callerTracing() );
	}

	private void incoming(INBOUND_EVENT_TYPE event, Tracing tracing ) {
		this.incoming ( event, null, tracing.instance(instance) );
	}

	private void incoming(INBOUND_EVENT_TYPE event, String idempotencyKey ) {
		this.incoming ( event, idempotencyKey, callerTracing() );
	}

	private void incoming(INBOUND_EVENT_TYPE event, String idempotencyKey, Tracing tracing ) {
		tracing = tracing.instance(instance);

		try ( Observation.Scope<Outcome.Done> scope = observer.start(new Observation.IncomingEvent(name, EventType.of(event.getClass()), tracing)) ) {
			try {
				inboundModule.incoming ( event, idempotencyKey, tracing );
				scope.completed(Outcome.Done.INSTANCE);
			} catch ( RuntimeException e ) {
				scope.failed(e);
				throw e;
			}
		}
	}

	private List<EventReference> translate(INBOUND_EVENT_TYPE event) {
		return this.translate ( event, callerTracing() );
	}

	private List<EventReference> translate(INBOUND_EVENT_TYPE event, Tracing tracing) {
		tracing = tracing.instance(instance);

		try ( Observation.Scope<Outcome.Translated> scope = observer.start(new Observation.Translation(name, EventType.of(event.getClass()), tracing)) ) {
			try {
				List<EventReference> raised = inboundModule.translate ( event, tracing );
				scope.completed(new Outcome.Translated(raised));
				return raised;
			} catch ( RuntimeException e ) {
				scope.failed(e);
				throw e;
			}
		}
	}

	/*
	 * COMMAND EVALUATION
	 */

	@Override
	public Evaluation evaluate ( Command<DOMAIN_EVENT_TYPE> command ) {
		return evaluate(command, callerTracing(command.getClass()));
	}

	// traced variant: a capability takes no tracing; the no-tracing overload binds one
	private Evaluation evaluate ( Command<DOMAIN_EVENT_TYPE> command, Tracing tracing ) {
		return dcbDomainModule.evaluate(command, tracing.instance(instance));
	}

	@Override
	public Evaluation evaluate ( CommandWithResult<DOMAIN_EVENT_TYPE, ?> command ) {
		return evaluate(command, callerTracing(command.getClass()));
	}

	// traced variant: a capability takes no tracing; the no-tracing overload binds one
	private Evaluation evaluate ( CommandWithResult<DOMAIN_EVENT_TYPE, ?> command, Tracing tracing ) {
		return dcbDomainModule.evaluate(command, tracing.instance(instance));
	}

	/**
	 * The tracing of a call made without one: the one bound to this thread by the edge serving it (see
	 * {@link TracingScope}), or a fresh one. The overloads handed a tracing set this context's instance on it,
	 * so the bound tracing needs no instance of its own.
	 */
	private Tracing callerTracing ( ) {
		return TracingScope.current().orElseGet(() -> Tracing.init(instance));
	}

	/**
	 * The caller's tracing for an operation of the given command or read model, marked as followed when the observer
	 * asks for that. A flow followed already is not asked about again.
	 */
	private Tracing callerTracing ( Class<?> component ) {
		Tracing tracing = callerTracing();
		return !tracing.sampled() && observer.follows(tracing, name, component) ? tracing.sampled(true) : tracing;
	}

	/*
	 * COMMAND EXECUTION
	 */

	@Override
	public Optional<EventReference> execute ( Command<DOMAIN_EVENT_TYPE> command, Execution execution ) {
		return RetryOnConflict.run(execution.retryPolicy(), ( ) -> execute(command, execution.idempotencyKey(), callerTracing(command.getClass())));
	}

	private Optional<EventReference> execute ( Command<DOMAIN_EVENT_TYPE> command, String idempotencyKey, Tracing tracing ) {
		return idempotencyKey == null
				? dcbDomainModule.execute(command, tracing.instance(instance))
				: dcbDomainModule.execute(command, idempotencyKey, tracing.instance(instance));
	}

	@Override
	public <RESPONSE_TYPE> CommandExecutionResult<RESPONSE_TYPE> execute ( CommandWithResult<DOMAIN_EVENT_TYPE, RESPONSE_TYPE> command, Execution execution ) {
		return RetryOnConflict.run(execution.retryPolicy(), ( ) -> execute(command, execution.idempotencyKey(), callerTracing(command.getClass())));
	}

	private <RESPONSE_TYPE> CommandExecutionResult<RESPONSE_TYPE> execute ( CommandWithResult<DOMAIN_EVENT_TYPE, RESPONSE_TYPE> command, String idempotencyKey, Tracing tracing ) {
		return idempotencyKey == null
				? dcbDomainModule.execute(command, tracing.instance(instance))
				: dcbDomainModule.execute(command, idempotencyKey, tracing.instance(instance));
	}

	/*
	 * AGGREGATE SUPPORT
	 */
	@Override
	public <T extends Aggregate<DOMAIN_EVENT_TYPE>> T aggregate(Class<T> aggregateClass, Tags identity) {
		return aggregate(aggregateClass, identity, callerTracing());
	}

	// traced variant: a capability takes no tracing; the no-tracing overload binds one
	private <T extends Aggregate<DOMAIN_EVENT_TYPE>> T aggregate(Class<T> aggregateClass, Tags identity, Tracing tracing) {
		return aggregateModule.aggregate(aggregateClass, identity, tracing.instance(instance));
	}
	
	
	
	@SuppressWarnings("unchecked")
	@Override
	public <T> List<T> getDeployedFeatureSlices() {
		return (List<T>)deployedFeatureSlices;
	}

	@SuppressWarnings("unchecked")
	@Override
	public <T> List<T> getUndeployedFeatureSlices() {
		return (List<T>)undeployedFeatureSlices;
	}

	@Override
	public List<BusinessCapability> businessCapabilities ( ) {
		return businessCapabilities.all();
	}

	@Override
	public Optional<BusinessCapability> businessCapabilityOf ( Class<?> component ) {
		return businessCapabilities.of(component);
	}

	@Override
	public <T> T port(Class<T> portType) {
		return port(portType, AdapterRegistry.DEFAULT_QUALIFICATION);
	}

	@Override
	public <T> T port(Class<T> portType, String qualification) {
		return adapterRegistry.lookup(portType, qualification);
	}

	/**
	 * The context as a slice's {@code start...} methods are handed it: the context itself in every respect
	 * but {@code port(...)}, which hands out the ports attributed to that slice. A slice keeps this reference
	 * in the endpoints it wires, which call through its ports on request threads where no component of the
	 * framework is running — so whether an endpoint takes a port when the slice starts or looks it up per
	 * request, its calls are reported as the slice's rather than as unattributed. A context built on a
	 * class rather than an interface cannot be wrapped, and its slices are handed the context itself.
	 */
	private BoundedContext<?,?,?> sliceView(Slice<?> slice) {
		if (!Proxy.isProxyClass(selfReference.getClass())) {
			return selfReference;
		}
		synchronized (sliceViews) {
			return sliceViews.computeIfAbsent(slice, s -> (BoundedContext<?,?,?>) Proxy.newProxyInstance(
					selfReference.getClass().getClassLoader(), selfReference.getClass().getInterfaces(),
					(proxy, method, args) -> {
						if (method.getName().equals("port") && args != null && args.length >= 1 && args[0] instanceof Class<?> portType) {
							String qualification = args.length == 2 ? (String) args[1] : AdapterRegistry.DEFAULT_QUALIFICATION;
							if (qualification == null) {
								throw new IllegalArgumentException("qualification must not be null");
							}
							return adapterRegistry.lookupForSlice(portType, qualification, s);
						}
						if (method.getDeclaringClass() == Object.class) {
							return switch (method.getName()) {
								case "equals" -> proxy == args[0];
								case "hashCode" -> System.identityHashCode(proxy);
								default -> "%s (as handed to slice %s)".formatted(selfReference, s.name());
							};
						}
						try {
							return method.invoke(selfReference, args);
						} catch (InvocationTargetException e) {
							throw e.getCause();
						}
					}));
		}
	}

}
