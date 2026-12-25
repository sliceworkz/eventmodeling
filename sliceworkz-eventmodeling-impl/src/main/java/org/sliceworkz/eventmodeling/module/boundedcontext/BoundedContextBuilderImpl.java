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

import org.sliceworkz.eventstore.query.EventFilter;
import org.sliceworkz.eventstore.query.EventFilterItem;
import org.sliceworkz.eventstore.query.EventQuery;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sliceworkz.eventmodeling.capabilities.CapabilityDeclaration;
import org.sliceworkz.eventmodeling.Banner;
import org.sliceworkz.eventmodeling.EventTypes; // retained for javadoc/logging
import org.sliceworkz.eventmodeling.aggregates.Aggregate;
import org.sliceworkz.eventmodeling.aggregates.AggregateSpecification;
import org.sliceworkz.eventmodeling.automation.Automation;
import org.sliceworkz.eventmodeling.automation.PartitionedTodoItem;
import org.sliceworkz.eventmodeling.automation.Partition;
import org.sliceworkz.eventmodeling.automation.TodoListReadModel;
import org.sliceworkz.eventmodeling.commands.Command;
import org.sliceworkz.eventmodeling.commands.CommandWithResult;
import org.sliceworkz.eventmodeling.boundedcontext.AdapterBinding;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContext;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextBuilder;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextListener;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextStreams;
import org.sliceworkz.eventmodeling.boundedcontext.FeaturesSpecification;
import org.sliceworkz.eventmodeling.boundedcontext.LifecycleCapability;
import org.sliceworkz.eventmodeling.events.Instance;
import org.sliceworkz.eventmodeling.inbound.InboundSpecification;
import org.sliceworkz.eventmodeling.inbound.Translator;
import org.sliceworkz.eventmodeling.module.aggregates.AggregateModule;
import org.sliceworkz.eventmodeling.module.automation.AutomationProcessor;
import org.sliceworkz.eventmodeling.boundedcontext.ProcessorKind;
import org.sliceworkz.eventmodeling.boundedcontext.ProcessorStatus;
import org.sliceworkz.eventmodeling.module.eventdispatching.ProjectorProcessor;
import org.sliceworkz.eventmodeling.module.eventdispatching.ProjectorProcessorAdmin;
import org.sliceworkz.eventmodeling.module.health.HealthReporter;
import org.sliceworkz.eventmodeling.boundedcontext.LeadershipDistribution;
import org.sliceworkz.eventmodeling.module.leadership.LeaderElector;
import org.sliceworkz.eventmodeling.module.management.ManagementModule;
import org.sliceworkz.eventmodeling.module.ports.PortReporter;
import org.sliceworkz.eventmodeling.ports.PortMonitoring;
import org.sliceworkz.eventmodeling.management.ManagementInstruction;
import org.sliceworkz.eventmodeling.observability.BoundedContextObserver;
import org.sliceworkz.eventmodeling.module.aggregates.AggregateSpecificationImpl;
import org.sliceworkz.eventmodeling.module.automation.AutomationModule;
import org.sliceworkz.eventmodeling.module.dcb.DCBModule;
import org.sliceworkz.eventmodeling.module.inbound.InboundModule;
import org.sliceworkz.eventmodeling.module.outbound.OutboundModule;
import org.sliceworkz.eventmodeling.module.readmodels.LiveModelConstructors;
import org.sliceworkz.eventmodeling.module.readmodels.LiveModelSpecificationAccessor;
import org.sliceworkz.eventmodeling.module.readmodels.ProjectedStream;
import org.sliceworkz.eventmodeling.module.readmodels.ReadModelModule;
import org.sliceworkz.eventmodeling.module.snapshots.LiveModelSnapshotSpecificationImpl;
import org.sliceworkz.eventmodeling.outbound.Dispatcher;
import org.sliceworkz.eventmodeling.outbound.OutboundSpecification;
import org.sliceworkz.eventmodeling.outbound.Publisher;
import org.sliceworkz.eventmodeling.automation.Policy;
import org.sliceworkz.eventmodeling.automation.PolicyRejectionHandling;
import org.sliceworkz.eventmodeling.automation.PolicyRejectionSpecification;
import org.sliceworkz.eventmodeling.automation.PolicySpecification;
import org.sliceworkz.eventmodeling.automation.PolicyStart;
import org.sliceworkz.eventmodeling.module.policy.PolicyModule;
import org.sliceworkz.eventmodeling.module.policy.PolicyRegistration;
import org.sliceworkz.eventmodeling.module.outbound.PublisherModule;
import org.sliceworkz.eventmodeling.readmodels.EventuallyConsistentReadModelSpecification;
import org.sliceworkz.eventmodeling.readmodels.LiveModelSpecification;
import org.sliceworkz.eventmodeling.readmodels.ReadModel;
import org.sliceworkz.eventmodeling.readmodels.ReadModelStorage;
import org.sliceworkz.eventmodeling.readmodels.CachingReadModel;
import org.sliceworkz.eventmodeling.readmodels.SeededReadModel;
import org.sliceworkz.eventmodeling.snapshots.LiveModelSnapshotSpecification;
import org.sliceworkz.eventmodeling.snapshots.SnapshotStorage;
import org.sliceworkz.eventmodeling.slices.AnnotationBasedDiscoveryAndConfiguration;
import org.sliceworkz.eventmodeling.slices.Aspect;
import org.sliceworkz.eventmodeling.slices.FeatureSlice;
import org.sliceworkz.eventmodeling.slices.Slice;
import org.sliceworkz.eventmodeling.rules.BusinessRule;
import org.sliceworkz.eventstore.EventStore;
import org.sliceworkz.eventstore.observability.EventStoreObserver;
import org.sliceworkz.eventstore.shredding.AesGcmShreddingCodec;
import org.sliceworkz.eventstore.shredding.ShreddingCodec;
import org.sliceworkz.eventstore.shredding.ShreddingKeyStore;
import org.sliceworkz.eventstore.spi.EventStorage;
import org.sliceworkz.eventstore.stream.EventSource;
import org.sliceworkz.eventstore.stream.EventStream;
import org.sliceworkz.eventstore.stream.EventStreamId;


@SuppressWarnings({"unchecked", "rawtypes"})
public class BoundedContextBuilderImpl<C extends BoundedContext<?,?,?>> implements BoundedContextBuilder<C> {

	static {
		Banner.printBanner();
	}

	private static final Logger LOGGER = LoggerFactory.getLogger(BoundedContextBuilderImpl.class);

	private Class<C> contextType;
	private String name;

	/**
	 * The components every feature slice registers, keyed by slice instance (identity: two slices are
	 * never the same registration even if they compare equal). Filled by {@link #recordSliceMember}
	 * while {@link #configuringSlice} points at the slice whose {@code configure...} methods are
	 * running, which is the only window in which a registration can be attributed to a slice.
	 */
	private final Map<Slice<?>, Set<BoundedContextEvent.SliceMember>> sliceMembers = new IdentityHashMap<>();
	// per slice, the simple names of the read models its publishers read: see markPublicationReadModels()
	private final Map<Slice<?>, Set<String>> publisherReads = new IdentityHashMap<>();

	/** The slice currently being configured, or {@code null} outside the configuration callbacks. */
	private Slice<C> configuringSlice;

	/**
	 * The aspect currently being configured, which is what a registration is attributed to. Knowing it
	 * is the whole point of attributing during the callbacks: the same read model registered from
	 * {@code configureQuery} and from {@code configureProjection} is two members that run in different
	 * places, and only the callback in progress tells them apart.
	 */
	private Aspect configuringAspect;

	private List<LiveModelSpecificationImpl> liveModelSpecs = new ArrayList<>();
	private List<EventuallyConsistentReadModelSpecificationImpl> eventuallyConsistentReadModelSpecs = new ArrayList<>();
	private List<Translator> translatorSpecs = new ArrayList<>();
	private List<Dispatcher> dispatcherSpecs = new ArrayList<>();
	private List<PublisherRegistration> publisherSpecs = new ArrayList<>();

	/**
	 * A publisher, with where it was registered: the aspect a slice was configuring then ({@code null}
	 * for a registration made straight on the builder), so {@link #rejectPublishersOutsideTheAutomationAspect}
	 * can name the slice and the aspect it was registered from.
	 */
	private record PublisherRegistration ( Publisher<?,?> publisher, Aspect aspect, String slice ) { }

	private List<PolicySpecificationImpl> policySpecs = new ArrayList<>();
	private List<Automation> automations = new ArrayList<>();
	private List<AggregateSpecificationImpl> aggregateSpecifications = new ArrayList<>();

	private Class<?> domainEventRootType;
	private Class<?> inboundEventRootType;
	private Class<?> outboundEventRootType;

	private Class<?> legacyDomainEventRootType;
	private Class<?> legacyInboundEventRootType;
	private Class<?> legacyOutboundEventRootType;

	private final InboundSpecificationImpl inboundSpecification = new InboundSpecificationImpl();
	private final OutboundSpecificationImpl outboundSpecification = new OutboundSpecificationImpl();

	private FeaturesSpecificationImpl<C> featuresSpecification = new FeaturesSpecificationImpl<>(this);

	private BoundedContextListener boundedContextListener = BoundedContextListener.NO_OP;
	private EventStream<ManagementInstruction> managementInstructions;

	private BoundedContextObserver observer = BoundedContextObserver.NOOP;
	/** Null until set: the store then reports to the storage's own observer. */
	private EventStoreObserver eventStoreObserver;

	private EventStorage eventStorage;
	private ShreddingCodec shreddingCodec;

	private Instance instance;

	private String applicationVersion;

	private long leadershipPriority = 0;

	/** The declared rulebook, by id, in declaration order. */
	private final Map<String, BusinessRule> businessRules = new LinkedHashMap<>();

	/** What the slices say they offer outside the application's own screens. */
	private final BusinessCapabilities.Declarations capabilityDeclarations = new BusinessCapabilities.Declarations();

	private Duration leadershipHeartbeat = Duration.ofSeconds(5);
	private Duration leadershipTtl = Duration.ofSeconds(20);
	private LeadershipDistribution leadershipDistribution = LeadershipDistribution.BALANCED;
	private Duration leadershipStartupHoldBack = Duration.ZERO;
	private Duration processorLagTolerance = HealthReporter.DEFAULT_PROCESSOR_LAG_TOLERANCE;

	private final AdapterRegistry adapterRegistry = new AdapterRegistry();

	@Override
	public BoundedContextBuilder<C> contextType(Class<C> contextType) {
		this.contextType = contextType;
		return this;
	}

	@Override
	public BoundedContextBuilder<C> name ( String name ) {
		this.name = name;
		return this;
	}

	@Override
	public BoundedContextBuilder<C> eventTypes (
			Class<?> domainEventRootType,
			Class<?> inboundEventRootType,
			Class<?> outboundEventRootType
			) {
		this.domainEventRootType = domainEventRootType;
		this.inboundEventRootType = inboundEventRootType;
		this.outboundEventRootType = outboundEventRootType;
		 return this;
	}

	@Override
	public BoundedContextBuilder<C> legacyEventTypes ( Class<?> legacyDomainEventRootType ) {
		this.legacyDomainEventRootType = legacyDomainEventRootType;
		return this;
	}

	@Override
	public InboundSpecification<C> inbound ( ) {
		return inboundSpecification;
	}

	@Override
	public OutboundSpecification<C> outbound ( ) {
		return outboundSpecification;
	}

	/**
	 * {@code builder.inbound()}: the registrations on the inbound stream. A specification of the one builder,
	 * so a slice reaching it from any of its {@code configure...} methods registers in the aspect and for the
	 * slice being configured, exactly as on the builder itself.
	 */
	private class InboundSpecificationImpl implements InboundSpecification<C> {

		@Override
		public InboundSpecification<C> legacyEventTypes ( Class<?> legacyInboundEventRootType ) {
			BoundedContextBuilderImpl.this.legacyInboundEventRootType = legacyInboundEventRootType;
			return this;
		}

		@Override
		public InboundSpecification<C> translator ( Translator<?,?> translator ) {
			registerTranslator(translator);
			return this;
		}

		@Override
		public InboundSpecification<C> translator ( Class<? extends Translator<?,?>> translatorClass ) {
			registerTranslator(instantiate(translatorClass, "Translator"));
			return this;
		}

		@Override
		public LiveModelSpecification<C> readmodel ( Class<? extends ReadModel<?>> readModelClass ) {
			return registerLiveModel(readModelClass, ProjectedStream.INBOUND);
		}

		@Override
		public EventuallyConsistentReadModelSpecification<C> readmodel ( ReadModel<?> readModel ) {
			return registerEventuallyConsistentReadModel(readModel, ProjectedStream.INBOUND);
		}

		@Override
		public BoundedContextBuilder<C> done ( ) {
			return BoundedContextBuilderImpl.this;
		}
	}

	/** {@code builder.outbound()}: the registrations on the outbound stream, see {@link InboundSpecificationImpl}. */
	private class OutboundSpecificationImpl implements OutboundSpecification<C> {

		@Override
		public OutboundSpecification<C> legacyEventTypes ( Class<?> legacyOutboundEventRootType ) {
			BoundedContextBuilderImpl.this.legacyOutboundEventRootType = legacyOutboundEventRootType;
			return this;
		}

		@Override
		public OutboundSpecification<C> publisher ( Publisher<?,?> publisher ) {
			registerPublisher(publisher);
			return this;
		}

		@Override
		public OutboundSpecification<C> dispatcher ( Dispatcher<?> dispatcher ) {
			registerDispatcher(dispatcher);
			return this;
		}

		@Override
		public OutboundSpecification<C> dispatcher ( Class<? extends Dispatcher<?>> dispatcherClass ) {
			registerDispatcher(instantiate(dispatcherClass, "Dispatcher"));
			return this;
		}

		@Override
		public LiveModelSpecification<C> readmodel ( Class<? extends ReadModel<?>> readModelClass ) {
			return registerLiveModel(readModelClass, ProjectedStream.OUTBOUND);
		}

		@Override
		public EventuallyConsistentReadModelSpecification<C> readmodel ( ReadModel<?> readModel ) {
			return registerEventuallyConsistentReadModel(readModel, ProjectedStream.OUTBOUND);
		}

		@Override
		public BoundedContextBuilder<C> done ( ) {
			return BoundedContextBuilderImpl.this;
		}
	}

	@Override
	public FeaturesSpecification<C> features ( ) {
		return featuresSpecification;
	}

	@Override
	public BoundedContextBuilder<C> listener ( BoundedContextListener listener ) {
		if ( listener == null ) {
			throw new IllegalArgumentException("listener must not be null");
		}
		this.boundedContextListener = listener;
		return this;
	}

	@Override
	public BoundedContextBuilder<C> management ( EventStream<ManagementInstruction> instructions ) {
		if ( instructions == null ) {
			throw new IllegalArgumentException("instructions stream must not be null");
		}
		this.managementInstructions = instructions;
		return this;
	}

	@Override
	public BoundedContextBuilder<C> instance ( Instance instance ) {
		this.instance = instance;
		return this;
	}

	@Override
	public BoundedContextBuilder<C> applicationVersion ( String applicationVersion ) {
		if ( applicationVersion == null || applicationVersion.isBlank() ) {
			throw new IllegalArgumentException("an application version must not be null or blank");
		}
		this.applicationVersion = applicationVersion.strip();
		return this;
	}

	@Override
	public BoundedContextBuilder<C> observer ( BoundedContextObserver observer ) {
		if ( observer == null ) {
			throw new IllegalArgumentException("observer cannot be null.  Use BoundedContextObserver.NOOP to observe nothing");
		}
		this.observer = observer;
		return this;
	}

	@Override
	public BoundedContextBuilder<C> eventStoreObserver ( EventStoreObserver eventStoreObserver ) {
		if ( eventStoreObserver == null ) {
			throw new IllegalArgumentException("event store observer cannot be null.  Leave it unset for the storage's own observer");
		}
		this.eventStoreObserver = eventStoreObserver;
		return this;
	}

	@Override
	public BoundedContextBuilder<C> shredding ( ShreddingKeyStore shreddingKeyStore ) {
		if ( shreddingKeyStore == null ) {
			throw new IllegalArgumentException("shreddingKeyStore cannot be null");
		}
		// The shipped codec is applied here so a caller choosing where keys live never has to know
		// anything about the cryptography; shredding(ShreddingCodec) is the seam for replacing it.
		this.shreddingCodec = AesGcmShreddingCodec.over(shreddingKeyStore);
		return this;
	}

	@Override
	public BoundedContextBuilder<C> shredding ( ShreddingCodec shreddingCodec ) {
		if ( shreddingCodec == null ) {
			throw new IllegalArgumentException("shreddingCodec cannot be null");
		}
		this.shreddingCodec = shreddingCodec;
		return this;
	}

	@Override
	public BoundedContextBuilder<C> eventStorage ( EventStorage eventStorage ) {
		this.eventStorage = eventStorage;
		return this;
	}

	@Override
	public CapabilityDeclaration capability ( ) {
		if ( configuringSlice == null ) {
			throw new IllegalStateException("capability() says what a feature slice offers: call it from the slice's configure... method");
		}
		return capabilityDeclarations.of(configuringSlice);
	}

	@Override
	public BoundedContextBuilder<C> businessRules ( BusinessRule... rules ) {
		if ( rules == null ) {
			throw new IllegalArgumentException("businessRules(...) needs the rules to declare");
		}
		for ( BusinessRule rule: rules ) {
			if ( rule == null ) {
				throw new IllegalArgumentException("businessRules(...) cannot declare a null rule");
			}
			BusinessRule declared = businessRules.putIfAbsent(rule.id(), rule);
			if ( declared != null && ( !declared.statement().equals(rule.statement()) || declared.enforcementLevel() != rule.enforcementLevel() ) ) {
				throw new IllegalArgumentException(("business rule '%s' is declared twice, differently: \"%s\" (%s) and \"%s\" (%s)."
						+ " A rule has one statement and one enforcement level per deployment").formatted(
						rule.id(), declared.statement(), declared.enforcementLevel(), rule.statement(), rule.enforcementLevel()));
			}
		}
		return this;
	}

	@Override
	public BoundedContextBuilder<C> leadershipPriority ( long priority ) {
		this.leadershipPriority = priority;
		return this;
	}

	@Override
	public BoundedContextBuilder<C> leadershipIntervals ( Duration heartbeat, Duration ttl ) {
		if ( heartbeat == null || heartbeat.isNegative() || heartbeat.isZero() ) {
			throw new IllegalArgumentException("leadership heartbeat must be positive, but was " + heartbeat);
		}
		if ( ttl == null || ttl.compareTo(heartbeat.multipliedBy(2)) < 0 ) {
			// a ttl under two heartbeats makes a single failed renewal cost leadership, which turns
			// every hiccup into a failover
			throw new IllegalArgumentException("leadership ttl must be at least twice the heartbeat (%s), but was %s".formatted(heartbeat, ttl));
		}
		this.leadershipHeartbeat = heartbeat;
		this.leadershipTtl = ttl;
		return this;
	}

	@Override
	public BoundedContextBuilder<C> leadershipDistribution ( LeadershipDistribution distribution ) {
		if ( distribution == null ) {
			throw new IllegalArgumentException("leadership distribution is required");
		}
		this.leadershipDistribution = distribution;
		return this;
	}

	@Override
	public BoundedContextBuilder<C> leadershipStartupHoldBack ( Duration holdBack ) {
		if ( holdBack == null || holdBack.isNegative() ) {
			throw new IllegalArgumentException("leadership startup hold-back must be zero or positive, but was " + holdBack);
		}
		this.leadershipStartupHoldBack = holdBack;
		return this;
	}

	@Override
	public BoundedContextBuilder<C> processorLagTolerance ( Duration tolerance ) {
		if ( tolerance == null || tolerance.isNegative() || tolerance.isZero() ) {
			throw new IllegalArgumentException("processor lag tolerance must be positive, but was " + tolerance);
		}
		this.processorLagTolerance = tolerance;
		return this;
	}

	@Override
	public LiveModelSpecification<C> readmodel ( Class<? extends ReadModel<?>> readModelClass ) {
		return registerLiveModel(readModelClass, ProjectedStream.DOMAIN);
	}

	private LiveModelSpecification<C> registerLiveModel ( Class<? extends ReadModel<?>> readModelClass, ProjectedStream stream ) {
		// a caching read model is the instance that holds the entries and the projector that keeps them
		// current; projected per read, it would be a fresh, empty instance every time, holding nothing
		if ( readModelClass != null && CachingReadModel.class.isAssignableFrom(readModelClass) ) {
			throw new IllegalArgumentException(("%s is a CachingReadModel, which holds its entries between reads: register an "
					+ "instance of it, readmodel(new %s(...)).eventuallyConsistent(), and read it with read(%s.class)")
					.formatted(readModelClass.getSimpleName(), readModelClass.getSimpleName(), readModelClass.getSimpleName()));
		}
		var m = new LiveModelSpecificationImpl(this, readModelClass, stream);
		liveModelSpecs.add(m);
		// A live model is instantiated per projection, so only its class is known here. That matches
		// the name the LiveModelProjected events carry unless the read model overrides readmodelName().
		recordSliceMember(readModelClass.getSimpleName(), BoundedContextEvent.MemberKind.READ_MODEL, BoundedContextEvent.ReadModelProjection.LIVE, stream);
		return m;
	}

	@Override
	public EventuallyConsistentReadModelSpecification<C> readmodel ( ReadModel<?> readModel ) {
		return registerEventuallyConsistentReadModel(readModel, ProjectedStream.DOMAIN);
	}

	private EventuallyConsistentReadModelSpecification<C> registerEventuallyConsistentReadModel ( ReadModel<?> readModel, ProjectedStream stream ) {
		// A seed says where a *read* resumes projecting, and only the live path ever asks for one. An
		// eventually consistent processor resumes from its bookmark (or from SelfBookmarkingProjection),
		// so this registration would leave seed() never called and the read model silently ordinary.
		if ( readModel instanceof SeededReadModel<?> ) {
			throw new IllegalArgumentException(("%s is a SeededReadModel, which is projected per read: register it as "
					+ "readmodel(%s.class).live(). An eventually consistent read model resumes from its bookmark and would never call seed()")
					.formatted(readModel.readmodelName(), readModel.getClass().getSimpleName()));
		}
		var m = new EventuallyConsistentReadModelSpecificationImpl(this, readModel, stream);
		eventuallyConsistentReadModelSpecs.add(m);
		recordSliceMember(readModel.readmodelName(), BoundedContextEvent.MemberKind.READ_MODEL, BoundedContextEvent.ReadModelProjection.EVENTUALLY_CONSISTENT, stream,
				eventTypesRead(() -> readModel.eventQuery().filter()));
		return m;
	}

	@Override
	public BoundedContextBuilder<C> automation ( Automation<?,?> automation ) {
		automations.add(automation);
		recordSliceMember(automation.getClass().getSimpleName(), BoundedContextEvent.MemberKind.AUTOMATION);
		return this;
	}

	private void registerTranslator ( Translator<?,?> translator ) {
		if ( translator == null ) {
			throw new IllegalArgumentException("translator must not be null");
		}
		translatorSpecs.add(translator);
		recordReadingMember(translator.getClass().getSimpleName(), BoundedContextEvent.MemberKind.TRANSLATOR, eventTypesRead(translator::eventFilter));
	}

	private void registerPublisher ( Publisher<?,?> publisher ) {
		if ( publisher == null ) {
			throw new IllegalArgumentException("publisher must not be null");
		}
		publisherSpecs.add(new PublisherRegistration(publisher, configuringAspect, configuringSlice == null ? null : configuringSlice.name()));
		recordReadingMember(publisher.getClass().getSimpleName(), BoundedContextEvent.MemberKind.PUBLISHER, eventTypesRead(publisher::eventFilter));
		if ( configuringSlice != null && publisher.reads() != null ) {
			Set<String> names = publisherReads.computeIfAbsent(configuringSlice, slice -> new HashSet<>());
			publisher.reads().forEach(readModelClass -> names.add(readModelClass.getSimpleName()));
		}
	}

	@Override
	public PolicySpecification<C> policy ( Policy<?> policy ) {
		if ( policy == null ) {
			throw new IllegalArgumentException("policy must not be null");
		}
		PolicySpecificationImpl spec = new PolicySpecificationImpl(policy, configuringAspect, configuringSlice == null ? null : configuringSlice.name());
		policySpecs.add(spec);
		recordReadingMember(policy.policyName(), BoundedContextEvent.MemberKind.POLICY, eventTypesRead(policy::eventFilter));
		return spec;
	}

	/**
	 * A policy as registered, with the two choices its registration has to make -- each {@code null} until
	 * made, which {@link #rejectPoliciesWithoutTheirChoices} turns into a build failure -- and where it was
	 * registered, for {@link #rejectPoliciesOutsideTheAutomationAspect}.
	 */
	private class PolicySpecificationImpl implements PolicySpecification<C>, PolicyRejectionSpecification<C> {

		private final Policy<?> policy;
		private final Aspect aspect;
		private final String slice;
		private PolicyStart start;
		private PolicyRejectionHandling onRejection;

		PolicySpecificationImpl ( Policy<?> policy, Aspect aspect, String slice ) {
			this.policy = policy;
			this.aspect = aspect;
			this.slice = slice;
		}

		@Override
		public PolicyRejectionSpecification<C> fromNowOn ( ) {
			this.start = PolicyStart.FROM_NOW_ON;
			return this;
		}

		@Override
		public PolicyRejectionSpecification<C> fromTheBeginning ( ) {
			this.start = PolicyStart.FROM_THE_BEGINNING;
			return this;
		}

		@Override
		public BoundedContextBuilder<C> stallOnRejection ( ) {
			this.onRejection = PolicyRejectionHandling.STALL;
			return BoundedContextBuilderImpl.this;
		}

		@Override
		public BoundedContextBuilder<C> skipRejections ( ) {
			this.onRejection = PolicyRejectionHandling.SKIP;
			return BoundedContextBuilderImpl.this;
		}

		PolicyRegistration registration ( ) {
			return new PolicyRegistration(policy, start, onRejection);
		}
	}

	private void registerDispatcher ( Dispatcher<?> dispatcher ) {
		if ( dispatcher == null ) {
			throw new IllegalArgumentException("dispatcher must not be null");
		}
		dispatcherSpecs.add(dispatcher);
		recordReadingMember(dispatcher.getClass().getSimpleName(), BoundedContextEvent.MemberKind.DISPATCHER, eventTypesRead(dispatcher::eventFilter));
	}

	/**
	 * The instance the {@code translator(Class)} / {@code dispatcher(Class)} overloads register, or an
	 * {@link IllegalArgumentException} naming the class, the kind it was registered as, and what it
	 * would take to make it instantiable.
	 * <p>
	 * Registering by class is registering a class this framework constructs, so every way that can fail
	 * is a property of the declaration and belongs with the other registration rejections: a missing (or
	 * non-public) no-argument constructor -- what an inner class that should have been {@code static}
	 * produces -- an abstract class or an interface registered where an implementation was meant, and a
	 * constructor that ran and threw. The alternative -- a bare {@code RuntimeException} around each
	 * reflective exception -- loses because such a failure carries no message at all: a stack trace
	 * naming neither the component nor the reason, with a constructor's own throwable a cause deeper
	 * still than the reflective wrapper. The wording follows the eventstore's upcaster instantiation,
	 * which is the same mistake one layer down.
	 */
	private static <T> T instantiate ( Class<? extends T> componentClass, String kind ) {
		try {
			return componentClass.getDeclaredConstructor().newInstance();
		} catch (InvocationTargetException e) {
			// the constructor ran and threw: report what it threw, not the reflective wrapper
			throw new IllegalArgumentException(
					"%s %s threw from its no-argument constructor: %s".formatted(
							kind, componentClass.getName(), e.getTargetException()),
					e.getTargetException());
		} catch (ReflectiveOperationException e) {
			// NoSuchMethod (no no-arg constructor -- an inner class needs to be static), Instantiation
			// (abstract or an interface) or IllegalAccess (not public). All three are "the class
			// registered here cannot be instantiated", and the remedy is the same sentence
			throw new IllegalArgumentException(
					("%s %s cannot be instantiated: %s. Registering by class needs a public no-argument "
							+ "constructor on a concrete, non-inner (or static nested) class -- register an "
							+ "instance instead where the component takes constructor arguments.")
							.formatted(kind, componentClass.getName(), e),
					e);
		}
	}

	@Override
	public BoundedContextBuilder<C> command ( Class<?>... commandClasses ) {
		if ( commandClasses == null ) {
			throw new IllegalArgumentException("commandClasses must not be null");
		}
		for ( Class<?> commandClass : commandClasses ) {
			if ( commandClass == null ) {
				throw new IllegalArgumentException("command class must not be null");
			}
			if ( !Command.class.isAssignableFrom(commandClass) && !CommandWithResult.class.isAssignableFrom(commandClass) ) {
				throw new IllegalArgumentException("%s is not a command: it implements neither %s nor %s"
						.formatted(commandClass.getName(), Command.class.getSimpleName(), CommandWithResult.class.getSimpleName()));
			}
			// Nothing to wire: a command is instantiated by the caller and executed ad hoc. This only
			// declares it, so its slice reports it before it has ever run.
			recordSliceMember(Command.commandNameOf(commandClass), BoundedContextEvent.MemberKind.COMMAND);
		}
		return this;
	}

	@Override
	public AggregateSpecification<C> aggregate(Class<? extends Aggregate<?>> aggregateClass) {
		if ( aggregateClass == null ) {
			throw new IllegalArgumentException();
		}
		var aggregateSpecification = new AggregateSpecificationImpl(this, aggregateClass);
		this.aggregateSpecifications.add(aggregateSpecification);
		recordSliceMember(aggregateClass.getSimpleName(), BoundedContextEvent.MemberKind.AGGREGATE);
		return aggregateSpecification;
	}

	/** Runs one of a slice's configuration callbacks, marking what registers during it as that aspect's. */
	private void configure ( Aspect aspect, Runnable configuration ) {
		configuringAspect = aspect;
		try {
			configuration.run();
		} finally {
			configuringAspect = null;
		}
	}

	/**
	 * A read model a slice registers only so that a publisher of that same slice can read it is part of the
	 * publication, not a to-do list: announced as {@code PUBLICATION_READ_MODEL}, so the slice's type comes out
	 * as the model has it (a state change with an integration event linked to it stays a state change). A read
	 * model the slice also registers in another aspect than the automation one (shown by a query, kept by a
	 * projector) stays a {@code READ_MODEL}. Done once all slices are configured, since a slice may register
	 * the read model before or after its publisher.
	 */
	private void markPublicationReadModels ( ) {
		publisherReads.forEach((slice, reads) -> {
			Set<BoundedContextEvent.SliceMember> members = sliceMembers.get(slice);
			if ( members == null ) {
				return;
			}
			Set<String> usedElsewhere = new HashSet<>();
			members.stream()
					.filter(m -> m.kind() == BoundedContextEvent.MemberKind.READ_MODEL && m.aspect() != Aspect.AUTOMATION)
					.forEach(m -> usedElsewhere.add(m.name()));
			Set<BoundedContextEvent.SliceMember> marked = new LinkedHashSet<>();
			for ( BoundedContextEvent.SliceMember m : members ) {
				boolean publication = m.kind() == BoundedContextEvent.MemberKind.READ_MODEL && m.aspect() == Aspect.AUTOMATION
						&& reads.contains(m.name()) && !usedElsewhere.contains(m.name());
				marked.add(publication ? new BoundedContextEvent.SliceMember(m.name(), BoundedContextEvent.MemberKind.PUBLICATION_READ_MODEL, m.aspect(), m.projection(), m.stream(), m.reads()) : m);
			}
			sliceMembers.put(slice, marked);
		});
	}

	/**
	 * Attributes a registration to the feature slice and aspect currently being configured, so
	 * {@link BoundedContextEvent.FeatureSlice#members()} can announce what a slice is made of, and
	 * which part of it each member belongs to, before any of it has run. Registrations made outside a
	 * slice's configuration (directly on the builder) belong to no slice and are ignored.
	 */
	private void recordSliceMember ( String name, BoundedContextEvent.MemberKind kind ) {
		recordSliceMember(name, kind, null);
	}

	/** As {@link #recordSliceMember(String, BoundedContextEvent.MemberKind)}, for a member fed the event types its filter names. */
	private void recordReadingMember ( String name, BoundedContextEvent.MemberKind kind, Set<String> reads ) {
		recordSliceMember(name, kind, null, ProjectedStream.DOMAIN, reads);
	}

	/**
	 * The event types a member's filter feeds it, as {@link BoundedContextEvent.SliceMember#reads()} reports
	 * them: their stored names, empty for a filter matching nothing, {@code null} for one with an item that
	 * names no type (match-all, or tags only). Asked of the component at registration, which is its own code;
	 * a filter that cannot be built here is reported as unknown rather than failing the build, since the
	 * component's processor is what has to deal with it, and does.
	 */
	static Set<String> eventTypesRead ( Supplier<EventFilter> filter ) {
		EventFilter f;
		try {
			f = filter.get();
		} catch ( RuntimeException e ) {
			return null;
		}
		if ( f == null || f.isMatchAll() ) {
			return null;
		}
		Set<String> names = new TreeSet<>();
		for ( EventFilterItem item : f.items() ) {
			if ( item.eventTypes() == null || item.eventTypes().eventTypes().isEmpty() ) {
				return null;
			}
			item.eventTypes().eventTypes().forEach(t -> names.add(t.name()));
		}
		return names;
	}

	/**
	 * As {@link #recordSliceMember(String, BoundedContextEvent.MemberKind)}, for a read model: its projection
	 * follows from the overload it was registered with (a class can only be live, an instance only eventually
	 * consistent), which {@code build()} holds the registration to.
	 */
	private void recordSliceMember ( String name, BoundedContextEvent.MemberKind kind, BoundedContextEvent.ReadModelProjection projection ) {
		recordSliceMember(name, kind, projection, ProjectedStream.DOMAIN);
	}

	private void recordSliceMember ( String name, BoundedContextEvent.MemberKind kind, BoundedContextEvent.ReadModelProjection projection, ProjectedStream stream ) {
		recordSliceMember(name, kind, projection, stream, null);
	}

	private void recordSliceMember ( String name, BoundedContextEvent.MemberKind kind, BoundedContextEvent.ReadModelProjection projection, ProjectedStream stream, Set<String> reads ) {
		if ( configuringSlice != null && name != null ) {
			sliceMembers.computeIfAbsent(configuringSlice, slice -> new LinkedHashSet<>())
					.add(new BoundedContextEvent.SliceMember(name, kind, configuringAspect, projection, stream.reported(), reads));
		}
	}

	@Override
	public AdapterBinding<C> adapter(Object adapter) {
		if (adapter == null) {
			throw new IllegalArgumentException("adapter must not be null");
		}
		return new AdapterBindingImpl(adapter);
	}

	@Override
	public <T> T port(Class<T> portType) {
		return adapterRegistry.lookup(portType, AdapterRegistry.DEFAULT_QUALIFICATION, configuringSliceName());
	}

	@Override
	public <T> T port(Class<T> portType, String qualification) {
		if (qualification == null) {
			throw new IllegalArgumentException("qualification must not be null");
		}
		return adapterRegistry.lookup(portType, qualification, configuringSliceName());
	}

	/** The name of the slice being configured, which is who a port handed out now is for. */
	private String configuringSliceName() {
		return configuringSlice == null ? null : configuringSlice.name();
	}

	/**
	 * Rejects a read model registered without saying how it is to be projected.
	 * <p>
	 * The two modes are not interchangeable — one is projected per read and always current, the other
	 * in the background and behind by up to a poll interval — and which one a read model wants is a
	 * decision with consequences for every caller. {@code readmodel(...)} used to pick one silently
	 * from the overload, so a registration could be written without the choice ever being made, and
	 * read later without it being visible. Saying it is now the price of registering.
	 * <p>
	 * Note that the registration itself stays eager: the read model is registered by
	 * {@code readmodel(...)} as it always was, and what is missing here is the statement of intent, not
	 * the read model. Registering lazily from {@code live()} instead would turn a forgotten verb into a
	 * read model that silently is not there — trading a mistake this catches at build time for one that
	 * surfaces as a failing read.
	 */
	private void rejectReadModelsWithoutAChosenMode ( ) {
		List<String> undeclared = new ArrayList<>();
		for ( LiveModelSpecificationImpl spec : liveModelSpecs ) {
			if ( !spec.modeChosen() ) {
				undeclared.add("%s (add .live(), or .snapshots(...) to seed it from one)".formatted(spec.readModelClass().getSimpleName()));
			}
		}
		for ( EventuallyConsistentReadModelSpecificationImpl spec : eventuallyConsistentReadModelSpecs ) {
			if ( !spec.modeChosen() ) {
				undeclared.add("%s (add .eventuallyConsistent())".formatted(spec.readModel().readmodelName()));
			}
		}
		if ( !undeclared.isEmpty() ) {
			throw new IllegalArgumentException(
					"readmodel registered without saying how it is projected: " + String.join(", ", undeclared));
		}
	}

	/**
	 * Rejects an eventually consistent read model — a todo list included — whose query asks for more
	 * than its projector can do.
	 * <p>
	 * Such a read model is projected in the background by a processor reading the stream forward from
	 * its bookmark, run after run. A {@code ReadModel} answers an {@code EventQuery} because the same
	 * interface serves the live path, where a direction, a limit, a read bound and a savepoint
	 * ({@code initQuery}) are all meaningful: a live model may well read the newest event backwards with
	 * a limit of one. On a bookmarked projector none of them is: a backwards query resumed from its
	 * bookmark walks into older events, never newer ones; a limit or a {@code notAfter} stops the read
	 * model at a point it never leaves; and the eventstore ignores an {@code initQuery} under a bookmark,
	 * with a warning in the log. Each of those projects something other than what the read model
	 * declares, and says so nowhere, so the registration is refused here, naming every offender and what
	 * it asked for. The alternative — a separate interface for background read models declaring a filter
	 * only — loses because it splits one concept in two for every read model that is registered both
	 * ways, and puts the choice of projection into the type rather than the registration.
	 */
	private void rejectEventuallyConsistentReadModelsThatCannotBeReadForward ( ) {
		List<String> offenders = new ArrayList<>();
		for ( EventuallyConsistentReadModelSpecificationImpl spec : eventuallyConsistentReadModelSpecs ) {
			ReadModel<?> readModel = spec.readModel();
			List<String> reasons = new ArrayList<>();
			EventQuery query = readModel.eventQuery();
			if ( query == null ) {
				reasons.add("eventQuery() answers null");
			} else {
				if ( query.isBackwards() ) {
					reasons.add("its eventQuery() reads backwards");
				}
				if ( query.limit() != null && query.limit().isSet() ) {
					reasons.add("its eventQuery() is limited");
				}
				if ( query.notAfter() != null ) {
					reasons.add("its eventQuery() is bounded by notAfter (use an until on the filter for a business bound)");
				}
			}
			EventQuery initQuery = readModel.initQuery();
			if ( initQuery != null && !initQuery.filter().isMatchNone() ) {
				reasons.add("it declares an initQuery(), which a bookmarked projector ignores");
			}
			if ( !reasons.isEmpty() ) {
				offenders.add("%s (%s)".formatted(readModel.readmodelName(), String.join(", ", reasons)));
			}
		}
		if ( !offenders.isEmpty() ) {
			throw new IllegalArgumentException(
					"eventually consistent readmodel registered whose query its projector cannot follow -- it reads forward from its bookmark: "
					+ String.join("; ", offenders));
		}
	}

	/**
	 * Rejects a live read model class no read of it could ever instantiate.
	 * <p>
	 * A live read model is constructed per read, so the class is registered here and the parameters
	 * arrive later — which means most of what can go wrong between the two is a property of the read and
	 * belongs there ({@link org.sliceworkz.eventmodeling.module.readmodels.LiveModelConstructors#select}
	 * weighs the parameter types and names what it refused). Two things are not: a class that is abstract
	 * — an interface or a base class registered where an implementation was meant — and one declaring no
	 * constructor the framework can reach. Neither depends on what a read passes, so every read of such a
	 * class fails, and catching that at build time is the same trade as
	 * {@link #rejectReadModelsWithoutAChosenMode}: a mistake named where it was made rather than one
	 * surfacing as a failing read, possibly on a path nothing exercises until production.
	 * <p>
	 * What is deliberately <i>not</i> checked here is ambiguity between two constructors of one arity.
	 * Whether two constructors are ambiguous depends on the arguments — this repository's own
	 * {@code MockReadModel} declares {@code (String, List)} beside {@code (String, ReadModelStorage)},
	 * which no read can confuse — so a build-time rejection of same-arity constructors would refuse read
	 * models that are perfectly resolvable. The tie is refused at the read, where the arguments are
	 * known and the message can name them.
	 * <p>
	 * Eventually consistent read models are registered as instances, so they are already constructed and
	 * have nothing to check.
	 */
	private void rejectLiveReadModelsThatCannotBeInstantiated ( ) {
		List<String> offenders = new ArrayList<>();
		for ( LiveModelSpecificationImpl spec : liveModelSpecs ) {
			String reason = LiveModelConstructors.uninstantiableReason(spec.readModelClass());
			if ( reason != null ) {
				offenders.add("%s (%s)".formatted(spec.readModelClass().getSimpleName(), reason));
			}
		}
		if ( !offenders.isEmpty() ) {
			throw new IllegalArgumentException(
					"live readmodel registered that no read could construct: " + String.join(", ", offenders));
		}
	}

	/**
	 * Rejects an automation whose todo list nobody in this process will project.
	 * <p>
	 * An automation handles nothing until the projector filling its todo list has bookmarked past the
	 * last event the automation produced, and that projector exists only where the todo list is
	 * registered: {@code builder.readmodel(todoList).eventuallyConsistent()}. Registering the automation
	 * alone leaves it waiting on a bookmark nobody writes -- no exception, no bounded-context event, one
	 * WARN line that a cold start produces too -- which is the silent shape this catches at build time,
	 * as {@link #rejectReadModelsWithoutAChosenMode} catches a read model whose mode was never chosen.
	 * <p>
	 * The check is by {@code readmodelName()} and storage class, since that is what identifies the
	 * bookmark the automation waits on (see {@code AutomationModule.createAutomationProcessors}): the
	 * todo list registered need not be the instance the automation holds, and a registration under the
	 * same name with another storage class names a different bookmark and is as much a miss.
	 * <p>
	 * Only an {@link ReadModelStorage#EPHEMERAL} or {@link ReadModelStorage#LOCAL} todo list is checked.
	 * Their bookmark id carries this instance's location, so nothing outside this process can ever write
	 * it and a missing registration here is a proof. A {@link ReadModelStorage#SHARED} todo list's
	 * bookmark is deployment-wide and its projector holds a lease of its own, so an instance may
	 * legitimately run the automation while another projects the list it reads; for those the
	 * automation's runtime warning stays the signal. The alternative -- requiring the registration for
	 * every storage class, on the rule that an automation deploys together with its todo list -- loses
	 * because that rule cannot be imposed on a deployment, and a check that rejects a legitimate one is
	 * worse than none.
	 */
	private void rejectAutomationsWhoseTodoListIsNotProjectedHere ( ) {
		List<String> unprojected = new ArrayList<>();
		for ( Automation<?,?> automation : automations ) {
			String automationName = automation.getClass().getSimpleName();
			TodoListReadModel<?,?> todoList = automation.getTodoList();
			if ( todoList == null ) {
				unprojected.add("%s (getTodoList() returned null)".formatted(automationName));
				continue;
			}
			ReadModelStorage storage = todoList.storage();
			if ( !storage.projectedOnEveryInstance() ) {
				continue;
			}
			String name = todoList.readmodelName();
			// a todo list is projected from the domain stream: one registered on inbound() or outbound()
			// bookmarks under another processor type, and this automation would wait on a bookmark nobody writes
			ReadModel<?> registered = eventuallyConsistentReadModelSpecs.stream()
					.filter(spec -> spec.stream() == ProjectedStream.DOMAIN)
					.map(EventuallyConsistentReadModelSpecificationImpl::readModel)
					.filter(rm -> name.equals(rm.readmodelName()))
					.findFirst().orElse(null);
			if ( registered == null ) {
				unprojected.add("%s (its todo list '%s' is %s and not registered: add builder.readmodel(todoList).eventuallyConsistent())"
						.formatted(automationName, name, storage.label()));
			} else if ( registered.storage() != storage ) {
				unprojected.add("%s (its todo list '%s' is %s, but the read model registered under that name is %s: they bookmark under different ids)"
						.formatted(automationName, name, storage.label(), registered.storage().label()));
			}
		}
		if ( !unprojected.isEmpty() ) {
			throw new IllegalArgumentException(
					"automation registered without a projector for its todo list on this instance: " + String.join(", ", unprojected));
		}
	}

	/**
	 * Rejects an automation whose {@code partitions()} cannot be honoured: a count that is no power of two
	 * from 1 to {@value Partition#MAX_COUNT}, or a count above one for a todo item type that can never
	 * name its partition — one that does not implement {@link PartitionedTodoItem} and that no subtype
	 * can make implement it (a record, an enum, a final class, a sealed hierarchy with such a type in it). Every
	 * offender is named at once.
	 * <p>
	 * The item type is read off the automation's and its todo list's declarations, where they fix one; a
	 * declaration that fixes none, or names an interface or an open class a subtype of which may
	 * implement it, is not evidence of a mistake and passes, leaving the check to the read, where an item
	 * that names no key fails its partition's batch. Refusing an open type would refuse the todo list
	 * whose items are a non-sealed interface each implementation of which names its key.
	 */
	private void rejectAutomationsThatCannotBePartitioned ( ) {
		List<String> offenders = new ArrayList<>();
		for ( Automation<?,?> automation : automations ) {
			String automationName = automation.getClass().getSimpleName();
			int partitions = automation.partitions();
			if ( !Partition.isValidCount(partitions) ) {
				offenders.add("%s (partitions() answers %d, which is no power of two from 1 to %d)".formatted(automationName, partitions, Partition.MAX_COUNT));
				continue;
			}
			if ( partitions == 1 ) {
				continue;
			}
			Class<?> itemType = TypeArguments.of(automation.getClass(), Automation.class, 0);
			if ( itemType == null && automation.getTodoList() != null ) {
				itemType = TypeArguments.of(automation.getTodoList().getClass(), TodoListReadModel.class, 1);
			}
			if ( itemType != null && cannotNameAPartition(itemType) ) {
				offenders.add("%s (it runs in %d partitions, but its todo item %s does not implement PartitionedTodoItem)"
						.formatted(automationName, partitions, itemType.getName()));
			}
		}
		if ( !offenders.isEmpty() ) {
			throw new IllegalArgumentException("automation that cannot be partitioned as it declares: " + String.join(", ", offenders));
		}
	}

	/**
	 * Whether an instance of this type can be no {@link PartitionedTodoItem}: a closed type that does not
	 * implement it, or a sealed one with such a type among its permitted subtypes.
	 */
	private static boolean cannotNameAPartition ( Class<?> type ) {
		if ( PartitionedTodoItem.class.isAssignableFrom(type) ) {
			return false;
		}
		if ( type.isSealed() ) {
			Class<?>[] permitted = type.getPermittedSubclasses();
			// one type of the hierarchy that cannot is an item the partitions will fail on
			return permitted == null || java.util.Arrays.stream(permitted).anyMatch(BoundedContextBuilderImpl::cannotNameAPartition);
		}
		return type.isRecord() || type.isEnum() || type.isPrimitive() || type.isArray() || java.lang.reflect.Modifier.isFinal(type.getModifiers());
	}

	/** How often an automation module looks for another partition layout in the deployment. */
	private static java.time.Duration automationLayoutWatchInterval ( ) {
		return java.time.Duration.ofMillis(Long.getLong("sliceworkz.eventmodeling.automation.layout.watch.ms",
				org.sliceworkz.eventmodeling.module.automation.AutomationModule.DEFAULT_LAYOUT_WATCH_INTERVAL.toMillis()));
	}

	/**
	 * Rejects a publisher a slice registered while configuring another aspect than automation.
	 * <p>
	 * A publisher runs where automations run: it is part of a slice's automation aspect, registered from
	 * {@code configureAutomation}, which only runs on an instance deploying automations. Registered from
	 * {@code configureProjection} or {@code configureQuery} it would quietly run on the instances deploying
	 * those instead -- the deployment would still publish, from the wrong processes, and a split
	 * deployment with no automation instance for the context would publish from somewhere nobody looks.
	 * A publisher registered straight on the builder, outside any slice, runs wherever the builder puts
	 * it, as every other component registered that way does.
	 */
	private void rejectPublishersOutsideTheAutomationAspect ( ) {
		List<String> misplaced = publisherSpecs.stream()
				.filter(r -> r.aspect() != null && r.aspect() != Aspect.AUTOMATION)
				.map(r -> "%s (registered by slice %s from configure%s -- register it from configureAutomation)"
						.formatted(r.publisher().getClass().getSimpleName(), r.slice(), capitalized(r.aspect())))
				.toList();
		if ( !misplaced.isEmpty() ) {
			throw new IllegalArgumentException("publisher registered outside the automation aspect: " + String.join(", ", misplaced));
		}
	}

	/**
	 * Rejects a policy a slice registered while configuring another aspect than automation, for the reason
	 * {@link #rejectPublishersOutsideTheAutomationAspect} gives for a publisher: a policy runs where
	 * automations run.
	 */
	private void rejectPoliciesOutsideTheAutomationAspect ( ) {
		List<String> misplaced = policySpecs.stream()
				.filter(spec -> spec.aspect != null && spec.aspect != Aspect.AUTOMATION)
				.map(spec -> "%s (registered by slice %s from configure%s -- register it from configureAutomation)"
						.formatted(spec.policy.policyName(), spec.slice, capitalized(spec.aspect)))
				.toList();
		if ( !misplaced.isEmpty() ) {
			throw new IllegalArgumentException("policy registered outside the automation aspect: " + String.join(", ", misplaced));
		}
	}

	/**
	 * Rejects a policy whose registration left one of its two choices unmade: where it starts when first
	 * deployed, and what a business rejection of its command does.
	 * <p>
	 * Neither has a default, deliberately. A policy has no to-do list remembering what is done, so the first
	 * is the difference between reacting to the whole history and reacting to what happens from now on; and
	 * the second is the difference between a rejection holding everything behind it up and a rejection being
	 * moved past. Both are decisions about the domain that a default would make silently, the same reasoning
	 * {@link #rejectReadModelsWithoutAChosenMode} applies to how a read model is projected.
	 */
	private void rejectPoliciesWithoutTheirChoices ( ) {
		List<String> incomplete = new ArrayList<>();
		for ( PolicySpecificationImpl spec : policySpecs ) {
			List<String> missing = new ArrayList<>();
			if ( spec.start == null ) {
				missing.add(".fromNowOn() or .fromTheBeginning()");
			}
			if ( spec.onRejection == null ) {
				missing.add(".stallOnRejection() or .skipRejections()");
			}
			if ( !missing.isEmpty() ) {
				incomplete.add("%s (say %s)".formatted(spec.policy.policyName(), String.join(" and ", missing)));
			}
		}
		if ( !incomplete.isEmpty() ) {
			throw new IllegalArgumentException("policy registered without saying where it starts and what a rejection does: " + String.join(", ", incomplete));
		}
	}

	private static String capitalized ( Aspect aspect ) {
		String lower = aspect.name().toLowerCase();
		return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
	}

	/**
	 * Rejects a publisher that declares a read model which is not registered {@code .live()} here.
	 * <p>
	 * A publisher reads live read models on its own processor thread, and a read model registered only
	 * where queries are served -- from {@code configureQuery}, for the endpoint that reads it -- does not
	 * exist on an instance that runs automations alone. Left to the first publication, that is a
	 * publisher failing on every domain event it is handed, retrying with backoff for good; the
	 * declaration is what lets the build say so instead, naming every offender at once.
	 */
	private void rejectPublishersWhoseReadModelsAreNotLiveHere ( ) {
		Set<Class<?>> live = liveModelSpecs.stream()
				.filter(LiveModelSpecificationImpl::modeChosen)
				// a publisher reads as of a domain event, so only a read model over the domain stream will do
				.filter(spec -> spec.stream() == ProjectedStream.DOMAIN)
				.map(LiveModelSpecificationImpl::readModelClass)
				.collect(Collectors.toSet());
		List<String> missing = new ArrayList<>();
		for ( PublisherRegistration registration : publisherSpecs ) {
			Publisher<?,?> publisher = registration.publisher();
			Set<? extends Class<?>> reads = publisher.reads();
			if ( reads == null ) {
				continue;
			}
			for ( Class<?> readModelClass : reads ) {
				if ( !live.contains(readModelClass) ) {
					missing.add("%s reads %s (register it with builder.readmodel(%s.class).live() beside the publisher)"
							.formatted(publisher.getClass().getSimpleName(), readModelClass.getSimpleName(), readModelClass.getSimpleName()));
				}
			}
		}
		if ( !missing.isEmpty() ) {
			throw new IllegalArgumentException("publisher reads a read model that is not registered live on this instance: " + String.join(", ", missing));
		}
	}

	/**
	 * Whether a scanned {@code @FeatureSlice} class is a slice of <em>this</em> bounded context.
	 * <p>
	 * A slice declares the context it belongs to — {@code class OpenAccountFeatureSlice implements
	 * Slice<Banking>} — and the scan hands back a bare {@code Class}, so the cast to {@code Slice<C>}
	 * is unchecked and nothing at compile time or at runtime held a slice to the context it named. Two
	 * bounded contexts whose slices share a root package therefore each discovered the other's: the
	 * foreign slices' {@code configure...} methods ran against this builder, registering the other
	 * context's read models, automations and commands here, and its {@code start...} methods were
	 * handed a context of a type they do not accept.
	 * <p>
	 * <b>A slice that is not this context's is dropped, not rejected.</b> One package holding several
	 * contexts' slices is an ordinary layout — the banking examples are exactly that — so "not mine" is
	 * a filter, not a mistake. It keeps them out of both inventories as well: a slice of another
	 * context is not an undeployed slice of this one, it is none of this context's business. What a
	 * mistyped slice costs is therefore silence, which is why the skip is logged (at DEBUG, since a
	 * package deliberately shared between contexts would otherwise log every other context's slices on
	 * every build).
	 * <p>
	 * The test is assignability rather than equality, and in that direction: a slice is handed this
	 * context through {@code startCommand(C)} and friends, so it qualifies exactly when the type it
	 * declared can accept one — a slice declared over a supertype of this context serves it, one
	 * declared over a sibling or a subtype cannot. A declaration that fixes no context at all (a raw
	 * {@code Slice}) is not evidence that it belongs elsewhere, and is kept, as is every slice when
	 * nothing said what this context's type is.
	 */
	private boolean isSliceOfThisContext ( Class<?> sliceClass ) {
		if ( contextType == null ) {
			return true;
		}
		Class<?> declared = TypeArguments.of(sliceClass, Slice.class, 0);
		if ( declared == null || declared.isAssignableFrom(contextType) ) {
			return true;
		}
		LOGGER.debug("feature slice {} declares Slice<{}>, which cannot accept this context's {} -- not deployed here",
				sliceClass.getSimpleName(), declared.getSimpleName(), contextType.getSimpleName());
		return false;
	}

	/**
	 * Rejects a component registered over another bounded context's event types.
	 * <p>
	 * Every registration on this builder is wildcard-typed — {@code readmodel(Class<? extends
	 * ReadModel<?>>)}, {@code automation(Automation<?,?>)}, {@code translator(Translator<?,?>)} and
	 * the rest — so the compiler admits a read model of the payments context on the banking one. It
	 * cannot do otherwise: the builder is typed by the context alone, and Java offers no way to project
	 * {@code D}, {@code I} and {@code O} back out of {@code C extends BoundedContext<D,I,O>}. The
	 * alternative — carrying all four as type parameters, {@code BoundedContextBuilder<C,D,I,O>} —
	 * would put the check in the compiler, and loses because that quartet then has to be spelled out in
	 * every {@code Slice} signature a user writes, where a single context type reads as what it is.
	 * <p>
	 * So the builder checks it itself, from the root types {@code newBuilder} already resolved off the
	 * context interface. Nothing further down does: the framework hands the component its events through
	 * an erased {@code Projection}, and the component's own {@code eventQuery()} names types that never
	 * occur on this context's stream — so the query matches nothing and the read model, dispatcher or
	 * todo list simply stays empty, for good, with no exception, no bounded-context event and no log
	 * line. That is the same silent shape {@link #rejectAutomationsWhoseTodoListIsNotProjectedHere}
	 * catches, and it is caught here for the same reason.
	 * <p>
	 * <b>Only unrelated types are refused.</b> A component declared over a supertype of this context's
	 * root is legitimate — a read model over {@code Object} projects whatever it is handed, which is what
	 * an analytics model across contexts does — and so is one declared over a branch of the hierarchy,
	 * whose {@code eventQuery()} is what keeps the other branches away from it. Neither can be told from
	 * a mistake here, and a check that rejects a legitimate registration is worse than none. What no
	 * declaration and no query can make sensible is a component whose event type and this context's have
	 * nothing to do with each other, which is exactly the registration this names.
	 * <p>
	 * A declaration that fixes no event class at all — a raw implementation, a type variable left open —
	 * is not evidence of the wrong one and passes, as does a check whose root type was never set.
	 */
	private void rejectComponentsOfAnotherContextsEventTypes ( ) {
		List<String> foreign = new ArrayList<>();
		for ( LiveModelSpecificationImpl spec : liveModelSpecs ) {
			Class<?> readModelClass = spec.readModelClass();
			checkEventType(foreign, "readmodel", readModelClass.getSimpleName(),
					readModelClass, ReadModel.class, 0, spec.stream().purpose(), rootTypeOf(spec.stream()));
		}
		for ( EventuallyConsistentReadModelSpecificationImpl spec : eventuallyConsistentReadModelSpecs ) {
			ReadModel<?> readModel = spec.readModel();
			checkEventType(foreign, "readmodel", readModel.readmodelName(),
					readModel.getClass(), ReadModel.class, 0, spec.stream().purpose(), rootTypeOf(spec.stream()));
		}
		for ( AggregateSpecificationImpl spec : aggregateSpecifications ) {
			Class<?> aggregateClass = spec.aggregateClass();
			checkEventType(foreign, "aggregate", aggregateClass.getSimpleName(),
					aggregateClass, Aggregate.class, 0, "domain", domainEventRootType);
		}
		for ( Automation<?,?> automation : automations ) {
			String name = automation.getClass().getSimpleName();
			checkEventType(foreign, "automation", name,
					automation.getClass(), Automation.class, 1, "domain", domainEventRootType);
		}
		for ( Translator<?,?> translator : translatorSpecs ) {
			String name = translator.getClass().getSimpleName();
			checkEventType(foreign, "translator", name,
					translator.getClass(), Translator.class, 0, "inbound", inboundEventRootType);
			checkEventType(foreign, "translator", name,
					translator.getClass(), Translator.class, 1, "domain", domainEventRootType);
		}
		for ( PublisherRegistration registration : publisherSpecs ) {
			Publisher<?,?> publisher = registration.publisher();
			String name = publisher.getClass().getSimpleName();
			checkEventType(foreign, "publisher", name,
					publisher.getClass(), Publisher.class, 0, "domain", domainEventRootType);
			checkEventType(foreign, "publisher", name,
					publisher.getClass(), Publisher.class, 1, "outbound", outboundEventRootType);
		}
		for ( PolicySpecificationImpl spec : policySpecs ) {
			checkEventType(foreign, "policy", spec.policy.policyName(),
					spec.policy.getClass(), Policy.class, 0, "domain", domainEventRootType);
		}
		for ( Dispatcher<?> dispatcher : dispatcherSpecs ) {
			checkEventType(foreign, "dispatcher", dispatcher.getClass().getSimpleName(),
					dispatcher.getClass(), Dispatcher.class, 0, "outbound", outboundEventRootType);
		}
		if ( !foreign.isEmpty() ) {
			throw new IllegalArgumentException(
					"component registered over another bounded context's event types: " + String.join(", ", foreign));
		}
	}

	/**
	 * The in-memory read models of all three streams, each under the name a probe reports it by: a domain read
	 * model by its name, one over another stream prefixed with that stream's purpose, since names are unique
	 * per stream only.
	 */
	private static Map<String, Boolean> inMemoryReadModelsProjected ( ReadModelModule<?> domain, ReadModelModule<?> inbound, ReadModelModule<?> outbound ) {
		Map<String, Boolean> result = new LinkedHashMap<>(domain.inMemoryReadModelsProjected());
		inbound.inMemoryReadModelsProjected().forEach((name, done) -> result.put(BoundedContextStreams.INBOUND + "/" + name, done));
		outbound.inMemoryReadModelsProjected().forEach((name, done) -> result.put(BoundedContextStreams.OUTBOUND + "/" + name, done));
		return result;
	}

	/** The root event type of the stream a read model is registered on. */
	private Class<?> rootTypeOf ( ProjectedStream stream ) {
		return switch ( stream ) {
			case DOMAIN -> domainEventRootType;
			case INBOUND -> inboundEventRootType;
			case OUTBOUND -> outboundEventRootType;
		};
	}

	/**
	 * Adds an offender for a component whose declared event type at {@code index} of
	 * {@code declaringInterface} is unrelated to this context's {@code contextRootType}. The type
	 * arguments are named in full, since the mistake this catches is two contexts whose event roots
	 * often differ by package alone.
	 */
	private void checkEventType ( List<String> offenders, String kind, String name, Class<?> componentClass,
			Class<?> declaringInterface, int index, String role, Class<?> contextRootType ) {
		if ( contextRootType == null ) {
			return;
		}
		Class<?> declared = TypeArguments.of(componentClass, declaringInterface, index);
		if ( declared == null
				|| declared.isAssignableFrom(contextRootType)
				|| contextRootType.isAssignableFrom(declared) ) {
			return;
		}
		offenders.add("%s %s (its %s event type is %s, where this context's is %s)"
				.formatted(kind, name, role, declared.getName(), contextRootType.getName()));
	}

	@Override
	public C build ( ) {
		Class<?> returnType = contextType != null ? contextType : BoundedContext.class;

		if ( instance == null ) {
			throw new IllegalArgumentException("instance not set");
		}
		if (  name == null ) {
			throw new IllegalArgumentException("name not set");
		}
		if ( leadershipDistribution == LeadershipDistribution.BALANCED
				&& ( leadershipPriority < Integer.MIN_VALUE || leadershipPriority > Integer.MAX_VALUE ) ) {
			// the configured priority sits above a 32-bit weight per lease in the one long the storage
			// compares; a priority wider than an int would overflow into a different order
			throw new IllegalArgumentException(("leadership priority %d does not fit a balanced distribution, which needs it within the range "
					+ "of an int; choose a smaller priority or leadershipDistribution(FIRST_COME)").formatted(leadershipPriority));
		}

		logEventTypes("DOMAIN", domainEventRootType);
		logEventTypes("INBOUND", inboundEventRootType);
		logEventTypes("OUTBOUND", outboundEventRootType);

		// A context configured with shredding hands its codec to the store: it is what seals Shreddable
		// values on append, unseals them on read, and holds the keys that erase() destroys. A codec
		// left unset is not "no codec": the store then takes the one the storage was built with
		// (EventStorage.shreddingCodec(), what a storage builder's .shredding(...) configures), and
		// only a storage carrying none gives an unprotected store. A codec given here wins over the
		// storage's, so a context can still narrow what it reads (a restricted or withholding codec)
		// on a storage whose codec holds every key.
		// The observer is treated the same way: left unset, the store reports to the storage's own.
		EventStore.Builder storeBuilder = EventStore.on(eventStorage);
		if ( eventStoreObserver != null ) {
			storeBuilder.observer(eventStoreObserver);
		}
		if ( shreddingCodec != null ) {
			storeBuilder.shredding(shreddingCodec);
		}
		EventStore eventStore = storeBuilder.build();

		// Everything from here on belongs to a context that does not exist yet. A builder that throws
		// hands the caller nothing -- no context, so no terminate() and no shutdown hook -- so whatever
		// was constructed by then is unreachable and would never be released. This is not a hypothetical
		// path: the four registries reject a duplicate or anonymous component name from the middle of
		// the sequence below, and the modules built before the rejection have already subscribed their
		// processors to their streams, which the store holds until it is closed.
		List<LifecycleCapability> constructed = new ArrayList<>();
		try {
			return assemble(returnType, eventStore, constructed);
		} catch ( RuntimeException | Error failed ) {
			releasePartiallyBuilt(constructed, eventStore, failed);
			throw failed;
		}
	}

	/**
	 * Releases what a failed {@link #build()} had already constructed, attaching anything that goes
	 * wrong here to the failure being reported rather than replacing it: the caller needs to see why
	 * the build failed, not why the cleanup after it did.
	 */
	private static void releasePartiallyBuilt ( List<LifecycleCapability> constructed, EventStore eventStore, Throwable failure ) {
		for ( int i = constructed.size() - 1; i >= 0; i-- ) { // reverse order of construction
			try {
				constructed.get(i).terminate();
			} catch ( RuntimeException | Error cleanupFailed ) {
				failure.addSuppressed(cleanupFailed);
			}
		}
		try {
			// ours, built over the storage we were handed -- so it is ours to close, and closing it
			// releases the streams the processors above subscribed to. The storage stays open: it came
			// from outside and can back other contexts.
			eventStore.close();
		} catch ( RuntimeException | Error cleanupFailed ) {
			failure.addSuppressed(cleanupFailed);
		}
	}

	private C assemble ( Class<?> returnType, EventStore eventStore, List<LifecycleCapability> constructed ) {

		EventSource<String> readAllInStoreEventStream;
		EventStream domainEventStream;
		EventStream inboundEventStream;
		EventStream outboundEventStream;

		domainEventStream = legacyDomainEventRootType != null
			? eventStore.getEventStream(BoundedContextStreams.domain(name), domainEventRootType, legacyDomainEventRootType)
			: eventStore.getEventStream(BoundedContextStreams.domain(name), domainEventRootType);
		inboundEventStream = legacyInboundEventRootType != null
			? eventStore.getEventStream(BoundedContextStreams.inbound(name), inboundEventRootType, legacyInboundEventRootType)
			: eventStore.getEventStream(BoundedContextStreams.inbound(name), inboundEventRootType);
		outboundEventStream = legacyOutboundEventRootType != null
			? eventStore.getEventStream(BoundedContextStreams.outbound(name), outboundEventRootType, legacyOutboundEventRootType)
			: eventStore.getEventStream(BoundedContextStreams.outbound(name), outboundEventRootType);
		readAllInStoreEventStream = eventStore.getRawEventStream(EventStreamId.anyContext().anyPurpose());

		List<Slice<C>> deployedFeatureSlices = Collections.emptyList();
		List<Slice<C>> undeployedFeatureSlices = Collections.emptyList();

		if ( featuresSpecification.rootPackage() != null ) {
			deployedFeatureSlices =
			AnnotationBasedDiscoveryAndConfiguration.<Slice<C>>instantiateAndConfigure(
					FeatureSlice.class,
					featuresSpecification.rootPackage(),
					this::isSliceOfThisContext,
					featuresSpecification.filter(),
					slice -> {
							// Everything registered while this is set is attributed to this slice and to the
							// aspect being configured, which is how a slice can announce what it is made of,
							// and where each part of it runs, before it has done any work.
							configuringSlice = slice;
							try {
								if ( featuresSpecification.mustDeployCommands() ) {
									configure(Aspect.COMMAND, () -> slice.configureCommand(this));
								}
								if ( featuresSpecification.mustDeployQueries() ) {
									configure(Aspect.QUERY, () -> slice.configureQuery(this));
								}
								if ( featuresSpecification.mustDeployAutomations() ) {
									configure(Aspect.AUTOMATION, () -> slice.configureAutomation(this));
								}
								if ( featuresSpecification.mustDeployProjections() ) {
									configure(Aspect.PROJECTION, () -> slice.configureProjection(this));
								}
							} finally {
								configuringSlice = null;
							}
						});

			undeployedFeatureSlices =
			AnnotationBasedDiscoveryAndConfiguration.<Slice<C>>instantiateAndConfigure(
					FeatureSlice.class,
					featuresSpecification.rootPackage(),
					this::isSliceOfThisContext,
					featuresSpecification.filter().negate(),
					fs->{});
		} else {
			LOGGER.warn("no features rootPackage");
		}

		// Every registration has now happened -- the ones made directly on the builder and the ones the
		// feature slices just made -- and no module exists yet. That is the one point at which these
		// checks see everything they are about and cost nothing but the reading: run before the scan
		// they would miss whatever a slice registers, which is how components are normally registered
		// at all, and run from inside a module each would fail on its own kind, so a deployment with
		// three mistakes would learn about them one build at a time.
		rejectComponentsOfAnotherContextsEventTypes();
		rejectReadModelsWithoutAChosenMode();
		rejectLiveReadModelsThatCannotBeInstantiated();
		rejectEventuallyConsistentReadModelsThatCannotBeReadForward();
		rejectAutomationsWhoseTodoListIsNotProjectedHere();
		rejectAutomationsThatCannotBePartitioned();
		rejectPublishersOutsideTheAutomationAspect();
		rejectPublishersWhoseReadModelsAreNotLiveHere();
		rejectPoliciesOutsideTheAutomationAspect();
		rejectPoliciesWithoutTheirChoices();
		BusinessCapabilities businessCapabilities = capabilityDeclarations.build(
				contextType == null ? name : contextType.getSimpleName(),
				Stream.concat(deployedFeatureSlices.stream(), undeployedFeatureSlices.stream()).toList());

		// contained once, here, so no module has to: whatever the observer throws never reaches the work
		BoundedContextObserver observer = BoundedContextObserver.contained(this.observer);

		markPublicationReadModels();
		BoundedContextEventEmitter eventEmitter = new BoundedContextEventEmitter(boundedContextListener, instance, new SliceRegistry(deployedFeatureSlices, sliceMembers), name, observer);

		// the monitored ports were handed out as proxies while the slices were configured, reporting
		// nothing until now: from here on they report through the context's emitter and observer
		PortReporter portReporter = new PortReporter(name, eventEmitter, observer, null);
		boolean summarizingPorts = adapterRegistry.attach(portReporter);

		// how each of these is projected (every instance or a single leader) follows from the read
		// model's own storage class, see ReadModelModule.createProjectorProcessors. One instance registered
		// twice is one read model: a slice registers the read model its endpoints read from both
		// configureCommand and configureQuery, so it exists wherever either aspect runs, and an instance
		// running both makes both registrations. Two *different* instances under one name stay two, and
		// ProcessorNames refuses them, since they would share one bookmark.
		Map<ProjectedStream, Collection<ReadModel>> eventuallyConsistentReadModels = new EnumMap<>(ProjectedStream.class);
		Map<ProjectedStream, List<LiveModelSpecificationImpl>> liveModels = new EnumMap<>(ProjectedStream.class);
		for ( ProjectedStream stream : ProjectedStream.values() ) {
			eventuallyConsistentReadModels.put(stream, new ArrayList<>());
			liveModels.put(stream, new ArrayList<>());
		}
		for ( EventuallyConsistentReadModelSpecificationImpl spec : eventuallyConsistentReadModelSpecs ) {
			Collection<ReadModel> onItsStream = eventuallyConsistentReadModels.get(spec.stream());
			if ( onItsStream.stream().noneMatch(registered -> registered == spec.readModel()) ) {
				onItsStream.add(spec.readModel());
			}
		}
		for ( LiveModelSpecificationImpl spec : liveModelSpecs ) {
			liveModels.get(spec.stream()).add(spec);
		}

		// each module is recorded as soon as it exists, so a failure in the next one still finds it --
		// see releasePartiallyBuilt
		Collection<Translator> translators = translatorSpecs.stream().collect(Collectors.toCollection(ArrayList::new));
		InboundModule im = new InboundModule(name, inboundEventStream, translators, instance, observer, eventEmitter);
		constructed.add(im);

		Collection<Dispatcher> dispatchers = dispatcherSpecs.stream().collect(Collectors.toCollection(ArrayList::new));
		OutboundModule om = new OutboundModule(name, outboundEventStream, dispatchers, instance, observer, eventEmitter);
		constructed.add(om);

		AutomationModule am = new AutomationModule(name, domainEventStream, automations, instance, observer, eventEmitter, eventStorage::getLeases, automationLayoutWatchInterval());
		constructed.add(am);

		// one read model module per stream: each projects its own stream, keys its bookmarks under its own
		// processor type, and is addressed by an operator under its own processor kind
		ReadModelModule rmm = new ReadModelModule(name, ProjectedStream.DOMAIN, domainEventStream, readAllInStoreEventStream,
				liveModels.get(ProjectedStream.DOMAIN), eventuallyConsistentReadModels.get(ProjectedStream.DOMAIN), instance, observer, eventEmitter);
		constructed.add(rmm);
		ReadModelModule inboundRmm = new ReadModelModule(name, ProjectedStream.INBOUND, inboundEventStream, null,
				liveModels.get(ProjectedStream.INBOUND), eventuallyConsistentReadModels.get(ProjectedStream.INBOUND), instance, observer, eventEmitter);
		constructed.add(inboundRmm);
		ReadModelModule outboundRmm = new ReadModelModule(name, ProjectedStream.OUTBOUND, outboundEventStream, null,
				liveModels.get(ProjectedStream.OUTBOUND), eventuallyConsistentReadModels.get(ProjectedStream.OUTBOUND), instance, observer, eventEmitter);
		constructed.add(outboundRmm);
		DCBModule dcb = new DCBModule(name, instance, rmm, domainEventStream, observer, eventEmitter);
		constructed.add(dcb);

		Collection<Publisher> publishers = publisherSpecs.stream().map(PublisherRegistration::publisher).collect(Collectors.toCollection(ArrayList::new));
		PublisherModule pm = new PublisherModule(name, domainEventStream, outboundEventStream, rmm, publishers, instance, observer, eventEmitter);
		constructed.add(pm);

		List<PolicyRegistration> policies = policySpecs.stream().map(PolicySpecificationImpl::registration).toList();
		PolicyModule policyModule = new PolicyModule(name, domainEventStream, policies, instance, observer, eventEmitter);
		constructed.add(policyModule);

		AggregateModule aggregateModule = new AggregateModule(name, instance, aggregateSpecifications, domainEventStream, observer, eventEmitter);

		// one lease per leader-only processor, named by its ProcessorIdentification: an instance only
		// contends for the elements it has deployed, so heterogeneous deployments elect per element.
		// The owner is Instance.process() -- fresh per JVM run, so a restarted process is a new
		// contender and its predecessor's leases expire instead of being confusingly renewed.
		List<LeaderElector.Electable> electables = new ArrayList<>();
		im.leaderOnlyProcessors().forEach(p -> electables.add(new LeaderElector.Electable(((ProjectorProcessor<?>) p).identification(), (ProjectorProcessor<?>) p)));
		om.leaderOnlyProcessors().forEach(p -> electables.add(new LeaderElector.Electable(((ProjectorProcessor<?>) p).identification(), (ProjectorProcessor<?>) p)));
		pm.leaderOnlyProcessors().forEach(p -> electables.add(new LeaderElector.Electable(((ProjectorProcessor<?>) p).identification(), (ProjectorProcessor<?>) p)));
		policyModule.leaderOnlyProcessors().forEach(p -> electables.add(new LeaderElector.Electable(((ProjectorProcessor<?>) p).identification(), (ProjectorProcessor<?>) p)));
		am.leaderOnlyProcessors().forEach(p -> electables.add(new LeaderElector.Electable(((AutomationProcessor<?,?>) p).identification(), (AutomationProcessor<?,?>) p)));
		for ( ReadModelModule<?> module : List.<ReadModelModule<?>>of(rmm, inboundRmm, outboundRmm) ) {
			module.leaderOnlyProcessors().forEach(p -> electables.add(new LeaderElector.Electable(((ProjectorProcessor<?>) p).identification(), (ProjectorProcessor<?>) p)));
		}
		LeaderElector leaderElector = new LeaderElector(name, eventStorage, instance.process(),
				LeaderElector.Distribution.of(leadershipDistribution, instance, leadershipPriority, leadershipStartupHoldBack),
				leadershipHeartbeat, leadershipTtl, electables, eventEmitter);

		// the operator's channel in, if one was given: subscribed by start(), released by terminate()
		ManagementModule managementModule = managementInstructions == null
				? null
				: new ManagementModule(name, instance, managementInstructions, eventEmitter);

		Map<ProcessorKind, Supplier<List<ProcessorStatus>>> processorStatuses = new EnumMap<>(ProcessorKind.class);
		processorStatuses.put(ProcessorKind.READ_MODEL, rmm::processorStatuses);
		processorStatuses.put(ProcessorKind.INBOUND_READ_MODEL, inboundRmm::processorStatuses);
		processorStatuses.put(ProcessorKind.OUTBOUND_READ_MODEL, outboundRmm::processorStatuses);
		processorStatuses.put(ProcessorKind.TRANSLATOR, im::processorStatuses);
		processorStatuses.put(ProcessorKind.DISPATCHER, om::processorStatuses);
		processorStatuses.put(ProcessorKind.PUBLISHER, pm::processorStatuses);
		processorStatuses.put(ProcessorKind.POLICY, policyModule::processorStatuses);
		Map<ProcessorKind, Supplier<List<ProjectorProcessorAdmin.LagTarget>>> lagTargets = new EnumMap<>(ProcessorKind.class);
		lagTargets.put(ProcessorKind.READ_MODEL, rmm::lagTargets);
		lagTargets.put(ProcessorKind.INBOUND_READ_MODEL, inboundRmm::lagTargets);
		lagTargets.put(ProcessorKind.OUTBOUND_READ_MODEL, outboundRmm::lagTargets);
		lagTargets.put(ProcessorKind.TRANSLATOR, im::lagTargets);
		lagTargets.put(ProcessorKind.DISPATCHER, om::lagTargets);
		lagTargets.put(ProcessorKind.PUBLISHER, pm::lagTargets);
		lagTargets.put(ProcessorKind.POLICY, policyModule::lagTargets);
		HealthReporter healthReporter = new HealthReporter(name, eventStorage, processorLagTolerance, processorStatuses, lagTargets,
				am::automations, () -> inMemoryReadModelsProjected(rmm, inboundRmm, outboundRmm), leaderElector::leadership,
				eventEmitter.enabled(), eventEmitter::consecutiveListenerFailures);

		BoundedContextImpl bc =
				new BoundedContextImpl(name, deployedFeatureSlices, undeployedFeatureSlices,
						featuresSpecification.mustDeployCommands(),
						featuresSpecification.mustDeployQueries(),
						featuresSpecification.mustDeployAutomations(),
						featuresSpecification.mustDeployProjections(),
						eventStore,
						domainEventStream, inboundEventStream, outboundEventStream, eventEmitter, dcb, aggregateModule, rmm, inboundRmm, outboundRmm, am, im, om, pm, policyModule, leaderElector, managementModule, instance, observer, adapterRegistry, portReporter, summarizingPorts, List.copyOf(businessRules.values()), businessCapabilities, healthReporter,
						new BoundedContextEvent.ShreddableValueSettings(
								shreddingCodec != null || eventStorage.shreddingCodec().isPresent(),
								eventStorage.shreddableValuePlacement().name()),
						applicationVersion);

		// From here the context owns the modules, and it is the only thing that can release them
		// completely: its constructor registered a JVM shutdown hook holding it, which only its own
		// terminate() deregisters. So a failure in the little that is left must go through the context
		// rather than through the modules directly.
		constructed.clear();
		constructed.add(bc);

		// this is only possible after creation
		am.setCapabilitiesDelegate(bc);
		im.setCapabilitiesDelegate(bc);
		policyModule.setCapabilitiesDelegate(bc);
		if ( managementModule != null ) {
			managementModule.attach(bc);
		}

		C result;
		if ( returnType.isInterface()) {
			result = proxy(bc, returnType);
		} else {
			result = (C)bc;
		}
		bc.setSelfReference((BoundedContext<?,?,?>) result);
		return result;
	}

	public static <T> T proxy ( BoundedContextImpl<?,?,?> boundedContext, Class<?> interfaceClass ) {
		return (T) Proxy.newProxyInstance(Thread.currentThread().getContextClassLoader(), new Class[] {interfaceClass}, new InvocationHandler() {
			@Override
			public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
				try {
					return method.invoke(boundedContext, args);
				} catch (InvocationTargetException e) {
					// unwrap the reflective wrapper so callers see the real exception (e.g. an
					// OptimisticLockingException they can catch and retry) instead of having it
					// re-wrapped by the proxy as an UndeclaredThrowableException
					throw e.getCause();
				}
			}
		});
	}

	public class LiveModelSpecificationImpl implements LiveModelSpecification<C>, LiveModelSpecificationAccessor {

		private BoundedContextBuilder<C> builder;
		private Class<? extends ReadModel<?>> readModelClass;
		private final ProjectedStream stream;
		private LiveModelSnapshotSpecificationImpl snapshotSpecification;
		// whether the caller has said how this read model is projected -- see rejectReadModelsWithoutAChosenMode
		private boolean modeChosen;

		public LiveModelSpecificationImpl ( BoundedContextBuilder<C> builder, Class<? extends ReadModel<?>> readModelClass, ProjectedStream stream ) {
			this.builder = builder;
			this.readModelClass = readModelClass;
			this.stream = stream;
		}

		public ProjectedStream stream ( ) {
			return stream;
		}

		@Override
		public BoundedContextBuilder<C> live ( ) {
			this.modeChosen = true;
			return builder;
		}

		@Override
		public BoundedContextBuilder<C> eventuallyConsistent ( ) {
			throw new IllegalArgumentException("LIVE read model - cannot be updated EVENTUALLY CONSISTENT");
		}

		public boolean modeChosen ( ) {
			return modeChosen;
		}

		@Override
		public <SNAPSHOT_TYPE> LiveModelSnapshotSpecification<C> snapshots (
				SnapshotStorage<SNAPSHOT_TYPE> snapshotStorage ) {
			if ( snapshotStorage == null ) {
				throw new IllegalArgumentException("snapshotStorage can not be null");
			}
			// Both answer the same question -- where does this projection start -- and there is no
			// sensible precedence between them: a snapshot store and the read model's own base would
			// each be a complete answer, silently disagreeing about how much history was skipped.
			if ( SeededReadModel.class.isAssignableFrom(readModelClass) ) {
				throw new IllegalArgumentException(("%s is a SeededReadModel and loads its own base, so it cannot also be "
						+ "registered with snapshots(): pick one of the two")
						.formatted(readModelClass.getSimpleName()));
			}
			// asking for snapshots is itself a statement that this read model is projected per read
			this.modeChosen = true;
			this.snapshotSpecification = new LiveModelSnapshotSpecificationImpl(builder, snapshotStorage);
			return snapshotSpecification;
		}

		public Class<? extends ReadModel<?>> readModelClass ( ) {
			return readModelClass;
		}

		public SnapshotStorage<Object> snapshotStorage ( ) {
			return snapshotSpecification == null ? null : (SnapshotStorage<Object>) snapshotSpecification.snapshotStorage();
		}

		public boolean readSnapshots ( ) {
			return snapshotSpecification != null && snapshotSpecification.readAndOrWrite().mustRead();
		}

		public boolean writeSnapshots ( ) {
			return snapshotSpecification != null && snapshotSpecification.readAndOrWrite().mustWrite();
		}

		public int snapshotEventCountThreshold ( ) {
			return snapshotSpecification == null ? 0 : snapshotSpecification.eventCountThreshold();
		}

	}

	public class EventuallyConsistentReadModelSpecificationImpl implements EventuallyConsistentReadModelSpecification<C> {

		private BoundedContextBuilder<C> builder;
		private ReadModel<?> readModel;
		private final ProjectedStream stream;
		// whether the caller has said how this read model is projected -- see rejectReadModelsWithoutAChosenMode
		private boolean modeChosen;

		public EventuallyConsistentReadModelSpecificationImpl ( BoundedContextBuilder<C> builder, ReadModel<?> readModel, ProjectedStream stream ) {
			this.builder = builder;
			this.readModel= readModel;
			this.stream = stream;
		}

		public ProjectedStream stream ( ) {
			return stream;
		}

		@Override
		public BoundedContextBuilder<C> live ( ) {
			throw new IllegalArgumentException("state-based readmodel - cannot be live rendered");
		}

		@Override
		public BoundedContextBuilder<C> eventuallyConsistent ( ) {
			this.modeChosen = true;
			return builder;
		}

		public boolean modeChosen ( ) {
			return modeChosen;
		}

		public ReadModel<?> readModel ( ) {
			return readModel;
		}

	}

	private static void logEventTypes ( String type, Class<?> rootEventClass ) {
		LOGGER.info(type + " EVENTS:");
		Class<?>[] eventClasses = (rootEventClass == null ) ? null: rootEventClass.getPermittedSubclasses();
		if ( eventClasses != null ) {
			Arrays.stream(eventClasses).map(ec->"EventType '%s' (%s)".formatted(ec.getSimpleName(), ec.getTypeName())).forEach(LOGGER::info);
		} else {
			LOGGER.info("N/A");
		}
	}

	private class AdapterBindingImpl implements AdapterBinding<C> {

		private final Object adapter;
		private PortMonitoring monitoring;

		AdapterBindingImpl(Object adapter) {
			this.adapter = adapter;
		}

		@Override
		public AdapterBinding<C> monitored(PortMonitoring monitoring) {
			if (monitoring == null) {
				throw new IllegalArgumentException("monitoring must not be null; leave monitored() out to bind the adapter unmonitored");
			}
			this.monitoring = monitoring;
			return this;
		}

		@Override
		public <T> BoundedContextBuilder<C> forPort(Class<T> portType) {
			adapterRegistry.register(adapter, portType, AdapterRegistry.DEFAULT_QUALIFICATION, monitoring);
			return BoundedContextBuilderImpl.this;
		}

		@Override
		public <T> BoundedContextBuilder<C> forPort(Class<T> portType, String qualification) {
			if (qualification == null) {
				throw new IllegalArgumentException("qualification must not be null");
			}
			adapterRegistry.register(adapter, portType, qualification, monitoring);
			return BoundedContextBuilderImpl.this;
		}
	}

}
