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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent;
import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextEvent.LeadershipReleaseReason;
import org.sliceworkz.eventmodeling.boundedcontext.LeadershipDistribution;
import org.sliceworkz.eventmodeling.events.Instance;
import org.sliceworkz.eventmodeling.module.boundedcontext.BoundedContextEventEmitter;
import org.sliceworkz.eventmodeling.module.threading.Parking;
import org.sliceworkz.eventmodeling.module.threading.Processor;
import org.sliceworkz.eventmodeling.module.threading.ProcessorIdentification;
import org.sliceworkz.eventmodeling.module.threading.ProcessorInstanceMode;
import org.sliceworkz.eventstore.spi.EventStorage;
import org.sliceworkz.eventstore.spi.EventStorage.LeaseRequest;
import org.sliceworkz.eventstore.spi.EventStorage.LeaseResponse;

/**
 * Elects, per leader-only processor, the one instance of a bounded context that runs it — by holding
 * a named lease in the event storage, renewed on a heartbeat from a thread of its own.
 *
 * <h2>Why per processor</h2>
 * Each lease is named by the processor's {@link ProcessorIdentification} — the same string that keys
 * its bookmark, so the lease guards exactly that bookmark's writer. Instances contend only for the
 * processors they have deployed: a deployment that puts automation X on one instance and automation Y
 * on another simply has each instance win the leases nobody else wants, where a single per-context
 * lease would strand every processor the winning instance does not carry.
 *
 * <h2>Who wins a lease among equal priorities</h2>
 * Under {@link LeadershipDistribution#FIRST_COME} nobody preempts an equal priority, so whoever asked
 * first keeps a lease, and in practice the instance that started first leads everything. Under
 * {@link LeadershipDistribution#BALANCED} the priority sent with each lease request is the configured
 * priority in the high 32 bits and a weight in the low 32: a hash of this instance's stable identity
 * (logical and physical name) and the lease name. That is rendezvous hashing over the storage's
 * existing step-down protocol: for every lease the live contender weighing most wins, every instance
 * computes the same assignment without knowing how many others there are, each wins about an equal
 * share, and a change in membership moves only the leases whose winner changed. Nothing moves while
 * the membership stays the same, because the weights do not change.
 * <p>
 * Two refinements keep it from moving work it need not:
 * <ul>
 *   <li><b>A startup hold-back.</b> Instances that start together each find every lease free and win
 *       whichever they ask for first. For a while after {@link #start()} a won lease is held but its
 *       processor is not promoted, so a heavier contender showing up in that window gets it handed
 *       over (the step-down of a lease nobody was told about is released at once) before anything
 *       ran on the lighter one.</li>
 *   <li><b>No weight after a yield.</b> A processor that keeps failing here yields its lease. Coming
 *       back with its full weight it would step the healthy instance down again and fail again, a
 *       hand-over per ttl for as long as the cause lasts. So after a yield this instance contends
 *       with its configured priority alone until it holds the lease again, which it then only does
 *       when nobody else wants it.</li>
 * </ul>
 * docs/design/leader-election.md holds the reasoning and the alternatives.
 *
 * <h2>Election is never on the processing path</h2>
 * Leadership is a {@code volatile} field on each processor, flipped through
 * {@link Processor#instanceMode}; the processors read it at the top of every loop pass and never wait
 * for a lease call. The elector renews in the background — a leader processes continuously across
 * renewals, and no batch, projection or event query is delayed by election traffic.
 *
 * <h2>The safety rule</h2>
 * Expiry is judged on the storage's clock; this elector only ever measures durations on its own. A
 * leadership it cannot re-confirm is given up <em>before</em> the storage would hand the lease to
 * somebody else: after {@code ttl - heartbeatInterval} without a confirmed renewal the processor is
 * demoted locally (see {@link LeadershipReleaseReason#RENEWAL_FAILED}), while a challenger acquires
 * no earlier than {@code ttl}. Demote-before-takeover, so two leaders do not overlap — except for a
 * process paused beyond its ttl, which no lease can prevent and the fencing token exists to expose.
 *
 * <h3>Which is why the deadline owes the storage nothing</h3>
 * Demoting is a local act — a flag and a {@code volatile} field on the processor — so it must not
 * depend on a storage call answering, and here it does not:
 * <ul>
 *   <li><b>The deadline is judged before each lease's storage call, never only after one came back.</b>
 *       Judging it in the failure handler alone ties the demotion to how long the storage takes to say
 *       no: against an unreachable database every request blocks for the connection pool's timeout
 *       (tens of seconds, typically far beyond the ttl), and one that hangs on a dead socket never
 *       says no at all — so the leadership would be held on, past the moment a challenger may take the
 *       lease, by exactly the failure the rule exists for.</li>
 *   <li><b>Every storage call is bounded, and a round is bounded as a whole.</b> The calls run on
 *       virtual threads of the elector's own and are waited on for at most {@link #roundBudgetMs()}
 *       per round — half a heartbeat — so the round always ends well within a heartbeat and the next
 *       one re-judges every deadline. Without that bound the calls are made one lease at a time on
 *       the elector's own thread, and a storage that stalls makes the deadline of the second lease be
 *       judged only after the first has timed out: N leases, N connection timeouts, and a demotion
 *       arbitrarily far past the takeover. A round therefore stays a heartbeat apart from the next
 *       one whatever the storage does, which is the granularity the rule above already assumes.</li>
 *   <li><b>A round issues every request first and waits for the answers after</b>, so the requests
 *       run at once and each gets the whole budget. Waited on one after the other, the leases at the
 *       end of the list got only what the ones before them left, and against a storage some tens of
 *       milliseconds away that was nothing: their answers came a round late, their last confirmation
 *       was dated two heartbeats back, and the deadline demoted and re-elected them every other round
 *       although the storage answered every request.</li>
 *   <li><b>A request that outlives its budget stays in flight and is picked up by a later round</b>,
 *       and no second request is issued for that lease meanwhile — so a stalled storage costs one
 *       outstanding call per lease, exactly as the unbounded loop did, rather than one per heartbeat.
 *       An answer is dated from when its request was <em>issued</em>, never from when it came back:
 *       the storage stamped the heartbeat somewhere in between, and only the earlier of the two is
 *       safe to call the last confirmation. An answer that arrives after the local deadline has
 *       passed proves nothing — the lease it reports may since have expired and been taken — and is
 *       dropped rather than acted on. An answer that has come in since the last round is read
 *       <em>before</em> the deadline is judged, since it may be exactly the confirmation the deadline
 *       asks for, and a fresh request goes out in the same round. That holds for a lease this instance
 *       is only contending for too: its winning answer, read a round late, is dated a heartbeat back,
 *       and without a fresh request in the round that promotes it the next round would judge a
 *       confirmation two heartbeats old and demote the new leader at once.</li>
 * </ul>
 * The alternative — leaving the bound to the storage, by asking deployments to configure the pool's
 * connection and socket timeouts below the ttl — loses because the ttl is this builder's setting and
 * the timeouts are the application's, with nothing keeping the two in step, and because a read on a
 * silently dead connection is bounded by neither.
 *
 * <h2>Step-down (fail-back)</h2>
 * A renewal answered {@code LEADER_STEP_DOWN_REQUESTED} demotes the processor at once — it finishes
 * its current batch and parks — and releases the lease one heartbeat later, giving the batch a full
 * interval to complete before another instance may begin. The storage never revokes a live lease
 * itself, so a step-down is always this instance's own, orderly act.
 *
 * <h2>Storages without leases</h2>
 * A storage whose {@code requestLease} throws {@link UnsupportedOperationException} gets the behaviour
 * this framework had before leader election existed: every leader-only processor is promoted on this
 * instance, with one WARN saying that a second instance would duplicate work. In-memory storages
 * support leases, so a single-process deployment wins everything trivially rather than falling back.
 */
public class LeaderElector implements Runnable {

	private static final Logger LOGGER = LoggerFactory.getLogger(LeaderElector.class);

	/** A leader-only processor and the identification whose string names its lease. */
	public record Electable ( ProcessorIdentification identification, Processor processor ) { }

	private final String boundedContext;
	private final EventStorage eventStorage;
	private final String owner;
	private final Distribution distribution;
	private final Duration heartbeatInterval;
	private final Duration ttl;
	private final List<LeaseState> leases;
	private final BoundedContextEventEmitter eventEmitter;

	// what the heartbeat thread parks on between rounds -- a lock and condition rather than a monitor,
	// so the parked virtual thread holds no carrier (see Parking)
	private final Parking sleeper = new Parking();
	// where the storage calls run, so that a slow or hanging one parks a thread of its own and never
	// the elector's -- which is what keeps the local deadline judgeable while the storage is silent.
	// A virtual thread per call: nothing is held while no call is outstanding, and a call abandoned at
	// the round's budget ends its own thread when the storage finally answers or times out.
	private final ExecutorService storageCalls;
	/**
	 * Keeps the election rounds, start, stop and terminate from interleaving. A lock and never a monitor: a round waits
	 * for the storage's answers while holding it, and on Java 21 through 23 a virtual thread waiting inside
	 * {@code synchronized} keeps its carrier (see {@link Parking}). On one processor the requests it waits for then cannot
	 * run either, so every round sits out its whole budget with every other virtual thread standing still.
	 */
	private final ReentrantLock rounds = new ReentrantLock();
	private volatile boolean terminating;
	private volatile boolean paused;
	private volatile boolean leasesUnsupported;
	private boolean threadStarted; // guarded by rounds
	// until when a won lease is held without promoting its processor: the startup hold-back, set by
	// start(); 0 for no hold-back. Guarded by rounds, as are the election rounds
	private long promoteFromMs;

	/**
	 * Since when lease requests have gone unanswered — timed out or failed — with nothing answered in
	 * between; {@code 0} while the storage answers. Read by {@link #leadership()} from another thread.
	 */
	private volatile long unansweredSinceMs;

	/**
	 * When the latest election round started, from the heartbeat thread or from {@link #start()}; the
	 * next heartbeat round is due one heartbeat after it. Volatile: written under the election's lock,
	 * read by the heartbeat thread before it takes that lock.
	 */
	private volatile long lastRoundStartedAtMs;

	private static final class LeaseState {
		final Electable electable;
		// volatile so leadership() reads it from a health probe's thread; written by the election rounds only
		volatile boolean leader;
		long lastConfirmedMs;
		boolean releaseNextRound;
		// set when this instance yielded the lease of a processor that kept failing here: it stands
		// out of that election until this deadline, so another instance gets the lease first, and
		// re-contends afterwards if nobody did
		long contendAgainAtMs;
		// a request the storage has not answered within a round's budget: it is waited on again by the
		// later rounds instead of being re-issued, and dated from when it was issued
		Future<LeaseResponse> inFlight;
		long requestedAtMs;
		// the low 32 bits of this lease's priority under a balanced distribution, fixed for the life of
		// the elector so the assignment does not move while the membership stays the same
		final long weight;
		// set by a yield: contend without the weight until this instance holds the lease again
		boolean weightWithheld;
		// won during the startup hold-back, renewed, but the processor not told: released rather than
		// left to expire when a heavier contender asks for it or this instance stops
		boolean heldBack;

		LeaseState ( Electable electable, long weight ) {
			this.electable = electable;
			this.weight = weight;
		}

		String leaseName ( ) {
			return electable.identification().toString();
		}
	}

	public LeaderElector ( String boundedContext, EventStorage eventStorage, String ownerBase, Distribution distribution,
			Duration heartbeatInterval, Duration ttl, List<Electable> electables, BoundedContextEventEmitter eventEmitter ) {
		this.boundedContext = boundedContext;
		this.eventStorage = eventStorage;
		// The owner must identify THIS elector, not this JVM: Instance.process() is computed once per
		// process, so two bounded-context instances in one JVM (a test, or a deliberate co-located
		// deployment) would otherwise share an owner id and each mistake the other's lease for its own —
		// both leaders, exactly what the lease exists to prevent. The random suffix costs nothing: a
		// fresh contender identity per elector is wanted anyway, since fail-back rides on priority and
		// never on owner identity, and a terminated elector's leases are released or expire.
		this.owner = ownerBase + "-" + Long.toHexString(ThreadLocalRandom.current().nextLong() | Long.MIN_VALUE);
		this.distribution = distribution;
		this.heartbeatInterval = heartbeatInterval;
		this.ttl = ttl;
		this.leases = electables.stream()
				.map(electable -> new LeaseState(electable, weight(distribution.identity(), electable.identification().toString())))
				.toList();
		this.eventEmitter = eventEmitter;
		this.storageCalls = Executors.newThreadPerTaskExecutor(
				Thread.ofVirtual().name("leader-elector-storage/" + boundedContext + "/", 0).factory());
	}

	/**
	 * Runs one synchronous election round and starts the heartbeat thread (once). Called from the
	 * bounded context's own {@code start()}, so a single instance — or the preferred one on a quiet
	 * deployment — is already leader before its processors take their first loop pass, instead of a
	 * heartbeat interval later. Under a balanced distribution with a startup hold-back the leases this
	 * round wins are held but not acted on until the hold-back has passed, so instances starting
	 * together settle who leads what before any of them runs anything. The round is bounded like any
	 * other, so a storage that is not answering delays the start by half a heartbeat rather than by a
	 * connection timeout per lease.
	 */
	public void start ( ) {
		rounds.lock();
		try {
			long holdBackMs = distribution.startupHoldBack().toMillis();
			promoteFromMs = holdBackMs > 0 ? System.currentTimeMillis() + holdBackMs : 0;
			if ( holdBackMs > 0 && !leases.isEmpty() ) {
				LOGGER.info("'{}' holds the leases it wins back for {} before running their processors, so instances starting together settle who leads what first",
						boundedContext, distribution.startupHoldBack());
			}
			electOnce();
			// after the round, so the heartbeat thread, waiting while paused, takes up its rounds a
			// heartbeat after this one
			paused = false;
			sleeper.wake();
			if ( !threadStarted && !leasesUnsupported && !leases.isEmpty() ) {
				threadStarted = true;
				Thread.ofVirtual().name("leader-elector/" + boundedContext).start(this);
			}
		} finally {
			rounds.unlock();
		}
	}

	/**
	 * Demotes everything and releases the held leases, so another instance takes over promptly; the
	 * elector pauses until the next {@link #start()}. This is what a stopped bounded context must do —
	 * parked processors holding leases would stall the whole deployment.
	 */
	public void stop ( ) {
		rounds.lock();
		try {
			paused = true;
			releaseEverything(LeadershipReleaseReason.STOPPED);
		} finally {
			rounds.unlock();
		}
	}

	/**
	 * Releases the held leases and ends the heartbeat thread, for a context going down. No
	 * {@code LeadershipReleased} events: {@code BoundedContextStopping} has already said it for
	 * everything at once (the same asymmetry {@code AutomationStopped} keeps at shutdown).
	 */
	public void terminate ( ) {
		terminating = true;
		sleeper.wake();
		rounds.lock();
		try {
			releaseEverything(null);
		} finally {
			rounds.unlock();
		}
		// interrupts whatever calls are still outstanding rather than waiting them out: this runs from
		// a JVM shutdown hook too, where a storage that has stopped answering must not hold up the exit
		storageCalls.shutdownNow();
	}

	@Override
	public void run ( ) {
		LOGGER.debug("leader elector of '{}' running, {} lease(s), heartbeat {}, ttl {}", boundedContext, leases.size(), heartbeatInterval, ttl);
		// rounds are kept a heartbeat apart measured from the START of the previous one, whoever ran it
		// -- start()'s synchronous round included -- so a round that spent its budget waiting on a slow
		// storage does not push the next one, and with it every local deadline it judges, further out.
		// Counted from this thread's own start instead, the first heartbeat round would come a budget
		// late: the answers start() left in flight would be read dated a heartbeat and a half back, and
		// a lease they won would be demoted by the round that promotes it
		while ( !terminating && !leasesUnsupported ) {
			try {
				if ( paused ) {
					// no round runs until start(), which wakes this: the last one's start stands still meanwhile,
					// and waiting for a heartbeat after it would be no wait at all once that has passed
					sleeper.park(heartbeatInterval.toMillis(), () -> terminating || !paused);
					continue;
				}
				sleeper.park(lastRoundStartedAtMs + heartbeatInterval.toMillis() - System.currentTimeMillis(), () -> terminating);
			} catch ( InterruptedException e ) {
				Thread.currentThread().interrupt();
				break;
			}
			if ( !terminating && !paused ) {
				rounds.lock();
				try {
					electOnce();
				} finally {
					rounds.unlock();
				}
			}
		}
		LOGGER.debug("leader elector of '{}' ended", boundedContext);
	}

	/**
	 * One election round: judge every local deadline, then request (or release) every lease and apply
	 * the outcome to its processor. Guarded by {@link #rounds} at every caller, so a round
	 * from the heartbeat thread and one from {@code start()}/{@code stop()} never interleave.
	 */
	private void electOnce ( ) {
		if ( leasesUnsupported ) {
			return;
		}
		lastRoundStartedAtMs = System.currentTimeMillis();
		long budgetEndsAtMs = lastRoundStartedAtMs + roundBudgetMs();
		// First pass: judge every deadline and put every lease's request in flight, waiting on none of
		// them, so all of a round's requests run at once. Second pass: wait for the answers, together
		// within the round's budget. Waiting on each before issuing the next would hand the leases at
		// the end of the list only what the ones before them left of the budget, and against a storage
		// a few tens of milliseconds away that is nothing: their every request would be answered a
		// round late, which dates their last confirmation two heartbeats back, which the deadline of
		// ttl - heartbeat then reads as unconfirmed -- a demotion and an immediate re-election every
		// other round, for a storage that answers every single request.
		List<LeaseState> awaiting = new ArrayList<>(leases.size());
		for ( LeaseState state : leases ) {
			try {
				if ( applyAnswerAlreadyIn(state, budgetEndsAtMs) ) {
					// the answer stepped this leader down or reported the lease lost: done for this round
					continue;
				}

				// The safety rule, judged BEFORE this lease's storage call rather than after it failed:
				// a leadership nothing has re-confirmed within the local deadline is given up here,
				// whether the storage is answering with an error, slowly, or not at all.
				demoteIfUnconfirmed(state, null);

				if ( state.releaseNextRound ) {
					// second half of a step-down: the demoted processor has had a full heartbeat
					// interval to finish its batch; hand the lease over now
					state.releaseNextRound = false;
					releaseLease(state, budgetEndsAtMs);
					LOGGER.info("'{}' handed its lease over after stepping down", state.leaseName());
					continue;
				}

				if ( state.electable.processor().stoppedItself() ) {
					// The processor retired itself -- a projector on a projection failure, an automation
					// through STOP_AUTOMATION -- and does no work however the election goes. Renewing its
					// lease from here would hold that work off every healthy instance for as long as this
					// process lives: the same "parked processors holding leases would stall the whole
					// deployment" principle stop() states, applied per processor. Release what we hold and
					// stay out of the election -- also as a contender, so a self-stopped high-priority
					// instance does not step down whoever took over -- until the processor is started
					// again, which clears the flag and puts us back in the race next round.
					if ( state.leader ) {
						LOGGER.warn("'{}' stopped itself, releasing its lease so a healthy instance can take over", state.leaseName());
						demote(state, LeadershipReleaseReason.PROCESSOR_STOPPED);
						// a throw here lands in the catch below and is retried next heartbeat; state.leader
						// is already false by then, so worst case the lease expires on the storage's ttl
						releaseLease(state, budgetEndsAtMs);
					} else if ( state.heldBack ) {
						state.heldBack = false;
						releaseLease(state, budgetEndsAtMs);
					}
					continue;
				}

				if ( state.leader && state.electable.processor().shouldYieldLeadership() ) {
					// The processor is running and retrying, but keeps failing on this instance -- and
					// its trouble (a read model's target database being down, say) says nothing about
					// the standby's connectivity, so holding the lease here stalls the deployment on
					// this instance's problem. Yield: release the lease and stand out of this election
					// for one ttl, so another instance gets it first. The demotion resets the
					// processor's failure streak, so if nobody takes over, this instance re-acquires
					// after the ttl and keeps retrying with fresh attempts -- which also bounds the
					// ping-pong between two failing instances to roughly one hand-over per ttl.
					LOGGER.warn("'{}' keeps failing on this instance, yielding its lease so an instance whose dependencies may be healthy can take over", state.leaseName());
					demote(state, LeadershipReleaseReason.PROCESSOR_FAILING);
					state.contendAgainAtMs = System.currentTimeMillis() + ttl.toMillis();
					// and when contending again, without the weight: with it, this instance would step
					// the healthy one down again the moment it is back, and fail again
					state.weightWithheld = true;
					// a throw here lands in the catch below; state.leader is already false, so worst
					// case the lease expires on the storage's ttl instead of being handed over promptly
					releaseLease(state, budgetEndsAtMs);
					continue;
				}

				if ( !state.leader && System.currentTimeMillis() < state.contendAgainAtMs ) {
					// stood down after yielding: give the other instances one ttl to take the lease
					// before contending for it again
					continue;
				}

				awaiting.add(state);

			} catch ( UnsupportedOperationException noLeases ) {
				fallBackToAlwaysLeader();
				return;
			} catch ( RuntimeException e ) {
				failed(state, e);
			}
		}

		// every lease that has no request in flight goes into one batch: one storage call, one
		// connection, whatever the number of leases this instance contends for
		issueIdle(awaiting);

		for ( LeaseState state : awaiting ) {
			try {
				LeaseResponse response = awaitAnswer(state, budgetEndsAtMs);
				noteAnswered(response != null);
				if ( response == null ) {
					// the storage has not answered within this round's budget, so this round confirms
					// nothing: the request stays in flight for a later round to pick up, and the deadline
					// -- re-judged here, since the wait may have consumed the whole budget -- is all that
					// decides this leadership meanwhile
					demoteIfUnconfirmed(state, "the storage has not answered the lease request yet");
					continue;
				}
				apply(state, response, budgetEndsAtMs);

			} catch ( UnsupportedOperationException noLeases ) {
				fallBackToAlwaysLeader();
				return;
			} catch ( RuntimeException e ) {
				failed(state, e);
			}
		}
	}

	/**
	 * Applies the answer to a lease request that came back after the budget of the round that issued
	 * it, before the lease's deadline is judged: the answer is dated from when its request was issued,
	 * so it may well prove the leadership, and judging the deadline first would demote a leader the
	 * storage has in fact confirmed. Reading it also frees the lease for a fresh request this very round,
	 * so a lease whose answers keep arriving late is still renewed every heartbeat, not every other one.
	 * <p>
	 * A contender's answer is read here too, so the round that promotes it on a late answer also renews
	 * it. Left to the second pass, as the alternative has it, the winning answer promotes the processor
	 * with a confirmation already a heartbeat old and no request goes out for it that round; the next
	 * round then judges a confirmation two heartbeats old against the deadline of {@code ttl - heartbeat}
	 * and demotes the new leader, which wins the lease straight back — a spurious hand-over for every
	 * lease won against a storage slower than the budget. Not for a processor that stopped itself or an
	 * instance standing out after a yield: neither contends this round, and promoting one only to
	 * release it would report a leadership nobody held.
	 *
	 * @return whether the answer ended this round for the lease: it stepped a leader down, reported a
	 *         leader's lease lost, or had a contender release a lease it was asked to step down from, and
	 *         nothing else is to be done with it until the next round
	 */
	private boolean applyAnswerAlreadyIn ( LeaseState state, long budgetEndsAtMs ) {
		if ( state.inFlight == null || !state.inFlight.isDone() ) {
			return false;
		}
		if ( !state.leader && ( state.electable.processor().stoppedItself() || System.currentTimeMillis() < state.contendAgainAtMs ) ) {
			return false;
		}
		boolean wasLeader = state.leader;
		LeaseResponse response = awaitAnswer(state, budgetEndsAtMs);
		noteAnswered(response != null);
		if ( response == null ) {
			// answered too late to prove anything: the deadline, judged next, decides
			return false;
		}
		apply(state, response, budgetEndsAtMs);
		return wasLeader ? !state.leader : response.status() == EventStorage.LeaseStatus.LEADER_STEP_DOWN_REQUESTED;
	}

	/** What one lease's answer does to its leadership. */
	private void apply ( LeaseState state, LeaseResponse response, long budgetEndsAtMs ) {
		switch ( response.status() ) {
			case LEADER -> {
				state.lastConfirmedMs = state.requestedAtMs;
				if ( !state.leader ) {
					if ( System.currentTimeMillis() < promoteFromMs ) {
						// the startup hold-back: keep the lease, tell the processor nothing yet,
						// so a heavier contender starting about now takes it over before anything ran
						state.heldBack = true;
					} else {
						promote(state, response.fencingToken());
					}
				}
			}
			case LEADER_STEP_DOWN_REQUESTED -> {
				state.lastConfirmedMs = state.requestedAtMs;
				if ( state.leader ) {
					LOGGER.info("a higher-priority contender is waiting for '{}', stepping down", state.leaseName());
					demote(state, LeadershipReleaseReason.STEPPED_DOWN);
					state.releaseNextRound = true;
				} else {
					// asked to step down from a lease we never told the processor about (held
					// back at startup, or won and asked for in between rounds): nothing ran on
					// it, so it is released at once
					state.heldBack = false;
					releaseLease(state, budgetEndsAtMs);
				}
			}
			case STANDBY -> {
				state.heldBack = false;
				if ( state.leader ) {
					// somebody else holds it, so ours lapsed without us noticing in time
					demote(state, LeadershipReleaseReason.LOST);
				}
			}
		}
	}

	/**
	 * A lease call that failed confirms nothing either, and the deadline is judged the same way it is
	 * for one that never answered.
	 */
	private void failed ( LeaseState state, RuntimeException e ) {
		noteAnswered(false);
		if ( !demoteIfUnconfirmed(state, e.getMessage()) ) {
			LOGGER.warn("lease request for '{}' failed, retrying on the next heartbeat: {}", state.leaseName(), e.getMessage());
		}
	}

	/** keeps {@link #unansweredSinceMs}: cleared by an answer, started by the first request left without one */
	private void noteAnswered ( boolean answered ) {
		if ( answered ) {
			unansweredSinceMs = 0;
		} else if ( unansweredSinceMs == 0 ) {
			unansweredSinceMs = System.currentTimeMillis();
		}
	}

	/**
	 * What a health probe reports of this elector, read without taking the election's lock so a round
	 * waiting on the storage never holds a probe up.
	 *
	 * @return the leases contended, held, and how long the storage has left lease requests unanswered
	 */
	public Leadership leadership ( ) {
		long since = unansweredSinceMs;
		return new Leadership(
				!leasesUnsupported,
				leases.size(),
				(int) leases.stream().filter(state -> state.leader).count(),
				since == 0 ? 0 : System.currentTimeMillis() - since,
				ttl);
	}

	/**
	 * This instance's part in leader election, for its health.
	 *
	 * @param leasesSupported whether the storage holds leases; without them every leader-only processor runs here
	 * @param leases the leases contended, one per leader-only processor deployed here
	 * @param held how many of them this instance holds
	 * @param unansweredForMillis how long lease requests have gone unanswered, {@code 0} while the storage answers
	 * @param ttl how long an unrenewed lease survives
	 */
	public record Leadership ( boolean leasesSupported, int leases, int held, long unansweredForMillis, Duration ttl ) { }

	/**
	 * Gives up a leadership that has not been re-confirmed within the local deadline — one heartbeat
	 * before the storage's ttl could hand the lease elsewhere, since a challenger acquires no sooner
	 * than that on the storage clock. Answers whether it demoted, so a caller reporting a failure can
	 * tell a round that merely failed from one that cost the leadership.
	 */
	private boolean demoteIfUnconfirmed ( LeaseState state, String because ) {
		if ( !state.leader ) {
			return false;
		}
		long unconfirmedForMs = System.currentTimeMillis() - state.lastConfirmedMs;
		if ( unconfirmedForMs < localDeadlineMs() ) {
			return false;
		}
		LOGGER.warn("the lease of '{}' has not been confirmed for {} ms, demoting rather than assume a leadership that cannot be proven{}",
				state.leaseName(), unconfirmedForMs, because == null ? "" : ": " + because);
		demote(state, LeadershipReleaseReason.RENEWAL_FAILED);
		return true;
	}

	/**
	 * Requests (or renews) the leases without a request still in flight, in one batch and without
	 * waiting for the answer: one storage call per round, so an instance contending for many leases
	 * (one per partition of a partitioned automation) takes one connection rather than one per lease.
	 * A lease whose earlier request is still in flight is left out, so a stalled storage costs one
	 * outstanding call per lease rather than one per heartbeat. Each lease gets a future of its own
	 * answer out of the batch's, so the rest of a round reads them one lease at a time as before; a
	 * batch that fails fails every lease in it.
	 */
	private void issueIdle ( List<LeaseState> states ) {
		List<LeaseState> idle = states.stream().filter(state -> state.inFlight == null).toList();
		if ( idle.isEmpty() ) {
			return;
		}
		List<LeaseRequest> requests = idle.stream()
				.map(state -> new LeaseRequest(state.leaseName(), owner, priorityOf(state), ttl))
				.toList();
		long requestedAtMs = System.currentTimeMillis();
		CompletableFuture<List<LeaseResponse>> batch = call(() -> eventStorage.requestLeases(requests));
		for ( int i = 0; i < idle.size(); i++ ) {
			int index = i;
			LeaseState state = idle.get(i);
			state.requestedAtMs = requestedAtMs;
			state.inFlight = batch.thenApply(responses -> responses.get(index));
		}
	}

	/**
	 * Waits for the answer to this lease's request no longer than what is left of the round's budget.
	 * Answers {@code null} when the storage has not answered within it — the request stays in flight
	 * and a later round waits on it again. An answer that arrives after the local deadline has passed is
	 * dropped: the lease it reports may since have expired and been taken by a challenger, and acting
	 * on it would be the takeover overlap this elector exists to prevent.
	 */
	private LeaseResponse awaitAnswer ( LeaseState state, long budgetEndsAtMs ) {
		try {
			LeaseResponse response = state.inFlight.get(remaining(budgetEndsAtMs), TimeUnit.MILLISECONDS);
			state.inFlight = null;
			if ( System.currentTimeMillis() - state.requestedAtMs >= localDeadlineMs() ) {
				LOGGER.warn("the lease request for '{}' was answered after {} ms, too late to prove anything: discarding it",
						state.leaseName(), System.currentTimeMillis() - state.requestedAtMs);
				return null;
			}
			return response;
		} catch ( TimeoutException stillRunning ) {
			return null;
		} catch ( InterruptedException e ) {
			Thread.currentThread().interrupt();
			return null;
		} catch ( ExecutionException e ) {
			state.inFlight = null;
			throw e.getCause() instanceof RuntimeException failure ? failure : new IllegalStateException(e.getCause());
		}
	}

	/**
	 * Releases this lease, waiting no longer than what is left of the round's budget. A release the
	 * storage does not acknowledge in time is left to run on its own: it is best effort either way,
	 * since an unreleased lease expires on its ttl, and waiting it out would spend the budget the
	 * remaining leases' deadlines need.
	 */
	private void releaseLease ( LeaseState state, long budgetEndsAtMs ) {
		Future<Void> release = call(() -> {
			eventStorage.releaseLease(state.leaseName(), owner);
			return null;
		});
		try {
			release.get(remaining(budgetEndsAtMs), TimeUnit.MILLISECONDS);
		} catch ( TimeoutException stillRunning ) {
			LOGGER.debug("the release of lease '{}' has not been acknowledged yet, leaving it to run", state.leaseName());
		} catch ( InterruptedException e ) {
			Thread.currentThread().interrupt();
		} catch ( ExecutionException e ) {
			throw e.getCause() instanceof RuntimeException failure ? failure : new IllegalStateException(e.getCause());
		}
	}

	private <T> CompletableFuture<T> call ( Supplier<T> storageCall ) {
		return CompletableFuture.supplyAsync(storageCall, storageCalls);
	}

	private static long remaining ( long budgetEndsAtMs ) {
		return Math.max(0, budgetEndsAtMs - System.currentTimeMillis());
	}

	/**
	 * How long one round may spend waiting on the storage, all its leases together: half a heartbeat,
	 * so a round always ends well within the heartbeat that separates it from the next — which is the
	 * granularity at which the local deadlines are judged — while still leaving the elector parked
	 * rather than spinning when every request is already in flight.
	 */
	private long roundBudgetMs ( ) {
		return Math.max(1, heartbeatInterval.toMillis() / 2);
	}

	/**
	 * The priority this lease is requested with: the configured one under a first-come distribution;
	 * under a balanced one the configured priority in the high 32 bits and this instance's weight for
	 * the lease in the low 32, so a configured priority still decides first and the weight breaks the
	 * tie among equals. Without the weight after a yield, see {@link LeaseState#weightWithheld}.
	 */
	private long priorityOf ( LeaseState state ) {
		if ( distribution.mode() == LeadershipDistribution.FIRST_COME ) {
			return distribution.priority();
		}
		return ( distribution.priority() << 32 ) | ( state.weightWithheld ? 0 : state.weight );
	}

	/**
	 * The weight of an instance for a lease under a balanced distribution: the first 32 bits of the
	 * SHA-256 of its identity and the lease name, unsigned. A cryptographic hash rather than
	 * {@code String.hashCode()}, whose values for names differing in their last characters lie close
	 * together and would hand runs of similarly named processors to one instance; it is computed once
	 * per lease and elector, so the cost is irrelevant. Package-private so a test can predict the
	 * assignment.
	 */
	static long weight ( String identity, String leaseName ) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256")
					.digest((identity + "\n" + leaseName).getBytes(StandardCharsets.UTF_8));
			return ( ( digest[0] & 0xFFL ) << 24 ) | ( ( digest[1] & 0xFFL ) << 16 ) | ( ( digest[2] & 0xFFL ) << 8 ) | ( digest[3] & 0xFFL );
		} catch ( NoSuchAlgorithmException e ) {
			// every Java platform is required to provide SHA-256
			throw new IllegalStateException(e);
		}
	}

	/**
	 * How this elector spreads leases: the mode, the identity its weights are computed from, the
	 * configured priority and the startup hold-back (zero under first-come, which needs none).
	 *
	 * @param mode balanced or first-come
	 * @param identity what the weights are a hash of: stable across restarts when the instance has a physical name
	 * @param priority the configured leadership priority
	 * @param startupHoldBack how long a start holds its won leases back before promoting
	 */
	public record Distribution ( LeadershipDistribution mode, String identity, long priority, Duration startupHoldBack ) {

		/** the physical name {@code InstanceFactory} gives an instance that was not given one */
		private static final String UNNAMED_PHYSICAL = "default";

		/**
		 * The distribution for this instance. Its identity is its logical and physical name, which an
		 * instance restarting under the same name keeps, so it wins back the leases it had. An
		 * instance without a physical name of its own has nothing stable to tell it from its peers —
		 * they would all weigh the same, which is first-come again — so its process id is used: as
		 * even a spread, but a new one on every restart.
		 */
		public static Distribution of ( LeadershipDistribution mode, Instance instance, long priority, Duration startupHoldBack ) {
			if ( mode == LeadershipDistribution.FIRST_COME ) {
				return new Distribution(mode, instance.process(), priority, Duration.ZERO);
			}
			String physical = instance.physical();
			String identity = physical == null || physical.isBlank() || UNNAMED_PHYSICAL.equals(physical)
					? instance.process()
					: instance.logical() + "/" + physical;
			if ( identity.equals(instance.process()) ) {
				LOGGER.info("instance of '{}' has no physical name: leader-only processors are spread by process id, evenly but anew on every restart",
						instance.logical());
			}
			return new Distribution(mode, identity, priority, startupHoldBack);
		}
	}

	/** One heartbeat before the storage's ttl, which is the earliest a challenger may acquire. */
	private long localDeadlineMs ( ) {
		return Math.max(heartbeatInterval.toMillis(), ttl.toMillis() - heartbeatInterval.toMillis());
	}

	private void promote ( LeaseState state, long fencingToken ) {
		state.leader = true;
		state.heldBack = false;
		// holding the lease again: from here on it is kept with the full weight, like any other
		state.weightWithheld = false;
		// the token travels with the promotion, so a fencing-aware processor writes under it from its
		// very first batch as leader (the fallback path promotes with 0, which means "unfenced")
		state.electable.processor().instanceMode(ProcessorInstanceMode.LEADER, fencingToken);
		LOGGER.info("'{}' elected leader on this instance (fencing token {})", state.leaseName(), fencingToken);
		eventEmitter.emit(new BoundedContextEvent.LeadershipAcquired(boundedContext,
				state.electable.identification().type(), state.electable.identification().id(), fencingToken));
	}

	private void demote ( LeaseState state, LeadershipReleaseReason reason ) {
		state.leader = false;
		state.electable.processor().instanceMode(ProcessorInstanceMode.STANDBY);
		LOGGER.info("'{}' no longer leader on this instance ({})", state.leaseName(), reason);
		eventEmitter.emit(new BoundedContextEvent.LeadershipReleased(boundedContext,
				state.electable.identification().type(), state.electable.identification().id(), reason));
	}

	/**
	 * The behaviour this framework had before leader election: everything runs here. Chosen once, on
	 * the first {@code UnsupportedOperationException}, for a third-party storage predating leases —
	 * failing the boot over a coordination feature the storage cannot offer would be worse, but a
	 * second instance on such a storage duplicates every item, so it is said out loud.
	 */
	private void fallBackToAlwaysLeader ( ) {
		leasesUnsupported = true;
		LOGGER.warn("event storage '{}' does not support leases: no leader election, every leader-only processor runs on this instance. "
				+ "A second instance of context '{}' on this storage will duplicate work.", eventStorage.name(), boundedContext);
		for ( LeaseState state : leases ) {
			if ( !state.leader ) {
				promote(state, 0);
			}
		}
	}

	/**
	 * Demotes every leader and releases its lease. With a null reason the demotion is silent — the
	 * shutdown path, where {@code BoundedContextStopping} already covers it.
	 */
	private void releaseEverything ( LeadershipReleaseReason reason ) {
		if ( leasesUnsupported ) {
			return;
		}
		long budgetEndsAtMs = System.currentTimeMillis() + roundBudgetMs();
		for ( LeaseState state : leases ) {
			state.releaseNextRound = false;
			if ( state.heldBack ) {
				state.heldBack = false;
				try {
					releaseLease(state, budgetEndsAtMs);
				} catch ( RuntimeException e ) {
					LOGGER.debug("could not release held-back lease '{}', it will expire on its own: {}", state.leaseName(), e.getMessage());
				}
			}
			if ( state.leader ) {
				state.leader = false;
				state.electable.processor().instanceMode(ProcessorInstanceMode.STANDBY);
				if ( reason != null ) {
					eventEmitter.emit(new BoundedContextEvent.LeadershipReleased(boundedContext,
							state.electable.identification().type(), state.electable.identification().id(), reason));
				}
				try {
					releaseLease(state, budgetEndsAtMs);
				} catch ( RuntimeException e ) {
					// best effort: an unreleased lease simply expires after its ttl
					LOGGER.debug("could not release lease '{}', it will expire on its own: {}", state.leaseName(), e.getMessage());
				}
			}
		}
	}

}
