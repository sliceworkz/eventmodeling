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
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sliceworkz.eventmodeling.module.timing.Elapsed;
import org.sliceworkz.eventmodeling.automation.Automation;
import org.sliceworkz.eventmodeling.automation.Partition;
import org.sliceworkz.eventmodeling.automation.AutomationContext;
import org.sliceworkz.eventmodeling.automation.AutomationStatus;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent;
import org.sliceworkz.eventmodeling.events.Instance;
import org.sliceworkz.eventmodeling.events.Tracing;
import org.sliceworkz.eventmodeling.module.boundedcontext.Following;
import org.sliceworkz.eventmodeling.module.boundedcontext.BoundedContextEventEmitter;
import org.sliceworkz.eventmodeling.module.threading.Parking;
import org.sliceworkz.eventmodeling.module.threading.ProcessorIdentification;
import org.sliceworkz.eventmodeling.module.threading.Processor;
import org.sliceworkz.eventmodeling.module.threading.ProcessorInstanceMode;
import org.sliceworkz.eventmodeling.module.threading.ProcessorMode;
import org.sliceworkz.eventmodeling.observability.BoundedContextObserver;
import org.sliceworkz.eventmodeling.observability.Observation;
import org.sliceworkz.eventmodeling.observability.Outcome;
import org.sliceworkz.eventstore.events.Bookmark;
import org.sliceworkz.eventstore.events.EventReference;
import org.sliceworkz.eventstore.projection.Projector;
import org.sliceworkz.eventstore.query.Limit;
import org.sliceworkz.eventstore.stream.EventSource;
import org.sliceworkz.eventstore.stream.EventStream;
import org.sliceworkz.eventstore.stream.BookmarkListener;

public class AutomationProcessor<TODO_ITEM_TYPE,DOMAIN_EVENT_TYPE> implements BookmarkListener, Processor {

	private static final Logger LOGGER = LoggerFactory.getLogger(AutomationProcessor.class);

	private static final long WAIT_BEFORE_CHECKING_FOR_NEW_BOOKMARK_TIME_MS = 10000;
	private static final long WAIT_BEFORE_CHECKING_NEW_INSTRUCTIONS_WHILE_STOPPED_TIME_MS = 30000;

	private final Limit batchSize;

	private EventSource<DOMAIN_EVENT_TYPE> eventSource;
	private Automation<TODO_ITEM_TYPE,DOMAIN_EVENT_TYPE> automation;
	private final ProcessorMode originalProcessorMode;

	// written by start/stop/terminate on other threads, read by this processor's loop, by handleBatch's
	// mid-batch abort check and by status() -- none of which holds a monitor
	private volatile ProcessorMode processorMode;
	private ProcessorIdentification processorIdentification; // this is us
	private ProcessorIdentification monitoredProcessorIdentification; // this is the readmodel-building processor we will shadow
	private final String monitoredReader; // the reader name that projector bookmarks under, matched as-is

	private Function<Tracing, AutomationContext<DOMAIN_EVENT_TYPE>> automationContextFactory;

	// The election result, flipped at runtime by the leader elector through instanceMode(): an
	// automation is always leader-only, so it starts as a standby and is promoted, never assumed.
	// Volatile for the same reason as processorMode. Termination is deliberately a separate flag,
	// so a standby can be shut down as itself.
	private volatile ProcessorInstanceMode instanceMode = ProcessorInstanceMode.STANDBY;
	private volatile boolean terminating;
	private Instance instance;

	// what the loop parks on between rounds and what every state change and bookmark move wakes -- a
	// lock and condition rather than this object's monitor, so a parked virtual thread holds no
	// carrier (see Parking)
	private final Parking parking = new Parking();

	private boolean monitoredBookmarkMissingWarned = false;

	/**
	 * Set when the projector filling our todo list moves its bookmark, cleared when we read that todo
	 * list. It is what tells an unproductive batch apart from a pointless one: a batch that produced no
	 * event of its own has nothing for the catch-up guard to hold it against, but if the todo list has
	 * moved underneath it there is new work to see and no reason to sit out the poll interval.
	 */
	private volatile boolean monitoredBookmarkMoved = false;

	/**
	 * Set whenever this automation begins working -- started, restarted, promoted to leader -- and
	 * answered by the next round with the stream's head at that moment, the {@link #catchUpBarrier}.
	 */
	private volatile boolean catchUpBarrierToTake = true;

	/**
	 * The head of the stream when this automation began working, which its todo list's projector must
	 * have read up to before a round may run; null once it has, or when the stream was empty.
	 * <p>
	 * The guard on our own bookmark is not enough on its own: it holds a round back until the todo list
	 * has seen what <em>this automation</em> produced, but says nothing about the rest of the history. A
	 * todo list rebuilt from the beginning -- an EPHEMERAL one at every start, bookmarking every batch of
	 * its catch-up -- or a durable one catching up after downtime would otherwise be worked as it stood
	 * part-way, and an item resolved later in the history by anyone else would be handled anyway. Only
	 * this loop's thread reads and writes it.
	 */
	private EventReference catchUpBarrier;

	/** The most recent throwable out of a handler, and the one that stopped us, for {@link #status()}. */
	private volatile Throwable lastFailure;
	private volatile Throwable stoppedBy;

	// set when this automation is stopped on its own account -- retiring itself through STOP_AUTOMATION,
	// or stopped by an operator -- as opposed to being stopped by its lifecycle; what the leader elector
	// reads to release the lease of a processor that will not work it (see Processor.stoppedItself).
	// Cleared by start() and stop(): either is an explicit instruction that supersedes it
	private volatile boolean stoppedItself;

	/**
	 * Failed items, counted here as well as into the meter. The meter cannot serve
	 * {@link #status()}: the default registry is an empty {@code Metrics.globalRegistry} composite, whose
	 * counters are no-ops that read 0 forever, so an operator's view of what went wrong would depend on
	 * whether anyone happened to wire up monitoring.
	 */
	private final AtomicLong itemsFailed = new AtomicLong();

	/**
	 * Batches in a row that failed and handled nothing. Drives the backoff the automation is asked for,
	 * and is what tells a stalled automation apart from a busy one on {@link #status()}: an automation
	 * with failures behind it is ordinary, one that has not got anywhere in the last N batches is not.
	 */
	private volatile int consecutiveFailedBatches;

	/**
	 * How often a round that produced nothing may move this automation's bookmark read position: the
	 * eventstore projector's own default, for the same reason — an automation goes round every time its
	 * todo list's bookmark moves, and each placement is a write.
	 */
	static final long IDLE_BOOKMARK_INTERVAL_MS = Projector.Builder.DEFAULT_IDLE_BOOKMARK_INTERVAL.toMillis();

	/** When a round that produced nothing last moved the read position ({@link System#nanoTime()}), or null. */
	private Long lastIdleBookmarkNanos = null;

	private final String boundedContext;
	private final BoundedContextObserver observer;
	private final BoundedContextEventEmitter eventEmitter;

	// which share of the todo list this processor handles: the whole, unless the automation is partitioned
	private final Partition partition;
	// the other layouts of this automation seen running elsewhere, kept by the module's layout watch
	private volatile List<Integer> conflictingLayouts = List.of();

	public AutomationProcessor ( ProcessorIdentification processorIdentification, ProcessorIdentification monitoredProcessorIdentification, EventStream<DOMAIN_EVENT_TYPE> eventSource, Function<Tracing, AutomationContext<DOMAIN_EVENT_TYPE>> automationContextFactory, Automation<TODO_ITEM_TYPE,DOMAIN_EVENT_TYPE> automation, ProcessorMode processorMode, Instance instance, String boundedContext, BoundedContextObserver observer, BoundedContextEventEmitter eventEmitter ) {
		this(processorIdentification, monitoredProcessorIdentification, eventSource, automationContextFactory, automation, Partition.whole(), processorMode, instance, boundedContext, observer, eventEmitter);
	}

	public AutomationProcessor ( ProcessorIdentification processorIdentification, ProcessorIdentification monitoredProcessorIdentification, EventStream<DOMAIN_EVENT_TYPE> eventSource, Function<Tracing, AutomationContext<DOMAIN_EVENT_TYPE>> automationContextFactory, Automation<TODO_ITEM_TYPE,DOMAIN_EVENT_TYPE> automation, Partition partition, ProcessorMode processorMode, Instance instance, String boundedContext, BoundedContextObserver observer, BoundedContextEventEmitter eventEmitter ) {
		this.partition = partition;
		this.automationContextFactory = automationContextFactory;
		this.automation = automation;
		this.originalProcessorMode = processorMode;
		this.processorMode = ProcessorMode.STOPPED; // initialize as STOPPED, don't run before start() or things might nog have been initialized in the bounded context impl
		this.processorIdentification = processorIdentification;
		this.monitoredProcessorIdentification = monitoredProcessorIdentification;
		this.monitoredReader = monitoredProcessorIdentification == null ? null : monitoredProcessorIdentification.toString();
		this.eventSource = eventSource;
		this.instance = instance;
		this.boundedContext = boundedContext;
		this.observer = observer;
		this.eventEmitter = eventEmitter;

		this.batchSize = AutomationBatch.batchSizeOf(automation);

		eventSource.subscribe(this);
	}

	@Override
	public void terminate ( ) {
		this.terminating = true;
		parking.wake(); // escape the parked state if needed
	}

	@Override
	public void instanceMode ( ProcessorInstanceMode mode ) {
		if ( mode == ProcessorInstanceMode.LEADER && this.instanceMode != ProcessorInstanceMode.LEADER ) {
			// a standby's todo list may be behind what the previous leader worked from
			this.catchUpBarrierToTake = true;
		}
		this.instanceMode = mode;
		parking.wake(); // wake a parked standby immediately on promotion, and a backOff on demotion
	}
	
	@Override
	public void stop ( ) {
		this.stoppedItself = false;
		this.processorMode = ProcessorMode.STOPPED;
		parking.wake(); // escape the parked state if needed
	}

	@Override
	public boolean stoppedItself ( ) {
		return stoppedItself;
	}

	@Override
	public void start ( ) {
		start(BoundedContextEvent.AutomationStartReason.BOUNDED_CONTEXT_START);
	}

	private void start ( BoundedContextEvent.AutomationStartReason reason ) {
		this.stoppedItself = false;
		this.catchUpBarrierToTake = true;
		this.processorMode = originalProcessorMode;
		parking.wake(); // escape the parked state if needed
		eventEmitter.emit(new BoundedContextEvent.AutomationStarted(boundedContext, processorIdentification.id(), reason, eventEmitter.sliceFor(automation.getClass())));
	}

	/**
	 * Whether a bookmark notification is about the projector filling our todo list.
	 * <p>
	 * The reader name is compared as the string it is, and deliberately not parsed back into a
	 * {@link ProcessorIdentification}. Every reader on this stream is announced to every subscriber, and a
	 * reader is only ever a framework processor by convention — an application's own {@code Projector}, a
	 * migration tool or an operator's script bookmarking the same domain stream picks whatever name it
	 * likes. Parsing it threw {@code IllegalArgumentException} on anything not shaped like
	 * {@code context/type/id[storage:location]}, which the event store contained and logged at ERROR with a
	 * stack trace — once per bookmark placement, per automation, for a notification that was never ours.
	 * <p>
	 * It is also the stricter match: the projector bookmarks under exactly
	 * {@code processorIdentification.toString()} (see {@code ProjectorProcessor}), and a round trip through
	 * {@code parse} is not the identity for a read model whose {@code readmodelName()} contains a
	 * {@code '/'} or a {@code '['} — which would have compared unequal and left the automation waiting out
	 * every poll interval instead of waking on its todo list.
	 */
	static boolean isMonitoredBookmark ( String reader, String monitoredReader ) {
		return monitoredReader != null && monitoredReader.equals(reader);
	}

	@Override
	public void bookmarkUpdated (String reader, EventReference processedUntil ) {
		if ( isMonitoredBookmark(reader, monitoredReader) ) {
			LOGGER.debug("monitored event processor {} moved bookmark to  {}", reader, processedUntil);

			// always of interest to us, as we'll probably be running behind now. Remembered rather than
			// only signalled: a move that lands while we are handling a batch has nothing waiting to hear
			// it, and parking afterwards for the full timeout would sit out a todo list that has already
			// changed. Cleared when we next read the todo list, so it only ever means "changed since then"
			monitoredBookmarkMoved = true;
			parking.wake();
		} else {
			LOGGER.debug("reader {} moved bookmark to  {}, not of our concern", reader, processedUntil);
		}
	}
	
	/**
	 * A todo list whose projector has handled nothing yet still reads the stream: when it records how far,
	 * that is as much a reason to look as a handled event, since it is what this automation's read position
	 * follows.
	 */
	@Override
	public void readPositionUpdated ( String reader, EventReference readUpTo ) {
		bookmarkUpdated(reader, readUpTo);
	}

	@Override
	public void run ( ) {
		Thread.currentThread().setName(processorIdentification.id()); // make the thread easily recognizable
		LOGGER.info("automation event processor '{}' running ...", processorIdentification.toString());

		while ( !terminating ) {
			
			try {
	
				Optional<EventReference> lastReference = Optional.empty();

				// if instance is running ...
				if ( processorMode != ProcessorMode.STOPPED ) {

					if ( processorMode == ProcessorMode.RUNNING_ON_ALL_INSTANCES || instanceMode == ProcessorInstanceMode.LEADER ) {

						// read every round: another instance, or a restart, may have moved it, and this is one
						// bookmark read against a batch of work
						// the last event we produced -- the bookmark's reference -- and how far we have seen the
						// stream, which a round that drained the todo list moves without producing anything
						Optional<Bookmark> ownBookmark = eventSource.findBookmark(processorIdentification.toString());
						lastReference = ownBookmark.flatMap(Bookmark::reference); // the last produced event of a previous run, empty when it has produced none
						if ( lastReference != null && lastReference.isPresent() ) {
							LOGGER.debug("last produced event was {}", lastReference.get());
						} else {
							LOGGER.debug("no run done yet starting from start of stream");
						}

						// cleared before the read, so that a move arriving from here on is one this round has
						// not seen and is a reason to come straight back rather than park
						monitoredBookmarkMoved = false;
						if ( catchUpBarrierToTake ) {
							// cleared before the head is read: a later start or promotion takes a barrier of its own
							catchUpBarrierToTake = false;
							catchUpBarrier = eventSource.head().orElse(null);
							LOGGER.debug("todo list must have read up to {} before the first round", catchUpBarrier);
						}
						// how far the todo list's projector has read the stream -- not only the last event it
						// handled, which stays behind every event its query does not read, our own included
						Optional<EventReference> monitoredBookmark = eventSource.findBookmark(monitoredProcessorIdentification.toString())
								.map(Bookmark::readUpToOrReference);
						if ( monitoredBookmark.isPresent() && hasReached(monitoredBookmark.get(), catchUpBarrier) ) {
							catchUpBarrier = null; // reached once is reached: from here on the todo list only lags as it always may
						}

						if ( monitoredBookmark.isPresent() && catchUpBarrier == null && hasCaughtUp(monitoredBookmark.get(), lastReference) ) {
							LOGGER.debug("monitoredBookmark is at {}, our own bookmark is at {}, processing can continue", monitoredBookmark.get(), lastReference.orElse(null));
							monitoredBookmarkMissingWarned = false; // monitored projector is alive — re-arm the warning for any future disappearance
							
							try {
								if ( monitoredBookmark.isPresent() ) {
									LOGGER.debug("monitored bookmark is at {}", monitoredBookmark.get());

									Tracing tracing = Tracing.init(instance).channel(processorIdentification.type()).actor(processorIdentification.id());

									LOGGER.debug("starting processing of max {} items at a time", batchSize);

									long batchStarted = Elapsed.start();
									// the batch semantics live in AutomationBatch, shared with the published
									// AutomationTest harness; what this processor adds around them is the
									// observation, the bookmark and the lifecycle below. The context is derived per
									// item, so a CorrelatedTodoItem's handling is stamped with its flow's correlation id
									AutomationBatch.Outcome outcome;
									try ( Observation.Scope<Outcome.AutomationRan> scope = observer.start(new Observation.AutomationRun(boundedContext, processorIdentification.id(), tracing)) ) {
										try {
											outcome = AutomationBatch.handleBatch(
													automation, AutomationBatch.correlatedContexts(automationContextFactory, tracing,
															itemTracing -> Following.ask(observer, boundedContext, automation.getClass(), itemTracing)), batchSize, partition, processorIdentification.toString(),
													() -> terminating || processorMode == ProcessorMode.STOPPED || instanceMode == ProcessorInstanceMode.STANDBY,
													t -> lastFailure = t,
													itemTracing -> observer.start(new Observation.AutomationItem(boundedContext, processorIdentification.id(), itemTracing == null ? tracing : itemTracing)));
											scope.completed(new Outcome.AutomationRan(outcome.streamed(), outcome.handled(), outcome.failed(), Optional.ofNullable(outcome.lastProducedEvent())));
										} catch ( RuntimeException | Error e ) {
											scope.failed(e);
											throw e;
										}
									}

									itemsFailed.addAndGet(outcome.failed());

									if ( outcome.streamed() > 0 && eventEmitter.enabled() ) {
										BoundedContextEvent.Metrics metrics = new BoundedContextEvent.Metrics(Elapsed.microsSince(batchStarted), 0, outcome.streamed(), outcome.handled(), outcome.lastProducedEvent());
										eventEmitter.emit(new BoundedContextEvent.AutomationProcessed(boundedContext, processorIdentification.id(), metrics, eventEmitter.sliceFor(automation.getClass())), tracing);
									}

									// A round that drained the todo list -- read it to the end, nothing failed, nothing
									// cut it short -- has seen the stream as far as the todo list's projector had read
									// it when the round started: every item that part of the stream put on the list has
									// been handled. That is our read position, what our lag is counted from. A round
									// that left work behind has only seen as far as what it produced.
									boolean drained = !outcome.stopAutomation() && outcome.failed() == 0 && outcome.streamed() < batchSize.value()
											&& !terminating && processorMode != ProcessorMode.STOPPED && instanceMode != ProcessorInstanceMode.STANDBY;
									boolean readUpToHeldBack = placeBookmark(ownBookmark, outcome.lastProducedEvent(), drained ? monitoredBookmark.get() : null);

									boolean batchGotNowhere = outcome.gotNowhere();
									consecutiveFailedBatches = batchGotNowhere ? consecutiveFailedBatches + 1 : 0;

									if ( batchGotNowhere ) {
										// once per fruitless batch, so the rate follows the backoff rather than the
										// number of items - and never for a batch that got somewhere, however many
										// items failed in it
										eventEmitter.emit(new BoundedContextEvent.AutomationFailed(boundedContext, processorIdentification.id(),
												failureOf(outcome.lastFailure()), consecutiveFailedBatches, outcome.failed(),
												eventEmitter.sliceFor(automation.getClass())), tracing);
									}

									if ( outcome.stopAutomation() ) {
										LOGGER.warn("stopping automation '{}' as its failure handling asked for it - it will not run again until it is restarted", processorIdentification);
										stoppedBy = outcome.lastFailure();
										// self-imposed, not lifecycle: flagged before the mode flip so the
										// leader elector never sees a self-stopped processor it would renew
										// the lease for
										stoppedItself = true;
										processorMode = ProcessorMode.STOPPED;
										eventEmitter.emit(new BoundedContextEvent.AutomationStopped(boundedContext, processorIdentification.id(), failureOf(outcome.lastFailure()), eventEmitter.sliceFor(automation.getClass()), BoundedContextEvent.ProcessorStopReason.FAILURE), tracing);
									} else if ( outcome.streamed() >= batchSize.value() && outcome.lastProducedEvent() != null ) {
										// A full window and a bookmark that moved: there is plausibly more behind it, and the
										// guard at the top of the loop now has something to hold us against. Without a moved
										// bookmark that guard cannot engage, so going straight round again would re-read the
										// same window at full speed for as long as it stays unchanged.
										LOGGER.debug("not at end of list - doing new batch of {}", batchSize);
									} else {
										long delayMs = delayBeforeNextBatch(consecutiveFailedBatches, outcome.lastFailure());
										if ( batchGotNowhere ) {
											// Held here even if the todo list has moved: a change to the list says nothing
											// about whether whatever this automation failed on has recovered, and releasing
											// on it would tie the retry rate to the traffic feeding the list - so a busy
											// system would hammer a dependency that is down rather than back off from it.
											LOGGER.debug("batch failed without handling anything ({} in a row), waiting {} ms before trying again", consecutiveFailedBatches, delayMs);
											backOff(delayMs);
										} else {
											if ( readUpToHeldBack ) {
												// come back when the held-back read position may be written, rather than
												// leave it trailing the stream until the todo list next moves
												delayMs = Math.max(1, Math.min(delayMs, idleBookmarkDueInMs() + 1));
											}
											LOGGER.debug("no new todo items to handle, waiting up to {} ms", delayMs);
											waitForNewWork(delayMs);
										}
										LOGGER.debug("done waiting, or notified that readmodel was updated and new items could be present");
									}


								} else {
									LOGGER.debug("monitored bookmark is not set yet, no readmodel to process");

								}

							} catch (Throwable t ) {
								// Reaching here is a failure of the batch machinery itself: everything a todo item can
								// throw is contained per item in handleBatch. Reading the todo list or bookmarking is
								// what is left, and both are worth another round rather than retiring the automation.
								Throwable r = determineRootCause(t);
								LOGGER.error("problem running batch of automation '{}': rootcause {} : {}", processorIdentification, r.getClass(), r.getMessage(), r );
								waitForWork(WAIT_BEFORE_CHECKING_FOR_NEW_BOOKMARK_TIME_MS);
							}
						} else {
							// risk of handling item twice ...
							if ( monitoredBookmark.isEmpty() ) {
								// No bookmark at all for the read model we follow. Two likely causes:
								//  - The monitored projector has never persisted a position yet (cold start, no
								//    events to process).
								//  - Nobody projects the todo list under this id. For an ephemeral or local list
								//    build() has already refused that (the id is scoped to this instance); for a
								//    shared list the projector may run on another instance, or under a different
								//    id (a storage-class mismatch), and this is the only place it shows.
								// We warn once so the second case is loud at boot; the flag is reset as soon as
								// a bookmark appears so a genuine "no events yet" stays quiet.
								if ( !monitoredBookmarkMissingWarned ) {
									LOGGER.warn("no bookmark found for monitored read-model processor '{}' — if the read model has events to project, check that an instance of the deployment registers it (builder.readmodel(todoList).eventuallyConsistent()) and that its storage class matches (shared vs ephemeral vs local)", monitoredProcessorIdentification);
									monitoredBookmarkMissingWarned = true;
								} else {
									LOGGER.debug("monitoredBookmark still absent for {}, waiting", monitoredProcessorIdentification);
								}
							} else if ( catchUpBarrier != null ) {
								LOGGER.debug("monitoredBookmark is {}, the todo list is still catching up to {}", monitoredBookmark, catchUpBarrier);
							} else {
								LOGGER.debug("monitoredBookmark is {}, our own bookmark is {}, processing cannot continue until readmodel has kept up", monitoredBookmark, lastReference);
							}
							waitForNewWork(WAIT_BEFORE_CHECKING_FOR_NEW_BOOKMARK_TIME_MS);
							LOGGER.debug("done waiting, or notified that readmodel was updated and new items could be present");
						}
	
					} else {
						// Standing by: parked, not spinning. Woken instantly by instanceMode(LEADER),
						// stop() or terminate(); the timeout is only a safety net. Bookmark
						// notifications wake this park too (same parking), which is harmless: the loop
						// re-reads the mode and parks again.
						LOGGER.debug("'{}' standing by, not the elected leader on this instance", processorIdentification);
						parking.park(WAIT_BEFORE_CHECKING_NEW_INSTRUCTIONS_WHILE_STOPPED_TIME_MS,
								() -> terminating || instanceMode != ProcessorInstanceMode.STANDBY || processorMode == ProcessorMode.STOPPED);
					}

				} else {
					LOGGER.debug("not running, waiting for further instructions, checking back in {} seconds", (WAIT_BEFORE_CHECKING_NEW_INSTRUCTIONS_WHILE_STOPPED_TIME_MS/1000));
					waitWhileStopped(WAIT_BEFORE_CHECKING_NEW_INSTRUCTIONS_WHILE_STOPPED_TIME_MS);
					LOGGER.debug("done waiting or notified, checking new instructions");
				}
			} catch ( Throwable t ) {
				LOGGER.error("unexpected throwable during processor run: " + determineRootCause(t), t);
			}
			
		}
		LOGGER.info("{} gracefully terminated", processorIdentification.toString());
	}
	
	/**
	 * Asks the automation how long to wait, contained: a delay is a policy an implementation supplies, and
	 * one that throws or returns nonsense must not take the processor with it or turn into a busy loop.
	 */
	private long delayBeforeNextBatch ( int consecutiveFailedBatches, Throwable lastFailure ) {
		try {
			Duration delay = automation.delayBeforeNextBatch(consecutiveFailedBatches, lastFailure);
			if ( delay == null || delay.isNegative() ) {
				LOGGER.warn("automation '{}' asked for a delay of {}, using {} instead", processorIdentification, delay, Automation.DEFAULT_POLL_INTERVAL);
				return Automation.DEFAULT_POLL_INTERVAL.toMillis();
			}
			return delay.toMillis();
		} catch ( Throwable t ) {
			LOGGER.error("automation '{}' threw while being asked for its delay, using {}", processorIdentification, Automation.DEFAULT_POLL_INTERVAL, t);
			return Automation.DEFAULT_POLL_INTERVAL.toMillis();
		}
	}

	/**
	 * Whether the read model we shadow has been projected up to and including the last event we produced,
	 * which is what makes it safe to take a fresh look at the todo list.
	 * <p>
	 * "Projected up to" is how far the todo list's projector has <em>read</em> the stream — its bookmark's
	 * read position, falling back to the last event it handled for a bookmark that records none. The last
	 * event handled alone is not enough: a todo list whose query does not read the event we produced never
	 * handles it, so its handled position never reaches it, and this automation would sit out a poll
	 * interval after every batch waiting for a projector that has long since read past it.
	 * <p>
	 * The comparison is over the total {@code (tx, position, index)} order the event store defines, not
	 * over positions. The two are genuinely different orders: on Postgres a position is a {@code bigserial}
	 * and a transaction id an {@code xid8}, assigned independently, so an event can carry a lower position
	 * and a higher transaction than one that committed before it. Comparing positions alone reports the
	 * projector as caught up while it is not, and the todo list is then re-read while it still holds items
	 * this automation has already handled — a duplicate that nothing else in this loop would catch.
	 *
	 * @param monitoredBookmark how far the read model's projector has read the stream
	 * @param ourBookmark the last event we produced, empty when we have not produced one yet
	 */
	/**
	 * Places this automation's bookmark after a round: the last event it produced as the reference — what
	 * the catch-up guard holds the next round against, unchanged — and how far it has seen the stream as
	 * the read position, the later of what it produced and, for a round that drained the todo list, how far
	 * the todo list's projector had read.
	 * <p>
	 * A round that produced something always places it. One that produced nothing moves only the read
	 * position, when it moved, and at most once per {@link #IDLE_BOOKMARK_INTERVAL_MS}: an automation goes
	 * round on every move of its todo list's bookmark, and each placement is a write. An automation that
	 * has never produced anything records its read position alone, under the same interval: it has read the
	 * stream, it just had nothing to do yet, and it still resumes from the beginning.
	 *
	 * @param ownBookmark our bookmark as this round read it
	 * @param produced the last event this round produced, or null
	 * @param seen how far the todo list's projector had read, for a round that drained the list; else null
	 * @return whether a read position move was held back by the interval
	 */
	private boolean placeBookmark ( Optional<Bookmark> ownBookmark, EventReference produced, EventReference seen ) {
		EventReference reference = produced != null ? produced : ownBookmark.flatMap(Bookmark::reference).orElse(null);
		if ( reference == null ) {
			return placeReadPositionOnly(ownBookmark, seen);
		}
		EventReference readUpTo = seen != null && seen.happenedAfter(reference) ? seen : reference;
		if ( produced == null ) {
			EventReference known = ownBookmark.get().readUpToOrReference();
			if ( !readUpTo.happenedAfter(known) ) {
				return false;
			}
			long now = System.nanoTime();
			if ( lastIdleBookmarkNanos != null && now - lastIdleBookmarkNanos < TimeUnit.MILLISECONDS.toNanos(IDLE_BOOKMARK_INTERVAL_MS) ) {
				return true;
			}
			lastIdleBookmarkNanos = now;
		}
		// set our position to the last event we produced, we won't do a new run until the readmodel has been updated
		eventSource.placeBookmark(processorIdentification.toString(), reference, readUpTo, processorIdentification.toTags(instance));
		return false;
	}

	/**
	 * Records how far an automation that has produced nothing yet has seen the stream, as a bookmark without
	 * a handled reference: when it moved, and at most once per {@link #IDLE_BOOKMARK_INTERVAL_MS}.
	 *
	 * @return whether the move was held back by the interval
	 */
	private boolean placeReadPositionOnly ( Optional<Bookmark> ownBookmark, EventReference seen ) {
		if ( seen == null ) {
			return false;
		}
		Optional<EventReference> known = ownBookmark.flatMap(Bookmark::readUpTo);
		if ( known.isPresent() && !seen.happenedAfter(known.get()) ) {
			return false;
		}
		long now = System.nanoTime();
		if ( lastIdleBookmarkNanos != null && now - lastIdleBookmarkNanos < TimeUnit.MILLISECONDS.toNanos(IDLE_BOOKMARK_INTERVAL_MS) ) {
			return true;
		}
		lastIdleBookmarkNanos = now;
		eventSource.placeReadPosition(processorIdentification.toString(), seen, processorIdentification.toTags(instance));
		return false;
	}

	/** Milliseconds until a held-back read position may be written, zero when it is due. */
	private long idleBookmarkDueInMs ( ) {
		if ( lastIdleBookmarkNanos == null ) {
			return 0;
		}
		long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastIdleBookmarkNanos);
		return Math.max(0, IDLE_BOOKMARK_INTERVAL_MS - elapsedMs);
	}

	/**
	 * Whether the todo list's projector has read up to the barrier. The barrier is a stream head, which
	 * names a whole stored event, so it is compared on stored events: a read position on an event upcast
	 * into several is at the barrier whatever its index.
	 */
	static boolean hasReached ( EventReference monitoredBookmark, EventReference barrier ) {
		return barrier == null || !barrier.storedEventHappenedAfter(monitoredBookmark);
	}

	static boolean hasCaughtUp ( EventReference monitoredBookmark, Optional<EventReference> ourBookmark ) {
		return ourBookmark.isEmpty() || !ourBookmark.get().happenedAfter(monitoredBookmark);
	}

	/**
	 * Waits for the todo list to be worth reading again, for at most {@code timeoutMs}.
	 * <p>
	 * Returns immediately when the projector filling that list has moved its bookmark since this round
	 * read it. That is not an optimisation: the notification is a bare wake, so one arriving while a
	 * batch was running is lost, and parking on it afterwards means sitting out the full poll
	 * interval with changed work already waiting. It matters most exactly where the catch-up guard cannot
	 * help — a batch whose appends were all de-duplicated by their idempotency key, or whose handler
	 * raised nothing, bookmarks nothing and would otherwise crawl through a backlog one poll at a time.
	 * <p>
	 * Note what this does <em>not</em> do: a bookmark that has not moved still parks, so a batch that can
	 * see no new work does not spin.
	 */
	private void waitForNewWork ( long timeoutMs ) {
		if ( monitoredBookmarkMoved ) {
			LOGGER.debug("todo list moved while we were working, going straight round again");
			return;
		}
		waitForWork(timeoutMs);
	}

	/**
	 * Waits out {@code timeoutMs} whatever the todo list does, cut short only by this processor being
	 * stopped or terminated.
	 * <p>
	 * This is what a failing batch waits on, and it cannot be {@link #waitForWork}: bookmark moves are
	 * delivered as a bare wake on the same parking, so a parked thread is woken by any of them however
	 * it came to be parked. Skipping the {@code monitoredBookmarkMoved} check alone would not hold a
	 * failing automation back — the very notification that sets that flag would release it — and the
	 * retry rate would follow whatever traffic is feeding the todo list instead of the backoff.
	 */
	private void backOff ( long timeoutMs ) {
		long deadline = System.currentTimeMillis() + timeoutMs;
		try {
			// a demotion also cuts the backoff short: a standby has nothing to back off from, and
			// should be parked in the standby branch instead
			parking.parkUntil(deadline, () -> !terminating && processorMode != ProcessorMode.STOPPED && instanceMode == ProcessorInstanceMode.LEADER);
		} catch (InterruptedException e) {
			LOGGER.debug("interrupted while backing off"); // see waitForWork for why the flag is not restored
		}
	}

	/**
	 * Parks this thread for at most {@code timeoutMs}, waking early on a bookmark move or on a state
	 * change. Re-checks for termination before parking: the {@code terminate()} that set TERMINATING may
	 * have woken us while nothing was parked to hear it, and parking anyway makes shutdown sit out the
	 * whole timeout. A zero or negative delay asks for no wait, and gets none.
	 */
	/**
	 * Parks a stopped processor until it is started again, terminated, or the timeout passes. Re-checks
	 * both under the lock: a {@code start()} or {@code restartAutomation} landing between the loop's mode
	 * check and this park signals nobody, and parking anyway leaves a restarted automation stopped for the
	 * whole interval.
	 */
	private void waitWhileStopped ( long timeoutMs ) {
		try {
			parking.park(timeoutMs, () -> terminating || processorMode != ProcessorMode.STOPPED);
		} catch (InterruptedException e) {
			// not restoring the flag, for the reason waitForWork gives
			LOGGER.debug("interrupted while waiting in stopped state");
		}
	}

	private void waitForWork ( long timeoutMs ) {
		try {
			parking.park(timeoutMs, () -> terminating);
		} catch (InterruptedException e) {
			// deliberately not restoring the flag: this loop parks again on its next pass, and a set
			// flag would make that throw immediately and spin. An interrupt here comes from the thread
			// manager giving up on a terminate() that has already set TERMINATING, so the loop ends anyway
			LOGGER.debug("interrupted while waiting");
		}
	}

	/**
	 * What this automation is doing, for an operator. Read off the processor without synchronisation, so
	 * it is a snapshot rather than a consistent view — which is what {@code AutomationAdminCapability}
	 * documents it to be, and why restarting reports what it actually did.
	 */
	AutomationStatus status ( ) {
		return new AutomationStatus(
				processorIdentification.id(),
				automation.getClass().getSimpleName(),
				processorMode != ProcessorMode.STOPPED,
				instanceMode == ProcessorInstanceMode.LEADER,
				itemsFailed.get(),
				consecutiveFailedBatches,
				failureOf(lastFailure),
				failureOf(stoppedBy),
				partition.index(),
				partition.count(),
				conflictingLayouts);
	}

	/** Which share of the todo list this processor handles. */
	Partition partition ( ) {
		return partition;
	}

	/** The automation this processor runs a partition of, by its name without a partition. */
	String automationName ( ) {
		return automation.getClass().getSimpleName();
	}

	Automation<TODO_ITEM_TYPE,DOMAIN_EVENT_TYPE> automation ( ) {
		return automation;
	}

	/** Set by the module's layout watch: the other partition counts this automation was seen running under. */
	void conflictingLayouts ( List<Integer> layouts ) {
		this.conflictingLayouts = List.copyOf(layouts);
	}

	/**
	 * Restarts this processor if it is stopped, so it picks its todo list up again from its bookmark.
	 *
	 * @return {@code true} if it was stopped and has been restarted, {@code false} if it was running
	 */
	boolean restart ( ) {
		if ( processorMode != ProcessorMode.STOPPED ) {
			LOGGER.debug("automation '{}' is already running, nothing to restart", processorIdentification);
			return false;
		}
		LOGGER.info("restarting automation '{}'", processorIdentification);
		stoppedBy = null; // it is running again; what stopped it stays available as lastFailure
		start(BoundedContextEvent.AutomationStartReason.RESTART);
		return true;
	}

	/**
	 * Stops this processor on an operator's say-so, so it handles no further todo items until something
	 * restarts it — see {@code AutomationAdminCapability.stopAutomation}.
	 * <p>
	 * Flagged as stopped on its own account rather than by the lifecycle, exactly like a self-stop: the
	 * leader elector reads that flag to release the lease, and a lease kept by a processor that does no
	 * work would hold the todo list off every healthy instance for as long as this process lives. The
	 * flag is set before the mode flips, so the elector never sees a stopped processor it would renew for.
	 *
	 * @return {@code true} if it was running and is now stopped, {@code false} if it was already stopped
	 */
	boolean stopByOperator ( ) {
		if ( processorMode == ProcessorMode.STOPPED ) {
			LOGGER.debug("automation '{}' is already stopped, nothing to stop", processorIdentification);
			return false;
		}
		LOGGER.info("stopping automation '{}' on an operator's instruction - it will not run again until it is restarted", processorIdentification);
		stoppedItself = true;
		processorMode = ProcessorMode.STOPPED;
		parking.wake(); // a batch in progress finishes its current item and parks; a parked loop parks on
		eventEmitter.emit(new BoundedContextEvent.AutomationStopped(boundedContext, processorIdentification.id(), null, eventEmitter.sliceFor(automation.getClass()), BoundedContextEvent.ProcessorStopReason.OPERATOR));
		return true;
	}

	String automationId ( ) {
		return processorIdentification.id();
	}

	public ProcessorIdentification identification ( ) {
		return processorIdentification;
	}

	private static BoundedContextEvent.Failure failureOf ( Throwable failure ) {
		return BoundedContextEvent.Failure.of(failure);
	}


	Throwable determineRootCause ( Throwable t ) {
		if ( t.getCause() == null ) {
			return t;
		} else {
			return determineRootCause ( t.getCause() );
		}
	}
	
}
