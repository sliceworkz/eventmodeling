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
package org.sliceworkz.eventmodeling.module.readmodels;

import org.sliceworkz.eventmodeling.module.timing.Elapsed;
import org.sliceworkz.eventmodeling.module.ports.PortCallerScope;
import org.sliceworkz.eventmodeling.ports.PortCaller;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sliceworkz.eventmodeling.boundedcontext.LifecycleCapability;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent;
import org.sliceworkz.eventmodeling.boundedcontext.ProcessorStatus;
import org.sliceworkz.eventmodeling.module.eventdispatching.ProjectorProcessorAdmin;
import org.sliceworkz.eventmodeling.events.Instance;
import org.sliceworkz.eventmodeling.events.Tracing;
import org.sliceworkz.eventmodeling.events.TracingScope;
import org.sliceworkz.eventmodeling.module.boundedcontext.BoundedContextEventEmitter;
import org.sliceworkz.eventmodeling.module.eventdispatching.ProjectorProcessor;
import org.sliceworkz.eventmodeling.module.snapshots.ObservedSnapshots;
import org.sliceworkz.eventmodeling.module.threading.ProcessorMode;
import org.sliceworkz.eventmodeling.module.threading.ProcessorIdentification;
import org.sliceworkz.eventmodeling.module.threading.ProcessorIdentification.Storage;
import org.sliceworkz.eventmodeling.module.threading.ProcessorNames;
import org.sliceworkz.eventmodeling.module.threading.ProcessorThreadManager;
import org.sliceworkz.eventmodeling.observability.BoundedContextObserver;
import org.sliceworkz.eventmodeling.observability.Observation;
import org.sliceworkz.eventmodeling.observability.Outcome;
import org.sliceworkz.eventmodeling.readmodels.CachingReadModel;
import org.sliceworkz.eventmodeling.readmodels.ReadModelStorage;
import org.sliceworkz.eventmodeling.readmodels.PublishingReadModel;
import org.sliceworkz.eventmodeling.readmodels.ReadModel;
import org.sliceworkz.eventmodeling.readmodels.SeededReadModel;
import org.sliceworkz.eventmodeling.readmodels.SelfBookmarkingProjection;
import org.sliceworkz.eventmodeling.snapshots.SnapshotCapable;
import org.sliceworkz.eventmodeling.snapshots.SnapshotStorage;
import org.sliceworkz.eventstore.events.EventReference;
import org.sliceworkz.eventstore.projection.Projector;
import org.sliceworkz.eventstore.projection.Projector.ProjectorMetrics;
import org.sliceworkz.eventstore.projection.ProjectorException;
import org.sliceworkz.eventstore.stream.EventSource;
import org.sliceworkz.eventstore.stream.EventStream;

public class ReadModelModule<DOMAIN_EVENT_TYPE> implements LifecycleCapability {

	private static Logger LOGGER = LoggerFactory.getLogger(ReadModelModule.class);

	static final String EPHEMERAL_PROJECTION_TIMEOUT_PROPERTY = "sliceworkz.eventmodeling.readmodel.ephemeral.projection.timeout.ms";
	static final long DEFAULT_EPHEMERAL_PROJECTION_TIMEOUT_MS = 300000; // 5 minutes
	private static final long EPHEMERAL_PROJECTION_TIMEOUT_MS = Long.getLong(EPHEMERAL_PROJECTION_TIMEOUT_PROPERTY, DEFAULT_EPHEMERAL_PROJECTION_TIMEOUT_MS);
	private static final long PROGRESS_LOG_INTERVAL_MS = 10000;
	private static final long WAIT_SLICE_MS = 200;

	private Collection<ProjectorProcessor<DOMAIN_EVENT_TYPE>> projectorProcessors;
	private ProcessorThreadManager<DOMAIN_EVENT_TYPE> processorThreadManager;

	private EventSource<DOMAIN_EVENT_TYPE> domainEventStream;
	private EventSource<String> allInStorageEventStream;
	private Map<Class<? extends ReadModel<DOMAIN_EVENT_TYPE>>, LiveModelInfo<DOMAIN_EVENT_TYPE>> liveModels = new HashMap<>();
	private Collection<ReadModel<DOMAIN_EVENT_TYPE>> eventuallyConsistentReadModels = new ArrayList<>();
	private String boundedContext;
	/** The stream this module's read models are projected from; one module per stream. */
	private final ProjectedStream stream;
	private Instance instance;

	private BoundedContextObserver observer;
	private BoundedContextEventEmitter eventEmitter;
	private ProjectorProcessorAdmin admin;
	private CachedReadModelReporter cacheReporter;

	public record LiveModelInfo<DOMAIN_EVENT_TYPE> (
			Class<? extends ReadModel<DOMAIN_EVENT_TYPE>> readModelClass,
			SnapshotStorage<Object> snapshotStorage,
			boolean readSnapshots,
			boolean writeSnapshots,
			int snapshotEventCountThreshold,
			ObservedSnapshots snapshots
		) {

		public SnapshotStorage<Object> snapshotStorageForWrite ( ) {
			return writeSnapshots ? snapshotStorage : null;
		}

	}

	/**
	 * @param stream which of the context's streams this module projects its read models from: the builder
	 *               makes one module per stream, each over that stream, with its own processor type and kind
	 * @param allInStorageEventStream the raw view of the whole storage {@code readUnbounded} projects from;
	 *               {@code null} for a module over the inbound or outbound stream, which has no unbounded read
	 */
	public <LMSI extends LiveModelSpecificationAccessor> ReadModelModule (
			String boundedContext,
			ProjectedStream stream,
			EventStream<DOMAIN_EVENT_TYPE> domainEventStream,
			EventSource<String> allInStorageEventStream,
			List<LMSI> liveModelSpecs,
			Collection<ReadModel<DOMAIN_EVENT_TYPE>> eventuallyConsistentReadModels,
			Instance instance,
			BoundedContextObserver observer,
			BoundedContextEventEmitter eventEmitter
		) {

		this.domainEventStream = domainEventStream;
		this.allInStorageEventStream = allInStorageEventStream;
		this.boundedContext = boundedContext;
		this.stream = stream;
		this.instance = instance;
		this.eventEmitter = eventEmitter;

		for ( LMSI spec : liveModelSpecs ) {
			@SuppressWarnings("unchecked")
			Class<? extends ReadModel<DOMAIN_EVENT_TYPE>> readModelClass = (Class<? extends ReadModel<DOMAIN_EVENT_TYPE>>) (Class<?>) spec.readModelClass();
			// One slice may register the same live read model from two aspects -- configureQuery for the
			// endpoint that reads it, configureAutomation for the publisher that reads it -- and an instance
			// deploying both runs both registrations. A live model is projected per read and holds nothing
			// between reads, so two registrations that agree are one; two that disagree on how it is
			// snapshotted would have to pick one, and are refused instead.
			LiveModelInfo<DOMAIN_EVENT_TYPE> registered = this.liveModels.get(readModelClass);
			if ( registered != null ) {
				if ( registered.snapshotStorage() == spec.snapshotStorage()
						&& registered.readSnapshots() == spec.readSnapshots()
						&& registered.writeSnapshots() == spec.writeSnapshots()
						&& registered.snapshotEventCountThreshold() == spec.snapshotEventCountThreshold() ) {
					continue;
				}
				LOGGER.error("live readmodel '%s' registered twice, with different snapshot settings".formatted(readModelClass));
				throw new IllegalArgumentException("duplicate live readmodel %s, registered twice with different snapshot settings".formatted(readModelClass));
			}

			ObservedSnapshots snapshots = new ObservedSnapshots(observer, boundedContext, Observation.SnapshotOwner.LIVE_MODEL, readModelClass.getSimpleName());

			this.liveModels.put(readModelClass, new LiveModelInfo<>(
					readModelClass,
					spec.snapshotStorage(),
					spec.readSnapshots(),
					spec.writeSnapshots(),
					spec.snapshotEventCountThreshold(),
					snapshots));
		}

		// the name keys this read model's bookmark, and readmodelName() defaults to the simple class name
		// — see ProcessorNames for what a duplicate or an unstable one costs. Live models key no bookmark
		// of their own, but they share the name space a read is addressed by, so they are reserved.
		ProcessorNames names = ProcessorNames.of(stream.processorType());
		for ( Class<? extends ReadModel<DOMAIN_EVENT_TYPE>> liveClass : this.liveModels.keySet() ) {
			names.reserve(liveClass.getSimpleName());
		}

		for ( ReadModel<DOMAIN_EVENT_TYPE> eventuallyConsistentReadModel : eventuallyConsistentReadModels ) {
			names.claim(eventuallyConsistentReadModel, eventuallyConsistentReadModel.readmodelName());
			this.eventuallyConsistentReadModels.add(eventuallyConsistentReadModel);
		}

		this.observer = observer;
		this.admin = new ProjectorProcessorAdmin(stream.processorKind(), boundedContext);

		this.projectorProcessors = createProjectorProcessors(this.eventuallyConsistentReadModels);
		this.cacheReporter = new CachedReadModelReporter(
				this.eventuallyConsistentReadModels.stream()
						.filter(rm -> rm instanceof CachingReadModel<?, ?, ?>)
						.<CachingReadModel<?, ?, ?>>map(rm -> (CachingReadModel<?, ?, ?>) rm)
						.toList(),
				boundedContext, stream.reported(), eventEmitter, eventEmitter::sliceFor, java.time.Clock.systemUTC());
		this.processorThreadManager = new ProcessorThreadManager<DOMAIN_EVENT_TYPE>(stream.processorType(), this.projectorProcessors);

		LOGGER.info("live readmodels over the %s stream: %s".formatted(stream.purpose(), liveModels.keySet()));
	}

	/** The processors of this module that run on a single elected leader, for the leader elector. */
	public Collection<ProjectorProcessor<DOMAIN_EVENT_TYPE>> leaderOnlyProcessors ( ) {
		return projectorProcessors.stream().filter(p -> p.configuredMode() == ProcessorMode.RUNNING_ON_SINGLE_LEADER).toList();
	}

	Collection<ProjectorProcessor<DOMAIN_EVENT_TYPE>> createProjectorProcessors ( Collection<ReadModel<DOMAIN_EVENT_TYPE>> readModels ) {
		Collection<ProjectorProcessor<DOMAIN_EVENT_TYPE>> result = new ArrayList<>();

		readModels.forEach(rm -> {
			// a caching read model loads a key from the stream it is projected from, and asks that stream
			// for its head when the projector below is built -- so it is attached first
			if ( rm instanceof CachingReadModel<DOMAIN_EVENT_TYPE, ?, ?> caching ) {
				caching.attach(domainEventStream, observer, boundedContext);
				if ( caching.policy().reportsEachRead() ) {
					reportEachRead(caching);
				}
			}
			ReadModelStorage readModelStorage = rm.storage();
			Storage storage = Storage.of(readModelStorage);
			ProjectorProcessor<DOMAIN_EVENT_TYPE> processor = new ProjectorProcessor<>(
				ProcessorIdentification.ProcessorIdentificationBuilder.newBuilder(instance)
					.context(boundedContext).type(stream.processorType()).name(rm.readmodelName())
					.storage(readModelStorage)
					.build(),
				(EventStream<DOMAIN_EVENT_TYPE>) domainEventStream,
				new ReadModelAdapter<>(rm, boundedContext, observer),
				processorModeFor(readModelStorage),
				instance,
				ecProjectorListener(rm, storage),
				ownBookmarkOf(rm));
			result.add(processor);
			admin.register(processor, rm.getClass().getSimpleName());
		});

		return result;
	}

	/** The admin view over this module's processors, for {@code ProcessorAdminCapability}. */
	public List<ProcessorStatus> processorStatuses ( ) {
		return admin.statuses();
	}

	/** see {@link ProjectorProcessorAdmin#lagTargets()} */
	public List<ProjectorProcessorAdmin.LagTarget> lagTargets ( ) {
		return admin.lagTargets();
	}

	/** Restarts a stopped read model projector — see {@code ProcessorAdminCapability.restartProcessor}. */
	public boolean restartProcessor ( String name ) {
		return admin.restart(name);
	}

	/** Stops a running read model projector — see {@code ProcessorAdminCapability.stopProcessor}. */
	public boolean stopProcessor ( String name ) {
		return admin.stop(name);
	}

	/**
	 * A read model that records its position alongside the state it projects, or {@code null}.
	 * <p>
	 * Resolved from the read model itself rather than from the {@link ReadModelAdapter} wrapping it:
	 * the adapter is a metrics decorator around every read model alike and cannot answer for one of
	 * them without answering for all.
	 */
	private static SelfBookmarkingProjection ownBookmarkOf ( ReadModel<?> readModel ) {
		return readModel instanceof SelfBookmarkingProjection selfBookmarking ? selfBookmarking : null;
	}

	/**
	 * Only shared state is written once, so only a shared read model is projected by a single elected
	 * leader. Ephemeral and local state lives per instance and has to be projected by each of them —
	 * projecting those on the leader alone would leave every other instance answering reads from a
	 * model nobody ever filled.
	 */
	static ProcessorMode processorModeFor ( ReadModelStorage storage ) {
		return storage.projectedOnEveryInstance() ? ProcessorMode.RUNNING_ON_ALL_INSTANCES : ProcessorMode.RUNNING_ON_SINGLE_LEADER;
	}

	/**
	 * Turns what a projector reports about itself into the read model's own bounded-context events:
	 * {@code ReadModelProjectorStarted} when it starts, {@code EventuallyConsistentReadModelUpdated}
	 * after each catch-up that handled at least one event, and {@code ReadModelProjectorStopped} when
	 * a projection failure has retired it.
	 * <p>
	 * The three are what make a read model's state answerable from the stream alone, which the update
	 * event cannot do by itself: it is raised only by a catch-up that handled something, so a caught-up
	 * read model and one whose projector died look identical for as long as nobody appends. The start
	 * says the projector is there, the stop says it no longer is, and the updates in between say it is
	 * getting somewhere.
	 * <p>
	 * The metrics come from the projector run, so {@code queriesDone}/{@code eventsStreamed} are
	 * accurate — including the full rebuild of an ephemeral read model on processor start (which spans
	 * several query batches).
	 */
	private ProjectorProcessor.ProjectorListener ecProjectorListener ( ReadModel<DOMAIN_EVENT_TYPE> rm, Storage storage ) {
		// the projector runs on its own (system) thread, not on behalf of any user operation, so the
		// events are emitted with kernel tracing (actor "system", no channel)
		return new ProjectorProcessor.ProjectorListener() {

			@Override
			public void onStarted ( ) {
				if ( rm instanceof CachingReadModel<?, ?, ?> caching ) {
					caching.projectionStarted();
				}
				if ( eventEmitter.enabled() ) {
					eventEmitter.emit(new BoundedContextEvent.ReadModelProjectorStarted(
							boundedContext, rm.readmodelName(), storage.label(), eventEmitter.sliceFor(rm.getClass()), stream.reported(),
							cacheSettings(rm)));
				}
			}

			@Override
			public void onRun ( ProjectorMetrics metrics, long durationMicros ) {
				if ( rm instanceof CachingReadModel<?, ?, ?> caching ) {
					caching.projectionRunning();
				}
				if ( eventEmitter.enabled() && metrics.eventsHandled() > 0 ) {
					BoundedContextEvent.Metrics m = new BoundedContextEvent.Metrics(durationMicros, metrics.queriesDone(), metrics.eventsStreamed(), metrics.eventsHandled(), metrics.lastEventReference());
					eventEmitter.emit(new BoundedContextEvent.EventuallyConsistentReadModelUpdated(
							boundedContext, rm.readmodelName(), storage.label(), m, eventEmitter.sliceFor(rm.getClass()), stream.reported()));
				}
			}

			@Override
			public void onFailed ( ProjectorException failure, int consecutiveFailedRuns ) {
				if ( rm instanceof CachingReadModel<?, ?, ?> caching ) {
					caching.projectionFailing();
				}
				if ( eventEmitter.enabled() ) {
					eventEmitter.emit(new BoundedContextEvent.ReadModelProjectorFailed(
							boundedContext, rm.readmodelName(), storage.label(),
							// the cause, not the ProjectorException wrapping it, as on onStopped
							BoundedContextEvent.Failure.of(failure == null ? null : failure.getCause()),
							failure == null ? null : failure.getEventReference(),
							consecutiveFailedRuns,
							eventEmitter.sliceFor(rm.getClass()),
							stream.reported()));
				}
			}

			@Override
			public void onStopped ( ProjectorException failure ) {
				haltCaching(rm);
				if ( eventEmitter.enabled() ) {
					eventEmitter.emit(new BoundedContextEvent.ReadModelProjectorStopped(
							boundedContext, rm.readmodelName(), storage.label(),
							// the cause, not the ProjectorException wrapping it: the wrapper is the
							// framework's own plumbing and reporting it would put the same type on every
							// stopped read model there has ever been
							BoundedContextEvent.Failure.of(failure == null ? null : failure.getCause()),
							failure == null ? null : failure.getEventReference(),
							eventEmitter.sliceFor(rm.getClass()),
							BoundedContextEvent.ProcessorStopReason.FAILURE,
							stream.reported()));
				}
			}

			@Override
			public void onStoppedByOperator ( ) {
				haltCaching(rm);
				if ( eventEmitter.enabled() ) {
					eventEmitter.emit(new BoundedContextEvent.ReadModelProjectorStopped(
							boundedContext, rm.readmodelName(), storage.label(), null, null, eventEmitter.sliceFor(rm.getClass()),
							BoundedContextEvent.ProcessorStopReason.OPERATOR,
							stream.reported()));
				}
			}
		};
	}

	/** What a {@link CachingReadModel} is sized at, for its start event; {@code null} for any other read model. */
	private static BoundedContextEvent.CacheSettings cacheSettings ( ReadModel<?> readModel ) {
		if ( !(readModel instanceof CachingReadModel<?, ?, ?> caching) ) {
			return null;
		}
		var policy = caching.policy();
		return new BoundedContextEvent.CacheSettings(policy.maxEntries(),
				policy.expireAfterAccess() == null ? null : policy.expireAfterAccess().toMillis(),
				policy.reportEvery().toMillis(), policy.reportsEachRead());
	}

	/**
	 * Reports every read of a caching read model whose policy asks for it, as a {@code CachedReadModelRead}
	 * emitted on the reader's thread under the tracing it bound, so the read sits in its request's flow.
	 */
	private void reportEachRead ( CachingReadModel<?, ?, ?> caching ) {
		String readModel = caching.readmodelName();
		BoundedContextEvent.FeatureSlice slice = eventEmitter.sliceFor(caching.getClass());
		String reportedStream = stream.reported();
		caching.reportReadsTo(( key, answer, eventsCaughtUp, durationMicros ) -> {
			BoundedContextEvent.CachedReadModelRead read = switch ( answer ) {
				case Outcome.CacheHit hit -> new BoundedContextEvent.CachedReadModelRead(boundedContext, readModel, key, "HIT", durationMicros,
						0, 0, eventsCaughtUp, true, hit.upTo().orElse(null), slice, reportedStream);
				case Outcome.CacheLoaded loaded -> new BoundedContextEvent.CachedReadModelRead(boundedContext, readModel, key, "LOADED", durationMicros,
						loaded.eventsStreamed(), loaded.eventsHandled(), loaded.caughtUp() + eventsCaughtUp, loaded.held(), loaded.upTo().orElse(null),
						slice, reportedStream);
				case Outcome.CacheLoadShared shared -> new BoundedContextEvent.CachedReadModelRead(boundedContext, readModel, key, "SHARED_LOAD",
						durationMicros, 0, 0, eventsCaughtUp, !caching.statistics().halted(), shared.upTo().orElse(null), slice, reportedStream);
			};
			eventEmitter.emit(read, TracingScope.current().orElse(null));
		});
	}

	/**
	 * A stopped projector keeps no entry of a {@link CachingReadModel} current, so the read model lets
	 * them go and loads every read until the projector is started again: degraded into a live model,
	 * never into a stale one.
	 */
	private static void haltCaching ( ReadModel<?> readModel ) {
		if ( readModel instanceof CachingReadModel<?, ?, ?> caching ) {
			caching.projectionStopped();
		}
	}

	/**
	 * Answers a read of the bounded context: the registered instance of an eventually consistent read
	 * model when {@code readModelClass} is registered that way and no parameters are passed, and a live
	 * projection otherwise.
	 * <p>
	 * An eventually consistent read model is one instance for the life of the context, kept current by its
	 * projector, so reading it is handing that instance out: nothing is projected, and
	 * a caller may keep the reference. Which instance is meant is decided by the exact class, the way a live
	 * registration is keyed. Parameters select a live model's constructor and mean nothing to an instance
	 * that already exists, so a read passing them is a live read, as it always was.
	 * <p>
	 * Three reads are refused rather than answered with a guess, each naming what it could not decide: a
	 * class registered eventually consistent under several {@code readmodelName()}s, read by its class
	 * alone; a class registered only eventually consistent, read with parameters; and a class registered
	 * both live and eventually consistent, read without parameters — one answer would be a projection made
	 * for the read and the other the instance its projector keeps, each with its own freshness. Registering
	 * one class both ways stays allowed: a read with parameters projects it live.
	 */
	public <READ_MODEL extends ReadModel<? extends DOMAIN_EVENT_TYPE>> READ_MODEL read ( Class<READ_MODEL> readModelClass, Tracing tracing, Object... constructorParams ) {
		List<ReadModel<DOMAIN_EVENT_TYPE>> registered = eventuallyConsistentReadModels.stream()
				.filter(rm -> rm.getClass() == readModelClass)
				.toList();
		if ( registered.isEmpty() ) {
			return liveModel(readModelClass, tracing, constructorParams);
		}
		boolean withParameters = constructorParams != null && constructorParams.length > 0;
		boolean alsoLive = liveModels.containsKey(readModelClass);
		if ( withParameters ) {
			if ( alsoLive ) {
				return liveModel(readModelClass, tracing, constructorParams);
			}
			throw new IllegalArgumentException(("eventually consistent readmodel %s is one registered instance and is read without "
					+ "parameters, but was read with %d").formatted(readModelClass.getSimpleName(), constructorParams.length));
		}
		if ( alsoLive ) {
			throw new IllegalArgumentException(("readmodel %s is registered both live and eventually consistent, so a read without "
					+ "parameters could mean a projection made for the read or the registered instance: read it live with its "
					+ "parameters, or register it one way").formatted(readModelClass.getSimpleName()));
		}
		if ( registered.size() > 1 ) {
			throw new IllegalArgumentException(("eventually consistent readmodel %s is registered under several names (%s): "
					+ "a read by its class alone cannot say which one is meant")
					.formatted(readModelClass.getSimpleName(), registered.stream().map(ReadModel::readmodelName).collect(Collectors.joining(", "))));
		}
		ReadModel<DOMAIN_EVENT_TYPE> instance = registered.get(0);
		try ( Observation.Scope<Outcome.HandedOut> scope = observer.start(new Observation.RegisteredRead(boundedContext, instance.readmodelName(), readModelClass, instance.storage(), tracing)) ) {
			scope.completed(new Outcome.HandedOut(instance instanceof PublishingReadModel<?,?> publishing ? Optional.ofNullable(publishing.published().upTo()) : Optional.empty()));
		}
		return readModelClass.cast(instance);
	}

	/**
	 * Projects a live read model and answers it as the class it was asked for: {@code projectLiveModel}
	 * instantiates that very class, so the cast is a checked one through the class itself, not an
	 * unchecked one to whatever the caller assigns.
	 */
	public <READ_MODEL extends ReadModel<? extends DOMAIN_EVENT_TYPE>> READ_MODEL liveModel ( Class<READ_MODEL> readModelClass, Tracing tracing, Object... constructorParams ) {
		return liveModelUntil(readModelClass, null, tracing, constructorParams);
	}

	/**
	 * Projects a live read model up to and including {@code until}, and nothing after it: the read model as
	 * it was at that event. {@code null} reads everything there is, which is {@link #liveModel}.
	 * <p>
	 * A bounded read cannot start from a base that lies past its boundary, and it cannot tell whether a
	 * seed does without loading it — {@code seed()} loads the state and answers its position in one call —
	 * so a bounded read of a {@link SeededReadModel} is never seeded, and replays from the beginning. A
	 * snapshot is used only when it reflects no event after the boundary, which its reference says before
	 * anything is restored. Nor does a bounded read save a snapshot: what it holds is not the latest state.
	 */
	public <READ_MODEL extends ReadModel<? extends DOMAIN_EVENT_TYPE>> READ_MODEL liveModelUntil ( Class<READ_MODEL> readModelClass, EventReference until, Tracing tracing, Object... constructorParams ) {
		LiveModelInfo<DOMAIN_EVENT_TYPE> info = liveModels.get(readModelClass);
		if ( info != null ) {
			return readModelClass.cast(observedLiveModel(domainEventStream, readModelClass, false, until, info, tracing, constructorParams));

		} else {
			throw new IllegalArgumentException(unknownLiveReadModel(readModelClass));
		}
	}

	/**
	 * Names the class and the stream it was looked for on: a read model registered on another stream than the
	 * one it is read through is the likeliest way to get here, and the message says which one was asked.
	 */
	private String unknownLiveReadModel ( Class<?> readModelClass ) {
		return "unknown live readmodel over the %s stream: %s".formatted(stream.purpose(), readModelClass.getName());
	}

	public <READ_MODEL extends ReadModel<? extends DOMAIN_EVENT_TYPE>> READ_MODEL liveModelUnbounded ( Class<READ_MODEL> readModelClass, Tracing tracing, Object... constructorParams ) {
		LiveModelInfo<DOMAIN_EVENT_TYPE> info = liveModels.get(readModelClass);
		if ( info != null && allInStorageEventStream != null ) {
			return readModelClass.cast(observedLiveModel(allInStorageEventStream, readModelClass, true, null, info, tracing, constructorParams));
		} else {
			throw new IllegalArgumentException(unknownLiveReadModel(readModelClass));
		}
	}

	@SuppressWarnings("rawtypes")
	private ReadModel<DOMAIN_EVENT_TYPE> observedLiveModel ( EventSource eventSource, Class<?> readModelClass, boolean unbounded, EventReference until, LiveModelInfo<DOMAIN_EVENT_TYPE> info, Tracing tracing, Object[] constructorParams ) {
		try ( Observation.Scope<Outcome.LiveModelProjected> scope = observer.start(new Observation.LiveModelRead(boundedContext, readModelClass.getSimpleName(), readModelClass, unbounded, until, tracing));
				PortCallerScope.Scope caller = PortCallerScope.enter(PortCaller.readModel(readModelClass.getSimpleName()), readModelClass, tracing) ) {
			try {
				return projectLiveModel(eventSource, readModelClass, until, info, tracing, constructorParams, scope);
			} catch ( RuntimeException e ) {
				scope.failed(e);
				throw e;
			}
		}
	}

	@SuppressWarnings({ "unchecked", "rawtypes" })
	private ReadModel<DOMAIN_EVENT_TYPE> projectLiveModel ( EventSource eventSource, Class readModelClass, EventReference until, LiveModelInfo<DOMAIN_EVENT_TYPE> info, Tracing tracing, Object[] constructorParams, Observation.Scope<Outcome.LiveModelProjected> scope ) {
		long start = Elapsed.start();
		try {
			ReadModel<DOMAIN_EVENT_TYPE> readModel = (ReadModel<DOMAIN_EVENT_TYPE>) LiveModelConstructors.select(readModelClass, constructorParams).newInstance(constructorParams);

			EventReference lastEventReference = null;

			// A seeded read model loads its own base -- out of the tables an eventually consistent
			// projector fills, or out of an in-memory read model -- and is projected only over what has
			// not reached that base yet. It is registered like any other live model, because the seed is
			// a property of the class: unlike a snapshot there is nothing external to configure.
			// A read bounded at an event is never seeded: seed() loads the state as it answers where it
			// reflects, and a base past the boundary cannot be unprojected.
			if ( until == null && readModel instanceof SeededReadModel<?> seeded ) {
				lastEventReference = seeded.seed().orElse(null);
			}

			// Load snapshot if configured and read model implements SnapshotCapable. Never both: a
			// seeded read model may not be registered with snapshots(), which the builder rejects.
			if ( info.readSnapshots() && readModel instanceof SnapshotCapable<?> snapshotCapable ) {
				String key = snapshotCapable.key(readModel.readmodelName(), constructorParams);
				String version = snapshotCapable.version();
				var loadedSnapshot = info.snapshots().load(info.snapshotStorage(), key, version);
				// a snapshot reflecting an event past a bounded read's boundary is of no use to it: the
				// reference says so before anything is restored
				if ( loadedSnapshot.isPresent() && ( until == null || loadedSnapshot.get().lastEventReference() == null
						|| !loadedSnapshot.get().lastEventReference().storedEventHappenedAfter(until) ) ) {
					((SnapshotCapable<Object>) snapshotCapable).fromSnapshot(loadedSnapshot.get().snapshot());
					lastEventReference = loadedSnapshot.get().lastEventReference();
				}
			}

			// what the projection started from, reported on LiveModelProjected: a seed that quietly
			// returned empty is otherwise indistinguishable from one that never existed, and shows up
			// only as a read that streams the whole history
			EventReference seededAt = lastEventReference;

			// Replay events — starting after the base a seed or a snapshot supplied, if any
			Projector projector = Projector.from(eventSource).into(readModel).startingAfter(lastEventReference).build();
			ProjectorMetrics projectorMetrics = ( until == null ) ? projector.run() : projector.runUntil(until);

			// Save snapshot if configured and threshold met -- never for a bounded read, which does not
			// hold the latest state
			if ( until == null ) {
				saveSnapshotIfNeeded(readModel, info, projectorMetrics, constructorParams);
			}

			if ( eventEmitter.enabled() ) {
				BoundedContextEvent.Metrics metrics = new BoundedContextEvent.Metrics(Elapsed.microsSince(start), projectorMetrics.queriesDone(), projectorMetrics.eventsStreamed(), projectorMetrics.eventsHandled(), projectorMetrics.lastEventReference());
				eventEmitter.emit(new BoundedContextEvent.LiveModelProjected(boundedContext, readModel.readmodelName(), metrics, seededAt, eventEmitter.sliceFor(readModel.getClass()), stream.reported()), tracing);
			}

			scope.completed(new Outcome.LiveModelProjected(projectorMetrics.eventsStreamed(), projectorMetrics.eventsHandled(),
					Optional.ofNullable(seededAt), Optional.ofNullable(projectorMetrics.lastEventReference())));

			return readModel;
		} catch (InvocationTargetException e) {
			// the read model's own constructor threw: report that, not the reflective wrapper around it,
			// which puts one type on every live read model that has ever refused its parameters
			throw new RuntimeException("the constructor of live read model %s threw".formatted(readModelClass.getName()),
					e.getCause() == null ? e : e.getCause());
		} catch (InstantiationException | IllegalAccessException e) {
			// LiveModelConstructors weighs accessibility and the builder refuses an abstract live read
			// model, so what is left here is the class itself being out of reach -- named, rather than
			// handed over as a bare reflective exception
			throw new RuntimeException("live read model %s could not be instantiated".formatted(readModelClass.getName()), e);
		}
	}

	@SuppressWarnings("unchecked")
	private void saveSnapshotIfNeeded ( ReadModel<DOMAIN_EVENT_TYPE> readModel, LiveModelInfo<DOMAIN_EVENT_TYPE> info, ProjectorMetrics projectorMetrics, Object[] constructorParams ) {
		SnapshotStorage<Object> snapshotStorageForWrite = info.snapshotStorageForWrite();
		if ( snapshotStorageForWrite != null
				&& projectorMetrics.eventsStreamed() >= info.snapshotEventCountThreshold()
				&& readModel instanceof SnapshotCapable<?> snapshotCapable ) {
			String key = snapshotCapable.key(readModel.readmodelName(), constructorParams);
			info.snapshots().save(snapshotStorageForWrite, key, snapshotCapable.version(), ((SnapshotCapable<Object>) snapshotCapable).takeSnapshot(), projectorMetrics.lastEventReference());
		}
	}

	/**
	 * Starts the projector processors and does not return until every ephemeral read model has been
	 * projected completely, i.e. has caught up with the stream as it was at start time.
	 * <p>
	 * A read model declaring {@link org.sliceworkz.eventmodeling.readmodels.ReadModelStorage#EPHEMERAL}
	 * storage starts empty on every process start (its bookmark is dropped when the processor is
	 * created), so without this wait the bounded context would serve empty or partially built read
	 * models right after {@code start()}. Durable read models ({@code LOCAL} and {@code SHARED}) keep
	 * their bookmark across restarts and are not waited for — they continue where they left off in
	 * the background.
	 */
	@Override
	public void start ( ) {
		startProcessors();
		awaitEphemeralReadModelsProjected(() -> true);
	}

	/** Starts the processors and returns: the first half of {@link #start()}, for a start that waits elsewhere. */
	public void startProcessors ( ) {
		this.processorThreadManager.start();
		this.cacheReporter.start();
	}

	/**
	 * Waits for the initial catch-up of all ephemeral read model processors. They all run
	 * concurrently on their own threads, so the wait takes as long as the slowest one, not the sum.
	 * <p>
	 * The deadline is shared over all of them and defaults to {@value #DEFAULT_EPHEMERAL_PROJECTION_TIMEOUT_MS}
	 * ms; it can be changed with the {@code sliceworkz.eventmodeling.readmodel.ephemeral.projection.timeout.ms}
	 * system property. When it expires the startup continues (with a warning) rather than blocking
	 * the process forever — the read models involved keep catching up in the background. It also ends as
	 * soon as {@code stillWanted} answers false, asked between short waits.
	 */
	public void awaitEphemeralReadModelsProjected ( BooleanSupplier stillWanted ) {
		List<ProjectorProcessor<DOMAIN_EVENT_TYPE>> ephemeralProcessors = projectorProcessors.stream()
				.filter(p -> p.identification().storage() == Storage.EPHEMERAL)
				.toList();

		if ( ephemeralProcessors.isEmpty() ) {
			return;
		}

		LOGGER.info("waiting for {} ephemeral readmodel(s) to be projected: {}", ephemeralProcessors.size(), names(ephemeralProcessors));
		long start = System.currentTimeMillis();
		long deadline = start + EPHEMERAL_PROJECTION_TIMEOUT_MS;

		long nextProgressLog = start + PROGRESS_LOG_INTERVAL_MS;
		List<ProjectorProcessor<DOMAIN_EVENT_TYPE>> outstanding = new ArrayList<>(ephemeralProcessors);
		while ( !outstanding.isEmpty() ) {
			if ( !stillWanted.getAsBoolean() ) {
				// a stop() or terminate() during a background start: nobody is waiting for this any more
				LOGGER.info("no longer waiting for ephemeral readmodel(s) to be projected: {}", names(outstanding));
				return;
			}
			long remainingMs = deadline - System.currentTimeMillis();
			if ( remainingMs <= 0 ) {
				LOGGER.warn("{} ephemeral readmodel(s) not projected completely within {} ms, continuing startup - they keep catching up in the background: {}",
						outstanding.size(), EPHEMERAL_PROJECTION_TIMEOUT_MS, names(outstanding));
				return;
			}

			boolean caughtUp;
			try {
				// wait on one of them at a time, in short slices so a start nobody waits for any more is
				// let go promptly; the readmodels still outstanding are reported every progress interval
				caughtUp = outstanding.get(0).awaitInitialProjection(Math.min(WAIT_SLICE_MS, remainingMs), TimeUnit.MILLISECONDS);
			} catch ( InterruptedException e ) {
				Thread.currentThread().interrupt();
				LOGGER.warn("interrupted while waiting for ephemeral readmodels to be projected, still outstanding: {}", names(outstanding));
				return;
			}

			outstanding.removeIf(ProjectorProcessor::initialProjectionDone);

			if ( !caughtUp && !outstanding.isEmpty() && System.currentTimeMillis() >= nextProgressLog ) {
				nextProgressLog += PROGRESS_LOG_INTERVAL_MS;
				LOGGER.info("after {} ms, still waiting for {} ephemeral readmodel(s) to be projected: {}",
						System.currentTimeMillis() - start, outstanding.size(), names(outstanding));
			}
		}

		LOGGER.info("all {} ephemeral readmodel(s) projected in {} ms", ephemeralProcessors.size(), System.currentTimeMillis() - start);
	}

	/**
	 * The in-memory ({@code EPHEMERAL}) read models registered here, each with whether its first catch-up
	 * is over — what {@code start()} waits for, and what a context that stopped waiting still has to finish.
	 *
	 * @return read model name to whether it has been projected once, in registration order
	 */
	public Map<String, Boolean> inMemoryReadModelsProjected ( ) {
		Map<String, Boolean> result = new LinkedHashMap<>();
		projectorProcessors.stream()
				.filter(p -> p.identification().storage() == Storage.EPHEMERAL)
				.forEach(p -> result.put(p.identification().id(), p.initialProjectionDone()));
		return result;
	}

	private String names ( Collection<ProjectorProcessor<DOMAIN_EVENT_TYPE>> processors ) {
		return processors.stream().map(p -> p.identification().id()).collect(Collectors.joining(", "));
	}

	@Override
	public void stop ( ) {
		this.processorThreadManager.stop();
		// the unfinished window, before the context reports itself stopped -- and before the caches are let
		// go below, so it reports what they held
		this.cacheReporter.stop();
		// a stop is not reported to the projector listener, and a stopped projector keeps nothing current
		eventuallyConsistentReadModels.forEach(ReadModelModule::haltCaching);
	}

	@Override
	public void terminate ( ) {
		this.processorThreadManager.terminate();
		this.cacheReporter.stop();
	}

}
