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
package org.sliceworkz.eventmodeling.boundedcontext;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.sliceworkz.eventmodeling.capabilities.BusinessCapability;
import org.sliceworkz.eventmodeling.automation.AutomationStatus;
import org.sliceworkz.eventmodeling.ports.Consumption;
import org.sliceworkz.eventmodeling.ports.PortCaller;
import org.sliceworkz.eventmodeling.rules.BusinessRule;
import org.sliceworkz.eventmodeling.rules.RuleJudgement;
import org.sliceworkz.eventmodeling.slices.Aspect;
import org.sliceworkz.eventmodeling.slices.SliceType;
import org.sliceworkz.eventstore.events.EventReference;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;

/**
 * Events emitted by the kernel of a bounded context describing what happens inside it:
 * its lifecycle as well as the work it performs (commands executed, read models projected,
 * aggregates loaded, ...).
 * <p>
 * These events are observed through a {@link BoundedContextListener} registered on the
 * {@link BoundedContextBuilder}. The listener decides what to do with them (append to an
 * event stream, log, forward to a monitoring system, ...). When no listener is registered
 * no events are produced and there is no overhead.
 *
 * <h2>Reading back what an older version wrote</h2>
 * A listener that persists these events produces a stream that outlives the framework version that
 * wrote it, and that is typically read by a different process (a monitoring dashboard) running a
 * version of its own. These records therefore evolve: {@code BoundedContextStarted} used to carry the
 * feature slice inventory that {@link BoundedContextStarting} carries now.
 * <p>
 * {@code @JsonIgnoreProperties(ignoreUnknown = true)} - inherited by every record below - makes a
 * stored event whose payload has properties these records no longer declare deserialize instead of
 * being rejected by the event store's (deliberately strict) deserializer; the dropped properties are
 * ignored and a property added since reads as null. Only the payload shape is covered: an event type
 * added after the reader was built still has no record to bind to, and fails.
 * <p>
 * A property added as a <em>primitive</em> needs one thing more: null cannot bind onto it, so the
 * stored event would be rejected despite the annotation above. Such a component carries
 * {@code @JsonSetter(nulls = Nulls.AS_EMPTY)} to read as its zero value instead — see
 * {@link BoundedContextStarted#startupDurationMicros()}. Prefer a boxed type where "absent" and "zero"
 * mean different things to a reader.
 * <p>
 * The value records nested in these events ({@link Metrics}, {@link Failure}, {@link FeatureSlice},
 * {@link SliceMember}, {@link PortBinding}, and {@link PortCaller}, {@link AutomationStatus} and
 * {@link ProcessorStatus} from their own packages) do not implement this interface, so the annotation does not
 * reach them through inheritance: each carries it itself, since a property a nested record does not
 * know fails the whole event exactly as one on the event itself would.
 *
 * <h2>Durations</h2>
 * Every duration these events carry is a {@code long} in microseconds, measured on a monotonic clock
 * ({@link System#nanoTime()}), and named for its unit ({@code durationMicros}, {@code totalMicros},
 * {@code startupDurationMicros}). One unit for commands, decision models, read models, automations and
 * port calls alike is what lets a reader compare them directly: a port call nested in a command is
 * never reported longer than the command that made it, and a sub-millisecond command does not read as
 * taking no time at all.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public sealed interface BoundedContextEvent {

	/**
	 * Emitted when a bounded context begins starting up, before its modules are started. It announces
	 * what is being started: the feature slices that are deployed and the ones that are not, and which
	 * {@link Aspect}s of them this deployment runs.
	 * <p>
	 * The two are separate axes. The slice sets say <em>which</em> slices this instance carries; the
	 * aspects say <em>which parts</em> of them it runs, so a component of a deployed slice still only
	 * runs here when its aspect is among these. {@code aspects} is {@code null} on an event written
	 * before deployments announced them - meaning unknown, not "none".
	 * <p>
	 * {@code businessRules} is the context's rulebook as it was declared on the builder
	 * ({@code BoundedContextBuilder.businessRules(...)}): every behavioral rule with its statement and the
	 * enforcement level in force for this deployment. It is the only place a rule that was never violated,
	 * and a rule's statement, can be read from outside the code — the events carry only the ids of the rules
	 * they were exceptions to. {@code null} on an event written before contexts announced a rulebook; empty
	 * for a context that declared none.
	 * <p>
	 * {@code ports} is every adapter bound to a port on the builder, monitored or not, with the feature
	 * slices that asked for it while being configured — the inventory of what this deployment depends on,
	 * announced before any call is made. {@code null} on an event written before contexts announced it.
	 * <p>
	 * {@code shreddableValues} is how this instance writes {@code Shreddable} values: whether its store
	 * seals them at all, and where it keeps their ciphertext. It is what a reader learns of
	 * the setting from the deployment itself, rather than from a storage it built over the same database
	 * with settings of its own. {@code null} on an event written before contexts announced it.
	 * <p>
	 * {@code applicationVersion} is the version of the application this instance runs the context in, as
	 * the builder was given it ({@code BoundedContextBuilder.applicationVersion}): the framework cannot know
	 * it, so it is announced only when the application says it. {@code null} when it did not, and on an
	 * event written before contexts announced it.
	 * <p>
	 * The context is not usable yet at this point. What happens between this event and the
	 * {@link BoundedContextStarted} that follows it is the startup work — most notably projecting the
	 * ephemeral read models, which {@code start()} waits for.
	 */
	record BoundedContextStarting (
			String boundedContext,
			String logical,
			String physical,
			String process,
			Set<FeatureSlice> enabledFeatures,
			Set<FeatureSlice> disabledFeatures,
			Set<Aspect> aspects,
			List<BusinessRule> businessRules,
			List<PortBinding> ports,
			ShreddableValueSettings shreddableValues,
			String applicationVersion,
			List<BusinessCapability> businessCapabilities ) implements BoundedContextEvent {

		public BoundedContextStarting {
			// null is kept, and means "written before a deployment announced its aspects" - which is not
			// the same as an instance that runs none of them, so it must not be normalized away.
			aspects = aspects == null ? null : Set.copyOf(aspects);
			// the same for the rulebook: null is an event written before contexts declared one
			businessRules = businessRules == null ? null : List.copyOf(businessRules);
			// and for the ports: null is an event written before contexts announced their bindings
			ports = ports == null ? null : List.copyOf(ports);
			// and for what the slices offer outside: null is an event written before slices could say so
			businessCapabilities = businessCapabilities == null ? null : List.copyOf(businessCapabilities);
		}

		public BoundedContextStarting ( String boundedContext, String logical, String physical, String process,
				Set<FeatureSlice> enabledFeatures, Set<FeatureSlice> disabledFeatures, Set<Aspect> aspects,
				List<BusinessRule> businessRules, List<PortBinding> ports, ShreddableValueSettings shreddableValues, String applicationVersion ) {
			this(boundedContext, logical, physical, process, enabledFeatures, disabledFeatures, aspects, businessRules, ports, shreddableValues, applicationVersion, null);
		}

		public BoundedContextStarting ( String boundedContext, String logical, String physical, String process,
				Set<FeatureSlice> enabledFeatures, Set<FeatureSlice> disabledFeatures, Set<Aspect> aspects,
				List<BusinessRule> businessRules, List<PortBinding> ports, ShreddableValueSettings shreddableValues ) {
			this(boundedContext, logical, physical, process, enabledFeatures, disabledFeatures, aspects, businessRules, ports, shreddableValues, null);
		}

		public BoundedContextStarting ( String boundedContext, String logical, String physical, String process,
				Set<FeatureSlice> enabledFeatures, Set<FeatureSlice> disabledFeatures, Set<Aspect> aspects,
				List<BusinessRule> businessRules, List<PortBinding> ports ) {
			this(boundedContext, logical, physical, process, enabledFeatures, disabledFeatures, aspects, businessRules, ports, null, null);
		}

		public BoundedContextStarting ( String boundedContext, String logical, String physical, String process,
				Set<FeatureSlice> enabledFeatures, Set<FeatureSlice> disabledFeatures, Set<Aspect> aspects,
				List<BusinessRule> businessRules ) {
			this(boundedContext, logical, physical, process, enabledFeatures, disabledFeatures, aspects, businessRules, null, null, null);
		}

		public BoundedContextStarting ( String boundedContext, String logical, String physical, String process,
				Set<FeatureSlice> enabledFeatures, Set<FeatureSlice> disabledFeatures, Set<Aspect> aspects ) {
			this(boundedContext, logical, physical, process, enabledFeatures, disabledFeatures, aspects, null, null, null, null);
		}
	}

	/**
	 * Emitted when a bounded context has started: its modules are running and its ephemeral read
	 * models have been projected, so it is effectively available.
	 * <p>
	 * {@code startupDurationMicros} is the time spent in {@code start()}, in microseconds, i.e. the delay
	 * between the preceding {@link BoundedContextStarting} and this event. Note that startup
	 * continues (with a warning) when an ephemeral read model does not finish projecting within its
	 * timeout, so a large duration paired with such a warning means the context came up before all of
	 * its read models were complete.
	 * <p>
	 * {@code @JsonSetter(nulls = AS_EMPTY)} is what makes it read as {@code 0} on an event stored
	 * before this property existed. Without it such an event fails to deserialize altogether: an
	 * absent property binds as null, and the store's deserializer cannot map null onto a primitive.
	 * Note that the {@code 0} it then reads is indistinguishable from a startup that really took no
	 * measurable time — pair it with the presence of a {@link BoundedContextStarting} to tell a
	 * pre-split event apart from a fast one.
	 */
	record BoundedContextStarted (
			String boundedContext,
			String logical,
			String physical,
			String process,
			@JsonSetter(nulls = Nulls.AS_EMPTY) long startupDurationMicros ) implements BoundedContextEvent { }

	/**
	 * Emitted when a bounded context begins shutting down, before its modules are stopped (while the
	 * context and its listener are still fully operational).
	 * <p>
	 * {@code restartable} tells the two ways a context goes down apart. {@code true} is {@code stop()} -
	 * in code, or by an operator's {@code StopBoundedContext} instruction: the context is taken out of
	 * service while its process lives on, still listening for the instruction to start again, and a
	 * {@code BoundedContextStarting} follows if it is. {@code false} is {@code terminate()}, which a JVM
	 * shutdown hook does when the process goes away: nothing of this context runs here again. An event
	 * stored before the property existed reads as {@code false}, which is what it then meant: only a
	 * termination reported anything.
	 */
	record BoundedContextStopping (
			String boundedContext,
			String logical,
			String physical,
			String process,
			@JsonSetter(nulls = Nulls.AS_EMPTY) boolean restartable ) implements BoundedContextEvent {

		/** A termination: the context goes away with its process. */
		public BoundedContextStopping ( String boundedContext, String logical, String physical, String process ) {
			this(boundedContext, logical, physical, process, false);
		}
	}

	/**
	 * Emitted when a bounded context has shut down: its modules and processor threads have stopped.
	 * {@code restartable} as on {@link BoundedContextStopping}: {@code true} when it was stopped and may be
	 * started again on this process, {@code false} when it was terminated.
	 */
	record BoundedContextStopped (
			String boundedContext,
			String logical,
			String physical,
			String process,
			@JsonSetter(nulls = Nulls.AS_EMPTY) boolean restartable ) implements BoundedContextEvent {

		/** A termination: the context went away with its process. */
		public BoundedContextStopped ( String boundedContext, String logical, String physical, String process ) {
			this(boundedContext, logical, physical, process, false);
		}
	}

	/**
	 * Emitted after a command has been executed successfully and its events persisted.
	 * <p>
	 * The other outcomes are reported separately, one event each: a business rule saying no produces a
	 * {@link CommandRejected}, an optimistic-locking conflict on append a
	 * {@link CommandFailedOnOptimisticLocking}, and any other exception a {@link CommandFailed}.
	 * <p>
	 * {@code slice} identifies the feature slice the command belongs to (resolved by package
	 * convention) and is {@code null} when the command is not located within a known slice package.
	 */
	record CommandExecuted ( String boundedContext, String command, List<EventReference> raisedEvents, Metrics metrics, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when a command execution failed because of an optimistic-locking conflict on append:
	 * relevant events were appended concurrently after the command made its decision. This is an
	 * expected, retryable outcome of the Dynamic Consistency Boundary (DCB) pattern under contention,
	 * not a defect, which is why it is reported separately from {@link CommandFailed}.
	 * <p>
	 * {@code expectedLastEvent} is the reference the command expected to still be the last relevant
	 * event when it appended; it is {@code null} when the command expected an empty stream (no matching
	 * events) but found some. The exception is rethrown to the caller after this event is emitted.
	 * <p>
	 * {@code slice} identifies the feature slice the command belongs to (resolved by package
	 * convention) and is {@code null} when the command is not located within a known slice package.
	 */
	record CommandFailedOnOptimisticLocking ( String boundedContext, String command, EventReference expectedLastEvent, Metrics metrics, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when a command was rejected by a business rule: the command threw a
	 * {@link org.sliceworkz.eventmodeling.commands.BusinessException} after reading its decision
	 * models, because history says no — insufficient balance, a closed period, a name already taken.
	 * Nothing was stored, and the exception is rethrown to the caller after this event is emitted.
	 * <p>
	 * A rejection is an expected outcome of a command, not a defect, which is why it is reported
	 * separately from {@link CommandFailed} and carries no {@link Failure}: {@code reason} is the
	 * message the rule was rejected with, and that is the whole account of it. There is no exception
	 * type and no stack trace, since the type is always the business exception and the trace would
	 * only say where in the command the rule sits. The alternative — one {@code CommandFailed} for
	 * the rejection and the bug alike — loses because a listener persisting the events then writes
	 * a stack trace into the store for every customer with insufficient funds, and a dashboard
	 * cannot alert on failures without alerting on rejections too. The exception type is what a
	 * command author uses to tell the two apart in a catch block; this event is the same distinction
	 * in the observability record. Chart rejections by {@code command} and {@code reason}; alert on
	 * {@link CommandFailed}.
	 * <p>
	 * The rejection is recognised by the exception the command itself threw. A business exception
	 * thrown from inside a decision model's {@code when} arrives wrapped by the projector and is
	 * reported as a {@link CommandFailed}, which is right: a rule judged while history is read is a
	 * rule in the wrong place (the read path accepts, the write path validates), and a failure with
	 * a stack trace is what says so.
	 * <p>
	 * The decision-model reads that happened before the rejection are still reported as
	 * {@link DecisionModelProjected} events, as they are for every other outcome.
	 * <p>
	 * {@code slice} identifies the feature slice the command belongs to (resolved by package
	 * convention) and is {@code null} when the command is not located within a known slice package.
	 * <p>
	 * {@code ruleJudgements} is the kernel's judgement of every business rule the execution violated when
	 * it was rejected on those rules (a {@link org.sliceworkz.eventmodeling.rules.RuleViolationException}):
	 * which rule, at which level, what the command said and the verdict — {@code BLOCKS} with the reason an
	 * override was refused, or {@code OVERRIDE_REQUIRED} for one nobody asked for. It is what an auditor
	 * reads to see who tried to go past a rule, without parsing {@code reason}. Empty for a rejection the
	 * command threw itself, and on an event stored before the component existed. Explanations are in it only
	 * where the actor gave one, which is free text: a listener persisting these events stores it.
	 * <p>
	 * {@code businessMessage} is {@code reason} as a front end words it, the code and arguments of the
	 * {@link org.sliceworkz.eventmodeling.commands.BusinessMessage} the command was rejected with; {@code null}
	 * for a rejection on the rules (the judgements carry theirs) and on an event stored before the component
	 * existed. This event is kept where nothing can be erased, so the kernel reports {@code reason},
	 * {@code businessMessage} and the judgements' messages without their personal data: a personal argument
	 * is {@linkplain org.sliceworkz.eventmodeling.commands.BusinessMessage.Argument.Omitted omitted}, naming
	 * only its subject.
	 */
	record CommandRejected ( String boundedContext, String command, String reason, Metrics metrics, FeatureSlice slice,
			@JsonSetter(nulls = Nulls.AS_EMPTY) List<RuleJudgement> ruleJudgements,
			org.sliceworkz.eventmodeling.commands.BusinessMessage businessMessage ) implements BoundedContextEvent {

		public CommandRejected {
			ruleJudgements = ( ruleJudgements == null ) ? List.of() : List.copyOf(ruleJudgements);
		}

		/**
		 * A rejection whose reason is plain text.
		 */
		public CommandRejected ( String boundedContext, String command, String reason, Metrics metrics, FeatureSlice slice,
				List<RuleJudgement> ruleJudgements ) {
			this(boundedContext, command, reason, metrics, slice, ruleJudgements, null);
		}

		/**
		 * A rejection that no business rule with an enforcement level made: the command threw a
		 * {@link org.sliceworkz.eventmodeling.commands.BusinessException} of its own.
		 */
		public CommandRejected ( String boundedContext, String command, String reason, Metrics metrics, FeatureSlice slice ) {
			this(boundedContext, command, reason, metrics, slice, List.of(), null);
		}
	}

	/**
	 * Emitted when a command execution failed with an exception other than a business rejection
	 * ({@link CommandRejected}) or an optimistic-locking conflict
	 * ({@link CommandFailedOnOptimisticLocking}): a malformed request, an infrastructure failure, a
	 * bug. The exception is rethrown to the caller after this event is emitted.
	 * <p>
	 * {@code failure} captures the exception in a serialization-friendly form (type, message and
	 * rendered stack trace) so a listener can persist or forward it. This is the one command outcome
	 * that carries a stack trace, because it is the one an operator has to look into; a listener
	 * persisting it therefore stores a trace per failure, which is affordable exactly because
	 * rejections and conflicts do not land here.
	 * <p>
	 * {@code slice} identifies the feature slice the command belongs to (resolved by package
	 * convention) and is {@code null} when the command is not located within a known slice package.
	 */
	record CommandFailed ( String boundedContext, String command, Failure failure, Metrics metrics, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted for each decision model projected while executing a command, before the
	 * {@link CommandExecuted} event of that command.
	 * <p>
	 * {@code metrics.eventsStreamed()} is the total number of events streamed across all of the
	 * command's decision-model projections (the unified/merged read), so it is identical on every
	 * {@code DecisionModelProjected} of a single command execution; {@code metrics.eventsHandled()}
	 * is the number of those events handled by (i.e. relevant to) this particular decision model.
	 * <p>
	 * {@code slice} identifies the originating feature slice (resolved by package convention) and is
	 * {@code null} when the decision model is not located within a known slice package.
	 */
	record DecisionModelProjected ( String boundedContext, String decisionModel, Metrics metrics, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted after a live (on-demand) model has been projected.
	 * <p>
	 * {@code seededAt} is the position the projection started from — the base a
	 * {@link org.sliceworkz.eventmodeling.readmodels.SeededReadModel} loaded, or a snapshot's last
	 * event — and is {@code null} for the full replay an ordinary live model does. It is here because
	 * a seed that returns empty by mistake produces a correct answer at the cost of the whole event
	 * history, which is otherwise visible only as a read that is unaccountably slow: a
	 * {@code LiveModelProjected} carrying no {@code seededAt} for a read model that is supposed to
	 * have one says so directly, and {@code metrics.eventsStreamed()} says what it cost.
	 *
	 * @param boundedContext the context the read model belongs to
	 * @param readModel the read model's name
	 * @param metrics what the projection cost, {@code eventsStreamed} included
	 * @param seededAt the position the projection started from, or {@code null} for a full replay
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 * <p>
	 * {@code stream} is the stream the read model is projected from, as {@link BoundedContextStreams} names its
	 * purpose: {@code inbound} or {@code outbound} for a read model registered on {@code builder.inbound()} or
	 * {@code builder.outbound()}, {@code null} for the domain stream — and on an event stored before it existed,
	 * which meant the domain stream.
	 */
	record LiveModelProjected ( String boundedContext, String readModel, Metrics metrics, EventReference seededAt, FeatureSlice slice, String stream ) implements BoundedContextEvent {

		/** A live read model over the domain stream. */
		public LiveModelProjected ( String boundedContext, String readModel, Metrics metrics, EventReference seededAt, FeatureSlice slice ) {
			this(boundedContext, readModel, metrics, seededAt, slice, null);
		}
	}

	/**
	 * Emitted after an aggregate has been loaded from its event stream.
	 * <p>
	 * {@code slice} identifies the originating feature slice (resolved by package convention) and is
	 * {@code null} when the aggregate is not defined within a known slice package.
	 */
	record AggregateLoaded ( String boundedContext, String aggregate, Metrics metrics, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted after a batch of events has been applied to an eventually consistent read model.
	 * <p>
	 * <strong>Only when the catch-up handled something.</strong> A projector that finds nothing of
	 * interest emits nothing, so silence here means "caught up" at least as often as it means anything
	 * else, and never means the projector is gone — {@link ReadModelProjectorStarted} and
	 * {@link ReadModelProjectorStopped} are the pair that answers that.
	 * <p>
	 * {@code slice} identifies the originating feature slice (resolved by package convention) and may
	 * be {@code null}.
	 * <p>
	 * {@code stream} is the stream the read model is projected from, as {@link BoundedContextStreams} names its
	 * purpose: {@code inbound} or {@code outbound} for a read model registered on {@code builder.inbound()} or
	 * {@code builder.outbound()}, {@code null} for the domain stream — and on an event stored before it existed,
	 * which meant the domain stream.
	 */
	record EventuallyConsistentReadModelUpdated ( String boundedContext, String readModel, String readModelType, Metrics metrics, FeatureSlice slice, String stream ) implements BoundedContextEvent {

		/** A read model over the domain stream. */
		public EventuallyConsistentReadModelUpdated ( String boundedContext, String readModel, String readModelType, Metrics metrics, FeatureSlice slice ) {
			this(boundedContext, readModel, readModelType, metrics, slice, null);
		}
	}

	/**
	 * Emitted when the projector of an eventually consistent read model starts: once per read model
	 * when the bounded context starts, on every instance that runs that projector.
	 * <p>
	 * Emitted on the ordinary path and not only on the interesting one, for the same reason
	 * {@link AutomationStarted} is: {@link EventuallyConsistentReadModelUpdated} is raised only by a
	 * catch-up that handled something, so a read model whose stream holds nothing for it would announce
	 * nothing at all and be indistinguishable from one that is not deployed.
	 * <p>
	 * It is also the only event that says where a read model keeps its state before it has projected
	 * anything. The slice inventory on {@link BoundedContextStarting} declares a read model's name and
	 * the aspect it was registered in, but not its storage class — which is what decides whether every
	 * instance projects its own copy or a single elected leader projects for the deployment.
	 * <p>
	 * A {@code shared} read model's projector is started on every instance that deploys it and then
	 * stands by until it wins the lease, so this event does not say the read model is being projected
	 * <em>here</em>; {@link LeadershipAcquired} does.
	 *
	 * @param boundedContext the context the read model belongs to
	 * @param readModel the read model's name, the same one its bookmark and metric tags use
	 * @param readModelType where the read model keeps its state: {@code ephemeral}, {@code local} or
	 *        {@code shared}, as on {@link EventuallyConsistentReadModelUpdated}
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 * <p>
	 * {@code stream} is the stream the read model is projected from, as {@link BoundedContextStreams} names its
	 * purpose: {@code inbound} or {@code outbound} for a read model registered on {@code builder.inbound()} or
	 * {@code builder.outbound()}, {@code null} for the domain stream — and on an event stored before it existed,
	 * which meant the domain stream.
	 */
	record ReadModelProjectorStarted ( String boundedContext, String readModel, String readModelType, FeatureSlice slice, String stream,
			CacheSettings cache ) implements BoundedContextEvent {

		/** A read model over the domain stream. */
		public ReadModelProjectorStarted ( String boundedContext, String readModel, String readModelType, FeatureSlice slice ) {
			this(boundedContext, readModel, readModelType, slice, null, null);
		}

		/** A read model that is no {@code CachingReadModel}. */
		public ReadModelProjectorStarted ( String boundedContext, String readModel, String readModelType, FeatureSlice slice, String stream ) {
			this(boundedContext, readModel, readModelType, slice, stream, null);
		}
	}

	/**
	 * How a {@code CachingReadModel} is sized, on {@link ReadModelProjectorStarted#cache()}: what says, before it
	 * has been read once, that a read model holds only the keys being read, and how many. {@code null} on that
	 * event for every other read model, and on one stored before it existed.
	 *
	 * @param maxEntries the most keys it holds
	 * @param expireAfterAccessMillis how long a key is held without being read, {@code null} for no expiry
	 * @param reportEveryMillis the length of the windows its {@link CachedReadModelSummarized} cover
	 * @param reportsEachRead whether every read is also reported as a {@link CachedReadModelRead}; {@code false}
	 *        on an event stored before it existed
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	record CacheSettings ( int maxEntries, Long expireAfterAccessMillis, long reportEveryMillis,
			@JsonSetter(nulls = Nulls.AS_EMPTY) boolean reportsEachRead ) {

		/** A cache whose reads are reported in windows only. */
		public CacheSettings ( int maxEntries, Long expireAfterAccessMillis, long reportEveryMillis ) {
			this(maxEntries, expireAfterAccessMillis, reportEveryMillis, false);
		}
	}

	/**
	 * What a {@code CachingReadModel} did in one window on one instance: how many reads were answered from
	 * memory, how many loaded their key and how many waited for another read's load, what the loads read and
	 * how long they took, and what it let go. Emitted at the end of each window that had any of it, and for the
	 * partial window when the context stops; a quiet window emits nothing. Windows are aligned to the wall
	 * clock, as {@link PortCallsSummarized}'s are, so the windows of several instances cover the same span and
	 * add up.
	 * <p>
	 * A read answered from memory is reported nowhere else — it is a lookup in the read model's own heap — so
	 * this is the one place a reader learns the hit rate, which is what says whether the read model is worth
	 * having: every load costs what a live read of the key costs.
	 *
	 * @param windowStart the start of the window, inclusive
	 * @param windowEnd the end of the window, exclusive; earlier than a full window for the last one before a stop
	 * @param hits reads answered from memory
	 * @param loads reads that loaded their key
	 * @param sharedLoads reads that waited for another read's load of the same key
	 * @param eventsLoaded the events the loads folded, their catch-ups included
	 * @param eventsCaughtUp of those, the events a load read again because the projector had passed them while it replayed
	 * @param loadMicros the time the loads took together, in microseconds
	 * @param evictions keys let go because a load needed the room
	 * @param expirations keys let go because they had not been read for the idle time
	 * @param failedUpdates keys let go because folding an event into them threw
	 * @param size the keys held at the end of the window
	 * @param maxEntries the most keys it holds
	 * @param halted whether its projector was failing or stopped at the end of the window: nothing is held then
	 * @param slice the originating feature slice, may be {@code null}
	 * @param stream the stream it is projected from, {@code null} for the domain stream
	 */
	record CachedReadModelSummarized ( String boundedContext, String readModel, Instant windowStart, Instant windowEnd,
			long hits, long loads, long sharedLoads, long eventsLoaded, long eventsCaughtUp, long loadMicros,
			long evictions, long expirations, long failedUpdates, int size, int maxEntries, boolean halted,
			FeatureSlice slice, String stream ) implements BoundedContextEvent { }

	/**
	 * One read of a {@code CachingReadModel} whose policy reports each read ({@code CachePolicy.reportEachRead()}),
	 * emitted on the reader's thread under its tracing, so it sits in the flow of the request that read it, as a
	 * live read model's {@link LiveModelProjected} does. The windows ({@link CachedReadModelSummarized}) are
	 * reported all the same and count these reads too: a reader summing reads takes them from the windows, and
	 * this event says what each one was.
	 *
	 * @param boundedContext the context the read model belongs to
	 * @param readModel the read model's name
	 * @param key the key read, an entity id by its value and any other key by its {@code toString()}: data, which a
	 *        metrics binding must not make a tag of
	 * @param answer {@code HIT} (answered from memory), {@code LOADED} (the key's events replayed) or
	 *        {@code SHARED_LOAD} (answered by another read's load of the same key)
	 * @param durationMicros how long the read took, on a monotonic clock
	 * @param eventsStreamed the events a load read, 0 for a hit and a shared load
	 * @param eventsHandled the events a load folded, 0 for a hit and a shared load
	 * @param eventsCaughtUp the events read in after the load or the hit: what the projector had not delivered
	 *        yet, for a load it overtook or a current read
	 * @param held whether the key is held after the read; {@code false} while the projector is not running
	 * @param upTo the last event the answer reflects, {@code null} when no event is about the key
	 * @param slice the read model's feature slice, may be {@code null}
	 * @param stream the stream it is projected from, {@code null} for the domain stream
	 */
	record CachedReadModelRead ( String boundedContext, String readModel, String key, String answer, long durationMicros,
			long eventsStreamed, long eventsHandled, long eventsCaughtUp, boolean held, EventReference upTo,
			FeatureSlice slice, String stream ) implements BoundedContextEvent { }

	/**
	 * Emitted when a read model's projector has retired on a <em>permanent</em> failure and will
	 * project nothing further until something restarts it — {@code ProcessorAdminCapability.restartProcessor},
	 * or restarting its bounded context.
	 * <p>
	 * <strong>Permanent means retrying could not help</strong>: a poison event the stream's type
	 * mappings cannot read, a payload that cannot be serialized, a storage that has been closed, or a
	 * leadership fenced out by a newer leader. Every other failure — including the read model's own
	 * projection code throwing, which is what a dead target database looks like from here — is retried
	 * with backoff and reported per fruitless round as {@link ReadModelProjectorFailed} instead, so
	 * this event no longer means "something threw once": it means somebody has to act.
	 * <p>
	 * With {@link ReadModelProjectorStarted} this is the pair to fold to answer "is it still
	 * projecting", the later of the two winning. The two are deliberately not symmetric at shutdown,
	 * the same asymmetry {@link AutomationStopped} keeps: a projector going down with its context
	 * raises nothing, because {@link BoundedContextStopping} already says so for all of them at once.
	 * This event therefore means the one state worth alerting on — a read model that has stopped
	 * taking events while the context serving it is up, and is quietly getting staler.
	 *
	 * @param boundedContext the context the read model belongs to
	 * @param readModel the read model's name, the same one its bookmark and metric tags use
	 * @param readModelType where the read model keeps its state, as on {@link ReadModelProjectorStarted}
	 * @param failure what escaped the projection
	 * @param failedAt the last event the projection <em>handled</em>, or {@code null} when the failure
	 *        came before one. For a poison event that is not the offender — the offending event never
	 *        reached the projection, and is named inside the failure's own detail
	 *        ({@code EventDeserializationException.getReference()}, quoted in the stack trace)
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 * @param reason whether a permanent failure retired the projector or an operator stopped it; {@code null}
	 *        on an event written before operators could, which meant the former
	 * <p>
	 * {@code stream} is the stream the read model is projected from, as {@link BoundedContextStreams} names its
	 * purpose: {@code inbound} or {@code outbound} for a read model registered on {@code builder.inbound()} or
	 * {@code builder.outbound()}, {@code null} for the domain stream — and on an event stored before it existed,
	 * which meant the domain stream.
	 */
	record ReadModelProjectorStopped ( String boundedContext, String readModel, String readModelType, Failure failure, EventReference failedAt, FeatureSlice slice, ProcessorStopReason reason, String stream ) implements BoundedContextEvent {

		/** A read model over the domain stream. */
		public ReadModelProjectorStopped ( String boundedContext, String readModel, String readModelType, Failure failure, EventReference failedAt, FeatureSlice slice, ProcessorStopReason reason ) {
			this(boundedContext, readModel, readModelType, failure, failedAt, slice, reason, null);
		}

		/** The shape from before {@code reason} existed: a projector over the domain stream retired by a permanent failure. */
		public ReadModelProjectorStopped ( String boundedContext, String readModel, String readModelType, Failure failure, EventReference failedAt, FeatureSlice slice ) {
			this(boundedContext, readModel, readModelType, failure, failedAt, slice, ProcessorStopReason.FAILURE, null);
		}
	}

	/**
	 * Emitted when a read model's projector completes a run that failed — it is running, retrying, and
	 * getting nowhere. The counterpart of {@link AutomationFailed}, for the same reason: without it, a
	 * read model that is up to date and one that is quietly going stale behind a backoff look identical
	 * for as long as nobody appends.
	 * <p>
	 * <strong>Once per fruitless retry round, so the rate is bounded by the backoff</strong> — by
	 * default these arrive every 10 seconds at first and slow to every 5 minutes while the failure
	 * persists. No event is ever skipped by the retry: the projector's cursor was rolled back to the
	 * start of the failed batch, and the next round re-offers exactly those events.
	 * <p>
	 * {@code consecutiveFailedRuns} is what a consumer keys its alerting on, as with
	 * {@link AutomationFailed}: the framework deliberately picks no threshold. There is no matching
	 * "recovered" event — a projector that gets going again emits
	 * {@link EventuallyConsistentReadModelUpdated}, which is the same signal from the other side.
	 * Failures that retrying cannot help (a poison event, a closed storage, a fenced-out leadership)
	 * are not reported here: they retire the processor and raise
	 * {@link ReadModelProjectorStopped} instead.
	 *
	 * @param boundedContext the context the read model belongs to
	 * @param readModel the read model's name, the same one its bookmark and metric tags use
	 * @param readModelType where the read model keeps its state, as on {@link ReadModelProjectorStarted}
	 * @param failure what escaped the projection on this round
	 * @param failedAt the last event the projection handled, as on {@link ReadModelProjectorStopped}
	 * @param consecutiveFailedRuns how many runs in a row have now failed, 1 for the first
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 * <p>
	 * {@code stream} is the stream the read model is projected from, as {@link BoundedContextStreams} names its
	 * purpose: {@code inbound} or {@code outbound} for a read model registered on {@code builder.inbound()} or
	 * {@code builder.outbound()}, {@code null} for the domain stream — and on an event stored before it existed,
	 * which meant the domain stream.
	 */
	record ReadModelProjectorFailed ( String boundedContext, String readModel, String readModelType, Failure failure, EventReference failedAt, int consecutiveFailedRuns, FeatureSlice slice, String stream ) implements BoundedContextEvent {

		/** A read model over the domain stream. */
		public ReadModelProjectorFailed ( String boundedContext, String readModel, String readModelType, Failure failure, EventReference failedAt, int consecutiveFailedRuns, FeatureSlice slice ) {
			this(boundedContext, readModel, readModelType, failure, failedAt, consecutiveFailedRuns, slice, null);
		}
	}

	/**
	 * Emitted when a translator's processor starts reading the inbound stream: once per translator when
	 * the bounded context starts, and again when a stopped one is restarted. Emitted on the ordinary
	 * path for the same reason {@link ReadModelProjectorStarted} is — a translator whose stream holds
	 * nothing for it would otherwise announce nothing at all. A translator runs on the single elected
	 * leader, so this says the processor exists and is willing, not that it is the one translating;
	 * {@link LeadershipAcquired} says that.
	 *
	 * @param boundedContext the context the translator belongs to
	 * @param translator the translator's name, the same one its bookmark and metric tags use
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 */
	record TranslatorStarted ( String boundedContext, String translator, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when a translator's processor completes a run that failed — running, retrying with
	 * backoff, and getting nowhere. Once per fruitless retry round, exactly as
	 * {@link ReadModelProjectorFailed}; no inbound event is ever skipped by the retry.
	 *
	 * @param boundedContext the context the translator belongs to
	 * @param translator the translator's name
	 * @param failure what escaped the translation on this round
	 * @param failedAt the last inbound event the translator handled, as on {@link ReadModelProjectorStopped}
	 * @param consecutiveFailedRuns how many runs in a row have now failed, 1 for the first
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 */
	record TranslatorFailed ( String boundedContext, String translator, Failure failure, EventReference failedAt, int consecutiveFailedRuns, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when a translator's processor has retired on a permanent failure and will translate
	 * nothing further until something restarts it — the translator counterpart of
	 * {@link ReadModelProjectorStopped}, with the same meaning: retrying could not help, somebody has
	 * to act. Not emitted at shutdown, the shared asymmetry: {@link BoundedContextStopping} already
	 * says it for everything at once.
	 *
	 * @param boundedContext the context the translator belongs to
	 * @param translator the translator's name
	 * @param failure what escaped the translation
	 * @param failedAt the last inbound event the translator handled, as on {@link ReadModelProjectorStopped}
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 * @param reason whether a permanent failure retired the translator or an operator stopped it; {@code null}
	 *        on an event written before operators could, which meant the former
	 */
	record TranslatorStopped ( String boundedContext, String translator, Failure failure, EventReference failedAt, FeatureSlice slice, ProcessorStopReason reason ) implements BoundedContextEvent {

		/** The shape from before {@code reason} existed: a translator retired by a permanent failure. */
		public TranslatorStopped ( String boundedContext, String translator, Failure failure, EventReference failedAt, FeatureSlice slice ) {
			this(boundedContext, translator, failure, failedAt, slice, ProcessorStopReason.FAILURE);
		}
	}

	/**
	 * Emitted when a dispatcher's processor starts reading the outbound stream: once per dispatcher
	 * when the bounded context starts, and again when a stopped one is restarted. The dispatcher
	 * counterpart of {@link TranslatorStarted}, and the more important of the two to watch — a
	 * dispatcher is the only thing sending the outbound stream off the store, so its processor being
	 * down is deployment-wide silence toward an external system.
	 *
	 * @param boundedContext the context the dispatcher belongs to
	 * @param dispatcher the dispatcher's name, the same one its bookmark and metric tags use
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 */
	record DispatcherStarted ( String boundedContext, String dispatcher, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when a dispatcher's processor completes a run that failed — running, retrying with
	 * backoff, and getting nowhere, which for a dispatcher means outbound events are accumulating
	 * unpublished. Once per fruitless retry round, exactly as {@link ReadModelProjectorFailed}; no
	 * outbound event is ever skipped by the retry, which is the outbox guarantee holding through the
	 * failure.
	 *
	 * @param boundedContext the context the dispatcher belongs to
	 * @param dispatcher the dispatcher's name
	 * @param failure what escaped the dispatch on this round
	 * @param failedAt the last outbound event the dispatcher handled, as on {@link ReadModelProjectorStopped}
	 * @param consecutiveFailedRuns how many runs in a row have now failed, 1 for the first
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 */
	record DispatcherFailed ( String boundedContext, String dispatcher, Failure failure, EventReference failedAt, int consecutiveFailedRuns, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when a dispatcher's processor has retired on a permanent failure and will publish
	 * nothing further until something restarts it — the dispatcher counterpart of
	 * {@link ReadModelProjectorStopped}. The outbound events are not lost: they sit in the outbound
	 * stream behind the dispatcher's bookmark, and are published from there once it is restarted.
	 * Not emitted at shutdown, the shared asymmetry.
	 *
	 * @param boundedContext the context the dispatcher belongs to
	 * @param dispatcher the dispatcher's name
	 * @param failure what escaped the dispatch
	 * @param failedAt the last outbound event the dispatcher handled, as on {@link ReadModelProjectorStopped}
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 * @param reason whether a permanent failure retired the dispatcher or an operator stopped it; {@code null}
	 *        on an event written before operators could, which meant the former
	 */
	record DispatcherStopped ( String boundedContext, String dispatcher, Failure failure, EventReference failedAt, FeatureSlice slice, ProcessorStopReason reason ) implements BoundedContextEvent {

		/** The shape from before {@code reason} existed: a dispatcher retired by a permanent failure. */
		public DispatcherStopped ( String boundedContext, String dispatcher, Failure failure, EventReference failedAt, FeatureSlice slice ) {
			this(boundedContext, dispatcher, failure, failedAt, slice, ProcessorStopReason.FAILURE);
		}
	}

	/**
	 * Emitted after a dispatcher's processor has sent a batch of outbound events — the dispatcher
	 * counterpart of {@link EventuallyConsistentReadModelUpdated}, and the signal that its backlog moved.
	 * <p>
	 * <strong>Only when the run handled something.</strong> A dispatcher that finds nothing to send emits
	 * nothing, so silence means "caught up" at least as often as anything else, and never means the
	 * dispatcher is gone — {@link DispatcherStarted} and {@link DispatcherStopped} answer that.
	 *
	 * @param boundedContext the context the dispatcher belongs to
	 * @param dispatcher the dispatcher's name
	 * @param metrics the run: its duration, the outbound events read and handled, and the last one handled
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 */
	record DispatcherProcessed ( String boundedContext, String dispatcher, Metrics metrics, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when a publisher's processor starts reading the domain stream: once per publisher when the
	 * bounded context starts on an instance deploying automations, and again when a stopped one is
	 * restarted. The publisher counterpart of {@link DispatcherStarted}.
	 *
	 * @param boundedContext the context the publisher belongs to
	 * @param publisher the publisher's name, the same one its bookmark uses
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 */
	record PublisherStarted ( String boundedContext, String publisher, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when a publisher's processor completes a run that failed — running, retrying with backoff,
	 * and getting nowhere, which for a publisher means domain events are accumulating unpublished. Once per
	 * fruitless retry round, as {@link DispatcherFailed}; the retry skips no domain event.
	 *
	 * @param boundedContext the context the publisher belongs to
	 * @param publisher the publisher's name
	 * @param failure what escaped the publication on this round
	 * @param failedAt the last domain event the publisher handled, as on {@link ReadModelProjectorStopped}
	 * @param consecutiveFailedRuns how many runs in a row have now failed, 1 for the first
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 */
	record PublisherFailed ( String boundedContext, String publisher, Failure failure, EventReference failedAt, int consecutiveFailedRuns, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when a publisher's processor has retired on a permanent failure, or an operator stopped it,
	 * and will publish nothing further until something restarts it. Nothing is lost: the domain events sit
	 * behind the publisher's bookmark and are published from there once it is restarted. Not emitted at
	 * shutdown, the shared asymmetry.
	 *
	 * @param boundedContext the context the publisher belongs to
	 * @param publisher the publisher's name
	 * @param failure what escaped the publication; {@code null} for an operator's stop
	 * @param failedAt the last domain event the publisher handled, as on {@link ReadModelProjectorStopped}
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 * @param reason whether a permanent failure retired the publisher or an operator stopped it
	 */
	record PublisherStopped ( String boundedContext, String publisher, Failure failure, EventReference failedAt, FeatureSlice slice, ProcessorStopReason reason ) implements BoundedContextEvent { }

	/**
	 * Emitted after a publisher's processor has mapped a batch of domain events onto the outbound stream —
	 * the publisher counterpart of {@link DispatcherProcessed}, and the signal that its backlog moved. Only
	 * when the run handled something; {@link PublisherStarted} and {@link PublisherStopped} say whether the
	 * publisher is there at all.
	 *
	 * @param boundedContext the context the publisher belongs to
	 * @param publisher the publisher's name
	 * @param metrics the run: its duration, the domain events read and handled, and the last one handled
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 */
	record PublisherProcessed ( String boundedContext, String publisher, Metrics metrics, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when a policy's processor starts reading the domain stream: once per policy when the bounded
	 * context starts on an instance deploying automations, and again when a stopped one is restarted. The
	 * policy counterpart of {@link PublisherStarted}, carrying the two choices its registration had to make,
	 * since they are what decides how it behaves and nothing else states them.
	 *
	 * @param boundedContext the context the policy belongs to
	 * @param policy the policy's name, the same one its bookmark and its idempotency keys use
	 * @param start where it started reading the domain stream when it was first deployed
	 * @param onRejection what a business rejection of the command it issues does: stall or skip
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 */
	record PolicyStarted ( String boundedContext, String policy, org.sliceworkz.eventmodeling.automation.PolicyStart start,
			org.sliceworkz.eventmodeling.automation.PolicyRejectionHandling onRejection, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when a policy's processor completes a run that failed: the policy is <em>stalled</em> on one
	 * domain event, retrying it with backoff while every domain event behind it waits. Once per fruitless
	 * retry round, as {@link PublisherFailed}; the retry skips nothing. A business rejection of a policy
	 * registered to stall on one is reported here too, with the rejection as the failure.
	 * <p>
	 * {@code failedAt} names the event the policy is stalled on: what an operator hands to
	 * {@code ProcessorAdminCapability.skipStalledEvent} once they have decided the event is not to be
	 * reacted to.
	 *
	 * @param boundedContext the context the policy belongs to
	 * @param policy the policy's name
	 * @param failure what escaped the reaction on this round
	 * @param failedAt the domain event the policy is stalled on
	 * @param consecutiveFailedRuns how many runs in a row have now failed, 1 for the first
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 */
	record PolicyFailed ( String boundedContext, String policy, Failure failure, EventReference failedAt, int consecutiveFailedRuns, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when a policy's processor has retired on a permanent failure, or an operator stopped it, and
	 * will react to nothing further until something restarts it. Nothing is lost: the domain events sit
	 * behind the policy's bookmark and are reacted to from there once it is restarted. Not emitted at
	 * shutdown, the shared asymmetry.
	 *
	 * @param boundedContext the context the policy belongs to
	 * @param policy the policy's name
	 * @param failure what escaped the reaction; {@code null} for an operator's stop
	 * @param failedAt the last domain event the policy handled
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 * @param reason whether a permanent failure retired the policy or an operator stopped it
	 */
	record PolicyStopped ( String boundedContext, String policy, Failure failure, EventReference failedAt, FeatureSlice slice, ProcessorStopReason reason ) implements BoundedContextEvent { }

	/**
	 * Emitted after a policy's processor has reacted to a batch of domain events — the policy counterpart
	 * of {@link PublisherProcessed}, and the signal that its backlog moved. Only when the run handled
	 * something. What each reaction did is the command execution's own event ({@link CommandExecuted},
	 * {@link CommandRejected}, …), recorded under the policy as actor.
	 *
	 * @param boundedContext the context the policy belongs to
	 * @param policy the policy's name
	 * @param metrics the run: its duration, the domain events read and handled, and the last one handled
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 */
	record PolicyProcessed ( String boundedContext, String policy, Metrics metrics, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when a policy moved past a domain event without having reacted to it: the command it issued
	 * was rejected and the policy was registered to skip rejections, or an operator skipped the event the
	 * policy was stalled on. The bookmark moves past the event, so nothing reacts to it again — this event
	 * is the record that it was not reacted to, and why.
	 *
	 * @param boundedContext the context the policy belongs to
	 * @param policy the policy's name
	 * @param event the domain event skipped
	 * @param reason {@code REJECTED} for a rejection skipped by registration, {@code OPERATOR} for an operator's skip
	 * @param rejection the rejection's message; {@code null} for an operator's skip
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 */
	record PolicyEventSkipped ( String boundedContext, String policy, EventReference event, PolicySkipReason reason, String rejection, FeatureSlice slice ) implements BoundedContextEvent { }

	/** Why a policy moved past a domain event without reacting to it, on {@link PolicyEventSkipped}. */
	enum PolicySkipReason {
		/** The command was rejected, and the policy was registered with {@code skipRejections()}. */
		REJECTED,
		/** An operator skipped the event the policy was stalled on. */
		OPERATOR
	}

	/**
	 * Emitted after an automation has processed a batch of todo items.
	 * <p>
	 * {@code slice} identifies the originating feature slice (resolved by package convention) and may
	 * be {@code null}.
	 */
	record AutomationProcessed ( String boundedContext, String automation, Metrics metrics, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when an automation completes a batch that failed and handled nothing — it is running,
	 * retrying, and getting nowhere.
	 * <p>
	 * <strong>Once per such batch, not once per failed item.</strong> A failing item is the automation's
	 * own business and it already decides what to do about it in {@code onFailure}, where it can record
	 * whatever domain event the failure deserves; emitting one of these per item would duplicate that and
	 * turn an outage into a flood. What the automation cannot report from there, and what infrastructure
	 * actually needs, is the thing only the processor can see: no progress at all. A batch that handled
	 * even one item is progress and emits nothing, however many other items failed in it.
	 * <p>
	 * The volume is bounded by the backoff, since a batch is the unit: while a dependency is down these
	 * arrive on the schedule {@code Automation.delayBeforeNextBatch} sets, which by default slows from
	 * every 10 seconds to every 5 minutes.
	 * <p>
	 * {@code consecutiveFailedBatches} is what a consumer should key its policy on rather than reacting
	 * to the first one — the framework deliberately picks no alerting threshold, because how many failed
	 * batches are worth waking somebody for is a property of what the automation talks to. There is no
	 * matching "recovered" event: an automation that gets going again emits {@link AutomationProcessed}
	 * with a non-zero {@code eventsHandled}, which is the same signal from the other side.
	 *
	 * @param boundedContext the context the automation belongs to
	 * @param automation the automation's id, the same one the metric tags use
	 * @param failure the last throwable to escape the handler in this batch
	 * @param consecutiveFailedBatches how many batches in a row have now failed without handling anything,
	 *        1 for the first
	 * @param itemsFailed how many items failed in this batch
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 */
	record AutomationFailed ( String boundedContext, String automation, Failure failure, int consecutiveFailedBatches, long itemsFailed, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when an automation has stopped and will not process any further todo items until something
	 * restarts it.
	 * <p>
	 * This is not the ordinary answer to a failing item — a failure is contained per item and the batch
	 * carries on (see {@code AutomationFailureAction}). It is emitted only where the automation itself
	 * asked for it by returning {@code STOP_AUTOMATION}, which is the choice to be made when a human is
	 * meant to look before any more items are handled. Nothing restarts the processor on its own.
	 * <p>
	 * The outstanding work is not lost: a todo list is projected from events, so every item the automation
	 * had left is still there, and the one it failed on is still at the head of it. Restarting without
	 * addressing that item means handling it again, and probably stopping again.
	 *
	 * @param boundedContext the context the automation belongs to
	 * @param automation the automation's id, the same one {@code AutomationStatus} and the metric tags use
	 * @param failure what escaped the handler
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 * @param reason whether the automation asked to stop after a failure or an operator stopped it; {@code null}
	 *        on an event written before operators could, which meant the former
	 */
	record AutomationStopped ( String boundedContext, String automation, Failure failure, FeatureSlice slice, ProcessorStopReason reason ) implements BoundedContextEvent {

		/** The shape from before {@code reason} existed: a stop the automation asked for itself. */
		public AutomationStopped ( String boundedContext, String automation, Failure failure, FeatureSlice slice ) {
			this(boundedContext, automation, failure, slice, ProcessorStopReason.FAILURE);
		}
	}

	/**
	 * Emitted when an automation begins processing todo items: once per automation when the bounded
	 * context starts, and again whenever a stopped one is restarted.
	 * <p>
	 * Emitted on the ordinary path and not only on the interesting one, so that the running automations
	 * are visible from startup rather than from whenever each of them first has work — an automation with
	 * an empty todo list would otherwise announce nothing at all, and be indistinguishable from one that
	 * is not there.
	 * <p>
	 * With {@link AutomationStopped} this is the pair to fold to answer "is it running": the later of the
	 * two wins. Note that they are deliberately not symmetric at shutdown — an automation stopping because
	 * its context is going down raises no {@code AutomationStopped}, since {@link BoundedContextStopping}
	 * already says so for all of them at once. {@code AutomationStopped} means one automation is down
	 * while its context is up, which is the state worth alerting on.
	 *
	 * @param boundedContext the context the automation belongs to
	 * @param automation the automation's id, the same one the metric tags use
	 * @param reason whether the bounded context started it or an operator restarted it
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 */
	record AutomationStarted ( String boundedContext, String automation, AutomationStartReason reason, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when an instance finds another layout of one of its automations running in the deployment:
	 * a live lease of the same automation under another partition count
	 * ({@code Automation.partitions()}), which is what an instance still running the old count looks like
	 * while the new one is rolled out.
	 * <p>
	 * Two layouts running at once both handle the same items: each partition's bookmark and lease are
	 * named by the count, so nothing keeps an instance of one layout off the items an instance of the
	 * other is handling. The framework does not stop anything over it — it cannot tell which layout is
	 * the one meant — and leaves it to an operator to stop the instances of the other one. Emitted once
	 * when the conflict is first seen and again whenever the set of other layouts changes, and reported
	 * on the instance's health until {@link AutomationLayoutConflictResolved}.
	 *
	 * @param boundedContext the context the automation belongs to
	 * @param automation the automation's name, without a partition
	 * @param partitions how many partitions it runs in on this instance
	 * @param otherLayouts the other partition counts it was seen running under, by a live lease
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 */
	record AutomationLayoutConflictDetected ( String boundedContext, String automation, int partitions, List<Integer> otherLayouts, FeatureSlice slice ) implements BoundedContextEvent { }

	/**
	 * Emitted when the other layouts an {@link AutomationLayoutConflictDetected} reported are no longer
	 * seen: no live lease of the automation under another partition count is left.
	 *
	 * @param boundedContext the context the automation belongs to
	 * @param automation the automation's name, without a partition
	 * @param partitions how many partitions it runs in on this instance
	 * @param slice the originating feature slice (resolved by package convention), may be {@code null}
	 */
	record AutomationLayoutConflictResolved ( String boundedContext, String automation, int partitions, FeatureSlice slice ) implements BoundedContextEvent { }

	/** Why an {@link AutomationStarted} was raised. */
	enum AutomationStartReason {

		/** The bounded context was started, which starts every automation registered on it. */
		BOUNDED_CONTEXT_START,

		/**
		 * A stopped automation was restarted on its own, through
		 * {@code AutomationAdminCapability.restartAutomation} — so somebody decided the reason it stopped
		 * has been dealt with.
		 */
		RESTART
	}

	/**
	 * Emitted when this instance wins the leadership lease of a leader-only processor — an automation,
	 * a SHARED read model's projector, a translator or a dispatcher — and begins processing for the
	 * whole deployment. Emitted per processor, since leases are per processor: an instance only
	 * contends for the elements it has deployed, so leadership of different processors can legitimately
	 * sit on different instances.
	 * <p>
	 * On a storage without lease support (no leader election), every leader-only processor is promoted
	 * at startup with a fencing token of {@code 0}, and this event still says so.
	 *
	 * @param boundedContext the context the processor belongs to
	 * @param processorType the kind of processor: {@code readmodel}, {@code automation},
	 *        {@code translator} or {@code dispatcher}
	 * @param processor the processor's id, the same string the metric tags and bookmark reader use
	 * @param fencingToken the lease's fencing token for this tenure; strictly increases per ownership
	 *        change, {@code 0} when the storage does not support leases
	 */
	record LeadershipAcquired ( String boundedContext, String processorType, String processor, long fencingToken ) implements BoundedContextEvent { }

	/**
	 * Emitted when this instance gives up — or discovers it has lost — the leadership lease of a
	 * leader-only processor while its bounded context is up. The processor parks as a standby; some
	 * other instance takes over, immediately on a graceful hand-over and within the lease's
	 * time-to-live otherwise.
	 * <p>
	 * Deliberately not emitted at shutdown, mirroring {@link AutomationStopped}: leadership released
	 * because the context is going down is already said by {@link BoundedContextStopping} for
	 * everything at once, which keeps this event meaning the one state worth watching — leadership
	 * moved while the instance stayed up.
	 *
	 * @param boundedContext the context the processor belongs to
	 * @param processorType the kind of processor, as on {@link LeadershipAcquired}
	 * @param processor the processor's id
	 * @param reason why leadership ended here — see {@link LeadershipReleaseReason}
	 */
	record LeadershipReleased ( String boundedContext, String processorType, String processor, LeadershipReleaseReason reason ) implements BoundedContextEvent { }

	/** Why a {@link LeadershipReleased} was raised. */
	enum LeadershipReleaseReason {

		/**
		 * A contender with a strictly higher priority turned up, and this instance honoured the
		 * step-down request: it finished its current batch and handed the lease over. The ordinary
		 * fail-back path when a preferred instance returns.
		 */
		STEPPED_DOWN,

		/**
		 * The storage reported another owner holding the lease. This instance had already lost it —
		 * typically after a pause long past the lease's time-to-live — and demoted itself on finding
		 * out.
		 */
		LOST,

		/**
		 * Renewals kept failing and the time-to-live elapsed without one confirmed, so this instance
		 * demoted itself rather than assume a leadership it can no longer prove. The lease may still
		 * name it as owner; it re-acquires on the first renewal that gets through, if nobody took over.
		 */
		RENEWAL_FAILED,

		/** The bounded context was stopped on this instance, releasing its leases for others to take. */
		STOPPED,

		/**
		 * The processor stopped itself while its bounded context stayed up — a projector retired by a
		 * permanent projection failure, an automation whose failure handling returned
		 * {@code STOP_AUTOMATION} — so this instance released the lease rather than keep renewing it
		 * for work it will not do, and a healthy instance is free to take over. This instance contends
		 * for the lease again once the processor is started (an automation's {@code restartAutomation},
		 * a projector's {@code restartProcessor}, or the context restarting), so a restart here resumes
		 * on the next election round if nobody took over.
		 */
		PROCESSOR_STOPPED,

		/**
		 * The processor kept failing on this instance — several consecutive runs without progress — so
		 * this instance yielded the lease for an instance whose dependencies may be healthy: a read
		 * model's target database being down here says nothing about the standby's connectivity. The
		 * processor itself is still running and retrying; this instance stands out of the election for
		 * one lease time-to-live and then contends again, so if nobody took over it re-acquires and
		 * keeps retrying with fresh attempts.
		 */
		PROCESSOR_FAILING
	}

	/*
	 * Value objects used by the events above
	 */

	/** Why a processor — an automation, a read model's projector, a translator, a dispatcher — stopped while its context stayed up. */
	enum ProcessorStopReason {

		/**
		 * The processor retired itself: an automation through {@code STOP_AUTOMATION} from its
		 * {@code onFailure}, a projector on a permanent projection failure. The {@code failure} on the
		 * event says what.
		 */
		FAILURE,

		/**
		 * An operator stopped it — through {@code AutomationAdminCapability.stopAutomation} or
		 * {@code ProcessorAdminCapability.stopProcessor} on that instance, or through a
		 * {@code ManagementInstruction} that reached it. Nothing failed, so the event carries no
		 * {@code failure}; a leader-only processor stopped this way hands its lease to another
		 * instance exactly as a self-stopped one does.
		 */
		OPERATOR
	}

	/**
	 * Emitted by an instance that a {@link org.sliceworkz.eventmodeling.management.ManagementInstruction}
	 * addressed, saying what it did about it — once per instruction per addressed instance, and
	 * never by an instance the instruction's target did not name, so a targeted instruction expects
	 * exactly as many of these as instances it reached. It carries the instruction's correlation id
	 * in its tracing tags, which is what matches an answer to its instruction; the instance it came
	 * from is in the instance tags every kernel event carries.
	 * <p>
	 * An instruction issued while an instance was down is never answered by it: a context reads
	 * instructions from the moment it starts. The absence of an answer is therefore the signal that
	 * an instruction did not land, which is why the answer is emitted for every outcome including
	 * {@link InstructionOutcome#NO_CHANGE}.
	 *
	 * @param boundedContext the context that handled the instruction
	 * @param instruction the instruction's type, its record's simple name ({@code StopAutomation}, ...)
	 * @param subject what it was about — the automation id, the {@code kind/name} of a processor, or
	 *        the bounded context's name for an instruction about the whole context
	 * @param outcome what happened
	 * @param detail a sentence about it: the rejection's message, the failure's message, or {@code null}
	 *        when the outcome says it all
	 */
	record InstructionHandled ( String boundedContext, String instruction, String subject, InstructionOutcome outcome, String detail ) implements BoundedContextEvent { }

	/** What an instance did about a {@code ManagementInstruction} addressed to it. */
	enum InstructionOutcome {

		/** Done: the automation is stopped, the processor restarted, the context started. */
		APPLIED,

		/**
		 * Nothing to do: the automation was already stopped, the processor already running, the
		 * context already in the state asked for. Still answered, since an unanswered instruction
		 * means it did not arrive.
		 */
		NO_CHANGE,

		/**
		 * The instruction named something this instance does not have — an automation or processor
		 * that is not registered here. {@code detail} names what is. Not an error of the instance:
		 * a target naming a whole context reaches instances deploying different slices, and each
		 * answers for what it runs.
		 */
		REJECTED,

		/** Applying it threw; {@code detail} carries the message and the instance's log the rest. */
		FAILED
	}

	/**
	 * Emitted by an instance answering a {@code ManagementInstruction.ReportStatus}: what its
	 * automations and projector-driven processors are doing right now, exactly as
	 * {@code AutomationAdminCapability.automations()} and {@code ProcessorAdminCapability.processors()}
	 * report them locally. A snapshot, read without blocking the processors.
	 *
	 * @param boundedContext the context reporting
	 * @param automations one status per automation registered on this instance
	 * @param processors one status per read model projector, translator and dispatcher on this instance
	 */
	record InstanceStatusReported ( String boundedContext, List<AutomationStatus> automations, List<ProcessorStatus> processors ) implements BoundedContextEvent { }

	/**
	 * A feature slice descriptor: the slice name, its {@link SliceType}, the bounded context type it is
	 * declared over, the {@code chapter} declared on its {@code @FeatureSlice} annotation,
	 * and the components the slice registered on the bounded context.
	 * <p>
	 * {@code type} is derived from {@code members} with {@link SliceType#of}, so it describes what this
	 * instance deployed of the slice: an instance running only some aspects sees only the members
	 * registered in those, and an undeployed slice is {@link SliceType#UNDEFINED}. A reader combining
	 * several instances derives it again from the union of their members.
	 * <p>
	 * {@code context} is the simple name of the {@code C} in the slice's {@code Slice<C>} — the context
	 * type it declares, which for a slice declared over a supertype is that supertype — and {@code null}
	 * for a raw {@code Slice}. The context deploying it is the one the event is about.
	 * <p>
	 * {@code members} is what the slice declares while the bounded context is built: the commands, read
	 * models, automations, translators, dispatchers and aggregates it registers in its
	 * {@code configure...} methods. An undeployed slice is never configured and therefore declares no
	 * members at all.
	 * <p>
	 * Registering a command is purely declarative: a command is executed ad hoc and attributed to a
	 * slice by package convention either way. A slice that does not register its commands still
	 * reports them, but only from their first {@link CommandExecuted} onwards.
	 * <p>
	 * An event stored before this property existed reads it as {@code null}; the compact constructor
	 * normalizes that to an empty set so readers never have to null-check it.
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	record FeatureSlice ( String name, SliceType type, String context, String chapter, Set<SliceMember> members ) {

		public FeatureSlice {
			members = members == null ? Set.of() : Set.copyOf(members);
		}
	}

	/**
	 * A component a feature slice registers on its bounded context, named the way the events
	 * reporting its work name it (e.g. a read model by its {@code readmodelName()}), so a reader can
	 * match what a slice declares against what it observes.
	 * <p>
	 * {@code aspect} is the facet of the slice it was registered in, which together with the aspects a
	 * deployment announces is what says where the component actually runs. It matters because the same
	 * read model class can be registered in more than one aspect - projected on demand to answer a
	 * query on one instance, kept up to date by a projector on another - and those are different
	 * members that happen to share a name. It is {@code null} on an event written before members
	 * carried their aspect.
	 * <p>
	 * {@code projection} says how a read model is kept: {@code LIVE} when registered by class (projected
	 * per read), {@code EVENTUALLY_CONSISTENT} when registered as an instance (projected in the
	 * background). It follows from the registration rather than from the aspect, so a reader need not
	 * guess it from where the read model was registered - a live lookup only a command reads is
	 * registered in the command aspect and has no projector to report on until it is first read. It is
	 * {@code null} for every member that is not a read model, and on an event written before members
	 * carried it.
	 * <p>
	 * {@code stream} says which of the context's streams a read model is projected from, as the purpose
	 * {@link BoundedContextStreams} names it: {@code inbound} or {@code outbound} for one registered on
	 * {@code builder.inbound()} or {@code builder.outbound()}. It is {@code null} for a read model over the
	 * domain stream, for every member that is not a read model, and on an event written before members
	 * carried it — all of which read as the domain stream.
	 * <p>
	 * {@code reads} names the event types the member is fed, as stored ({@code EventType.of}, so an
	 * {@code @EventName} is honoured and a sealed interface in a filter stands for every type under it),
	 * read off the filter it declares: a translator's, publisher's, dispatcher's or policy's
	 * {@code eventFilter()}, and the {@code eventQuery()} filter of a read model registered as an
	 * instance. It is what lets a reader wire the members of a context together before any of them has
	 * run — which dispatcher sends which outbound event, which translator takes which inbound one. It is
	 * empty for a filter that matches nothing, and {@code null} where the types are not known: a filter
	 * with an item that names no type (match-all, or tags only), a live read model (only its class is
	 * known at registration), a command, an aggregate, an automation (it reads its to-do list, not a
	 * stream), and an event written before members carried it. The alternative — reporting a filter
	 * that names no type as an empty set — loses because "fed nothing" and "fed everything" would then
	 * read the same.
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	record SliceMember ( String name, MemberKind kind, Aspect aspect, ReadModelProjection projection, String stream, Set<String> reads ) {

		public SliceMember {
			reads = reads == null ? null : Collections.unmodifiableSortedSet(new TreeSet<>(reads));
		}

		/** A member that is not a read model, or one announced without its projection. */
		public SliceMember ( String name, MemberKind kind, Aspect aspect ) {
			this(name, kind, aspect, null, null, null);
		}

		/** A member over the domain stream. */
		public SliceMember ( String name, MemberKind kind, Aspect aspect, ReadModelProjection projection ) {
			this(name, kind, aspect, projection, null, null);
		}

		/** A member announced without the event types it reads. */
		public SliceMember ( String name, MemberKind kind, Aspect aspect, ReadModelProjection projection, String stream ) {
			this(name, kind, aspect, projection, stream, null);
		}
	}

	/** How a read model {@link SliceMember} is projected, as its registration says. */
	enum ReadModelProjection {
		/** Registered by class: projected when read, into a fresh instance; no processor of its own. */
		LIVE,
		/** Registered as an instance: projected in the background by a processor of its own. */
		EVENTUALLY_CONSISTENT
	}

	/** What a {@link SliceMember} is. */
	enum MemberKind {
		COMMAND,
		READ_MODEL,
		AUTOMATION,
		TRANSLATOR,
		DISPATCHER,
		PUBLISHER,
		AGGREGATE,
		/** A policy: a command issued for a triggering domain event, with no to-do list in between. */
		POLICY,
		/**
		 * A live read model the slice registers only because a publisher of that same slice
		 * {@linkplain org.sliceworkz.eventmodeling.outbound.Publisher#reads() reads} it to build its message:
		 * part of the publication, code only, as the event model leaves it out. Registered for anything
		 * else as well (a query, a projection), it is a {@link #READ_MODEL}.
		 */
		PUBLICATION_READ_MODEL
	}

	/**
	 * A call through a monitored port that returned. Emitted per call for a port monitored per call (the
	 * default); a summarized port counts it in {@link PortCallsSummarized} instead.
	 * <p>
	 * The event is about the caller as much as about the port: {@code caller} is the component whose code
	 * made the call and {@code slice} is that component's feature slice — a port is bound on the builder and
	 * belongs to no slice. The instance is on the {@code x-instance-*} tags and the flow on
	 * {@code x-correlation-id}, as on every kernel event; actor, channel and command are there too when the
	 * caller had them.
	 *
	 * @param boundedContext the calling bounded context
	 * @param port the port's simple interface name
	 * @param qualification the binding's qualification, {@code null} for the default one
	 * @param method the method called
	 * @param caller who called it
	 * @param durationMicros how long the caller was blocked in the call, in microseconds
	 * @param slice the caller's feature slice, {@code null} when it has none (or the call is unattributed)
	 * @param consumption what the call consumed of a paid service, as its adapter reported it through
	 *        {@code PortCall.current()}; empty when it reported nothing, and on an event stored before it existed
	 */
	record PortCalled ( String boundedContext, String port, String qualification, String method,
			PortCaller caller, long durationMicros, FeatureSlice slice, List<Consumption> consumption ) implements BoundedContextEvent {

		public PortCalled {
			consumption = consumption == null ? List.of() : List.copyOf(consumption);
		}

		public PortCalled ( String boundedContext, String port, String qualification, String method,
				PortCaller caller, long durationMicros, FeatureSlice slice ) {
			this(boundedContext, port, qualification, method, caller, durationMicros, slice, List.of());
		}
	}

	/**
	 * A call through a monitored port that threw a <em>business</em> exception: the port answered "no" —
	 * declined, not found, not allowed. An answer and not a problem, so it carries the exception's type and
	 * message but no stack trace, counts against nothing, and never makes a port look unhealthy — the
	 * port-side counterpart of {@link CommandRejected}. Which exceptions are business exceptions is the
	 * binding's {@code PortMonitoring}: a {@code BusinessException}, and whatever types it declares.
	 * Per call on a per-call port; counted in {@link PortCallsSummarized} on a summarized one.
	 *
	 * @param exceptionType the fully qualified class name of what was thrown
	 * @param reason its message, {@code null} when it had none
	 * @param consumption what the call consumed of a paid service, as its adapter reported it through
	 *        {@code PortCall.current()}; empty when it reported nothing, and on an event stored before it existed
	 */
	record PortCallRejected ( String boundedContext, String port, String qualification, String method,
			PortCaller caller, long durationMicros, String exceptionType, String reason, FeatureSlice slice,
			List<Consumption> consumption ) implements BoundedContextEvent {

		public PortCallRejected {
			consumption = consumption == null ? List.of() : List.copyOf(consumption);
		}

		public PortCallRejected ( String boundedContext, String port, String qualification, String method,
				PortCaller caller, long durationMicros, String exceptionType, String reason, FeatureSlice slice ) {
			this(boundedContext, port, qualification, method, caller, durationMicros, exceptionType, reason, slice, List.of());
		}
	}

	/**
	 * A call through a monitored port that threw anything but a business exception: something is wrong —
	 * the port is unreachable, timed out, or the adapter has a bug. Carries the whole {@link Failure}, stack
	 * trace included, like {@link CommandFailed}, and is what a port's failure rate counts. Emitted per call
	 * on a per-call port. On a summarized port the first failure of each exception type per method per
	 * interval is emitted too, since a failure is the one outcome somebody opens to read, and every failure
	 * is counted in the {@link PortCallsSummarized} of its window.
	 *
	 * @param summarized whether this call is also counted in a {@link PortCallsSummarized} — true for a
	 *        failure of a summarized method, which a reader adding up calls must then not count twice
	 * @param consumption what the call consumed of a paid service, as its adapter reported it; empty when it
	 *        reported nothing. On a summarized method it is counted in the window's {@link PortCallsSummarized}
	 *        too, so a reader adding up consumption skips it when {@code summarized} is true
	 */
	record PortCallFailed ( String boundedContext, String port, String qualification, String method,
			PortCaller caller, long durationMicros, Failure failure, FeatureSlice slice, boolean summarized,
			List<Consumption> consumption ) implements BoundedContextEvent {

		public PortCallFailed {
			consumption = consumption == null ? List.of() : List.copyOf(consumption);
		}

		public PortCallFailed ( String boundedContext, String port, String qualification, String method,
				PortCaller caller, long durationMicros, Failure failure, FeatureSlice slice, boolean summarized ) {
			this(boundedContext, port, qualification, method, caller, durationMicros, failure, slice, summarized, List.of());
		}
	}

	/**
	 * What a summarized port did in one interval, per method and caller: how many calls returned, were
	 * rejected with a business exception and failed, how long they blocked their callers in total and at
	 * most, and how the durations spread over the fixed {@code PortLatencyBuckets}. Emitted at the end of each
	 * window that had calls, and for the partial window when the context stops. Windows are aligned to the
	 * wall clock, so windows of several instances of one deployment cover the same span and add up, bucket
	 * by bucket.
	 *
	 * @param windowStart the start of the window, inclusive
	 * @param windowEnd the end of the window, exclusive; earlier than a full interval for the last window
	 *        before a stop
	 * @param latencyBuckets the calls per latency bucket, {@code PortLatencyBuckets.COUNT} long, all outcomes
	 * @param consumption what the window's calls consumed, summed per provider and billed product (the
	 *        quantities added up, references and attributes left out); empty when nothing was reported
	 */
	record PortCallsSummarized ( String boundedContext, String port, String qualification, String method,
			PortCaller caller, Instant windowStart, Instant windowEnd,
			long called, long rejected, long failed, long totalMicros, long maxMicros,
			List<Long> latencyBuckets, FeatureSlice slice, List<Consumption> consumption ) implements BoundedContextEvent {

		public PortCallsSummarized {
			latencyBuckets = latencyBuckets == null ? List.of() : List.copyOf(latencyBuckets);
			consumption = consumption == null ? List.of() : List.copyOf(consumption);
		}

		public PortCallsSummarized ( String boundedContext, String port, String qualification, String method,
				PortCaller caller, Instant windowStart, Instant windowEnd,
				long called, long rejected, long failed, long totalMicros, long maxMicros,
				List<Long> latencyBuckets, FeatureSlice slice ) {
			this(boundedContext, port, qualification, method, caller, windowStart, windowEnd, called, rejected, failed,
					totalMicros, maxMicros, latencyBuckets, slice, List.of());
		}

		/** @return every call of the window, whatever its outcome */
		public long calls ( ) {
			return called + rejected + failed;
		}
	}

	/**
	 * An adapter bound to a port, as {@link BoundedContextStarting} announces it.
	 *
	 * @param port the port's simple type name
	 * @param portType the port's fully qualified type name
	 * @param qualification the binding's qualification, {@code null} for the default one
	 * @param adapter the adapter's class name
	 * @param monitored whether calls through it are reported
	 * @param monitoring how, for a monitored port ({@code PortMonitoring.toString()}); {@code null} otherwise
	 * @param summarizedMethods the methods reported per interval rather than per call; every method of a
	 *        summarized port is listed as {@code "*"}
	 * @param slices the feature slices that asked for the port while being configured; a port handed out
	 *        outside a slice's configuration names none
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	record PortBinding ( String port, String portType, String qualification, String adapter,
			boolean monitored, String monitoring, Set<String> summarizedMethods, Set<String> slices ) {

		public PortBinding {
			summarizedMethods = summarizedMethods == null ? Set.of() : Set.copyOf(summarizedMethods);
			slices = slices == null ? Set.of() : Set.copyOf(slices);
		}
	}

	/**
	 * How a bounded context writes {@code Shreddable} values, as announced on {@link BoundedContextStarting},
	 * named after the eventstore's {@code ShreddableValuePlacement}: it governs those values only, and
	 * personal data kept in a plain field, a tag or a subject id stays in the event whatever it says.
	 * <p>
	 * {@code placement} is the storage's {@code ShreddableValuePlacement} by name — {@code EMBEDDED} (the
	 * ciphertext inside the event's payload) or {@code DETACHED} (beside the event, deleted on erasure) — a
	 * string so a reader that predates a new value still reads the event. It is how <em>new</em> values are
	 * written: a store switched from one to the other holds both, and reads both.
	 *
	 * @param shredding whether the context's store seals {@code Shreddable} values; without it the context
	 *        cannot write a {@code Shreddable} value at all, and {@code placement} decides nothing
	 * @param placement where the ciphertext of a sealed value is written
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	record ShreddableValueSettings ( boolean shredding, String placement ) { }

	/**
	 * A serialization-friendly description of an exception raised during command execution.
	 *
	 * @param type       the fully qualified class name of the exception
	 * @param message    the exception message (may be {@code null})
	 * @param stackTrace the full rendered stack trace
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	record Failure ( String type, String message, String stackTrace ) {

		/**
		 * Renders a throwable into this shape, or {@code null} for {@code null} — the one conversion
		 * every emitter needs, kept here so it is written once rather than once per module.
		 */
		public static Failure of ( Throwable failure ) {
			if ( failure == null ) {
				return null;
			}
			java.io.StringWriter stackTrace = new java.io.StringWriter();
			failure.printStackTrace(new java.io.PrintWriter(stackTrace));
			return new Failure(failure.getClass().getName(), failure.getMessage(), stackTrace.toString());
		}

		/**
		 * The already-rendered form, for a producer that has the three parts rather than a live
		 * throwable — a monitoring reader synthesizing a view, a test choosing its stack trace. The
		 * factory convention over value objects is what asks for this next to the canonical constructor.
		 */
		public static Failure of ( String type, String message, String stackTrace ) {
			return new Failure(type, message, stackTrace);
		}
	}

	/**
	 * Performance metrics describing the work performed by an operation.
	 *
	 * @param durationMicros duration of the operation in microseconds, measured on a monotonic clock; reads
	 *                       as {@code 0} on a stored event that carries none
	 * @param queriesDone    number of event store queries performed
	 * @param eventsStreamed number of events streamed/replayed
	 * @param eventsHandled  number of events handled/applied
	 * @param until          reference of the last event reached (may be {@code null})
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	record Metrics ( @JsonSetter(nulls = Nulls.AS_EMPTY) long durationMicros, long queriesDone, long eventsStreamed, long eventsHandled, EventReference until ) { }

}
