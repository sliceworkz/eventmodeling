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
package org.sliceworkz.eventmodeling.automation;

import java.time.Duration;
import java.util.Optional;

import org.sliceworkz.eventstore.events.EventReference;

/**
 * Represents an automation process that handles todo items from a todo list.
 * <p>
 * Automations follow the Event Modeling automation pattern: events populate a todo list
 * read model, and the automation processes items from that list by executing commands or
 * providing events through the supplied context.
 * <p>
 * <strong>One partition of an automation is sequential, and parallelism is realized across
 * partitions.</strong> An automation runs on a processor thread on the single elected leader of the
 * deployment, and the next item is only handed to {@link #handle} once the current one has returned —
 * that is what makes the order {@link TodoListReadModel#streamItems} defines mean anything. Where one
 * queue's throughput is not enough, declare {@link #partitions()}: the automation then runs one
 * processor per partition, each under its own lease and with its own bookmark, so the partitions
 * proceed in parallel and spread over the instances. Each takes from the todo list the items whose
 * {@link PartitionedTodoItem#partitionKey() key} falls in it, so the order holds per key and nowhere
 * else: items with the same key are handled one after the other, items with different keys may be
 * handled at once. A partitioned automation's {@link #handle} and {@link #onFailure} are called from
 * several threads at the same time, and so is its todo list's
 * {@link TodoListReadModel#streamItems(org.sliceworkz.eventstore.query.Limit, Partition) streamItems}.
 * <p>
 * Work that has to be split along other lines than a key of the item — different batch sizes, different
 * failure handling — is split over several automations instead: each its own class (an automation's
 * name is its class' simple name, and names key bookmarks and leases), with its own todo list over a
 * disjoint share of the items; one todo list class can serve all of them under different names via
 * {@link org.sliceworkz.eventmodeling.readmodels.ReadModel#readmodelName()}.
 *
 * @param <TODO_ITEM_TYPE> the type of items in the todo list
 * @param <DOMAIN_EVENT_TYPE> the base type of domain events in the bounded context
 */
public interface Automation<TODO_ITEM_TYPE,DOMAIN_EVENT_TYPE> {

	/** The number of todo items handled in one batch when an automation does not choose one. */
	int DEFAULT_BATCH_SIZE = 50;

	/**
	 * How long an automation with nothing to do waits before looking at its todo list again, unless it
	 * chooses its own {@link #idlePollInterval()}; also where the failure backoff starts.
	 */
	Duration DEFAULT_POLL_INTERVAL = Duration.ofSeconds(10);

	/** How far the default backoff grows while an automation keeps failing to get anywhere. */
	Duration DEFAULT_MAX_BACKOFF = Duration.ofMinutes(5);

	/**
	 * Returns the todo list read model that provides items for this automation to process.
	 *
	 * @return the todo list read model
	 */
	TodoListReadModel<DOMAIN_EVENT_TYPE, TODO_ITEM_TYPE> getTodoList ( );

	/**
	 * Handles a single todo item from the todo list.
	 * <p>
	 * The automation processes the item by executing commands or providing events through
	 * the supplied context. Processing should be idempotent to handle retries.
	 * <p>
	 * Delivery is at least once: an item is handled again whenever the events it raised have not
	 * reached the todo list, which is the case after a crash between the append and the bookmark, and
	 * after every failure classified by {@link #onFailure}. Give the raised events an idempotency key
	 * (see {@link org.sliceworkz.eventmodeling.commands.CommandResult#idempotencyKey}) wherever handling
	 * an item twice would be wrong.
	 *
	 * @param todoItem the todo item to process
	 * @param context the automation context providing command execution and event capabilities
	 * @return reference to the last event generated during processing, or empty if no events were generated
	 */
	Optional<EventReference> handle ( TODO_ITEM_TYPE todoItem, AutomationContext<DOMAIN_EVENT_TYPE> context );

	/**
	 * How many todo items are handled before the automation waits for its todo list to catch up again.
	 * <p>
	 * Within a batch the todo list does not move: it is projected by its own processor, on its own
	 * thread, and the events raised while handling an item reach it afterwards. So the items behind the
	 * one being handled are decided on state that item may already have invalidated.
	 * <p>
	 * That is what this controls. Between batches the processor bookmarks the last event it produced and
	 * does not start the next batch until the todo list has been projected past it, so a batch size of
	 * {@code 1} gives each item a todo list that accounts for every event the previous item raised — the
	 * setting to choose when handling one item can cancel or supersede the ones behind it. The cost is a
	 * projection round trip per item. The default of {@value #DEFAULT_BATCH_SIZE} is the other end: it
	 * amortises that round trip over a whole batch and suits items that are independent of each other.
	 * <p>
	 * A todo list can also anticipate its own projection to get the same effect within a batch — see
	 * {@link TodoListReadModel#streamItems}.
	 *
	 * @return the maximum number of items handled per batch, must be greater than 0
	 */
	default int batchSize ( ) {
		return DEFAULT_BATCH_SIZE;
	}

	/**
	 * Over how many partitions the work is spread: a power of two, from 1 to {@value Partition#MAX_COUNT}.
	 * <p>
	 * One, the default, is one processor taking every item, under the automation's own name. More is one
	 * processor per {@link Partition}, named {@code <automation>~<index>of<count>}, each with a lease and
	 * a bookmark of its own, each taking the items whose {@link PartitionedTodoItem#partitionKey() key}
	 * falls in it — so the todo list's item type must implement {@link PartitionedTodoItem}, which the
	 * bounded context checks when it is built where the type can be read off the class. The partitions
	 * run in parallel: on one instance as threads of their own, and over a deployment spread by the
	 * leader election like any other leader-only processors. What one partition costs is a thread, a
	 * lease renewed each heartbeat (all of an instance's leases in one storage call) and its share of
	 * the todo list read every round: each partition reads the list and keeps its own items.
	 * <p>
	 * <strong>Changing the count is a change of layout</strong>, and two layouts must never run at once:
	 * each partition's bookmark and lease are named by the count, so an instance under the old count and
	 * one under the new hold different leases for the same items, and both handle them. Change it with
	 * the automation stopped everywhere — every instance stopped and started again on the new version,
	 * or the automation stopped through the management stream on every instance before the new version
	 * is rolled out, as long as no instance of the old version starts again meanwhile (a stop by
	 * instruction is not remembered across a restart). A rolling deploy that keeps the count is safe. The new partitions start with no bookmark of their own, which needs nothing: an
	 * automation's bookmark is only what it last produced, and a partition starting waits for the todo
	 * list to reach the stream's head first, so it sees every item the old layout already resolved as
	 * resolved. The old layout's bookmarks stay behind and may be removed; the todo list's bookmark must
	 * not be. An instance that finds a live lease of another layout of one of its automations reports it
	 * ({@code AutomationLayoutConflictDetected}, and its health) and carries on.
	 *
	 * @return how many partitions, a power of two from 1 to {@value Partition#MAX_COUNT}
	 */
	default int partitions ( ) {
		return 1;
	}

	/**
	 * Decides what happens after {@link #handle} threw for a todo item.
	 * <p>
	 * The item is not lost whichever action is returned — a todo list is projected from events, so an
	 * item that was not handled is still outstanding and is offered again later. What is decided here is
	 * only what happens to the rest of the work while it waits its turn again.
	 * <p>
	 * The default is {@link AutomationFailureAction#RETRY_ITEM}: the automation keeps running, and the
	 * items behind the failing one wait for it rather than overtaking it. {@code streamItems} defines the
	 * order and the framework does not abandon that order just because something went wrong, nor can it
	 * tell whether the items behind a failing one depend on it. Where they are independent of each other,
	 * say so by returning {@link AutomationFailureAction#CONTINUE_AND_RETRY_ITEM_LATER} — that is what
	 * keeps one poison item from holding up everything behind it.
	 * <p>
	 * The other thing worth doing here is recording the failure as a domain event through {@code context},
	 * which the todo list then projects to defer or drop the item. That is the only durable form of a dead
	 * letter available: state kept anywhere other than in events is gone at the next restart, and the item
	 * comes straight back.
	 * <p>
	 * A throwable escaping this method is logged and treated as
	 * {@link AutomationFailureAction#RETRY_ITEM}.
	 *
	 * @param todoItem the item whose handling failed
	 * @param cause the throwable that escaped {@link #handle}
	 * @param context the automation context, for recording the failure as an event
	 * @return what to do with the item and with the rest of the batch, never null
	 */
	default AutomationFailureAction onFailure ( TODO_ITEM_TYPE todoItem, Throwable cause, AutomationContext<DOMAIN_EVENT_TYPE> context ) {
		return AutomationFailureAction.RETRY_ITEM;
	}

	/**
	 * How long an automation that found nothing to do waits before looking at its todo list again.
	 * <p>
	 * New work does not wait for this: a move of the todo list's bookmark wakes the automation at once.
	 * What this paces is everything the todo list cannot see coming — whatever {@link TodoListReadModel#streamItems}
	 * or {@link #handle} asks of a port (a setting, another context's answer), and items a handler left on
	 * the list without raising anything — so it is a business decision: how late such a change may be
	 * noticed. Each look calls {@code streamItems}, and every port it asks, again, so the default of
	 * {@link #DEFAULT_POLL_INTERVAL} suits a list whose items depend on nothing but its own events. An
	 * automation whose list reads the passing of time (an {@code Hour Has Passed}) is woken by it anyway,
	 * and an hour is the natural choice there.
	 * <p>
	 * Failing batches are not paced by this: they back off from {@link #DEFAULT_POLL_INTERVAL} (see
	 * {@link #delayBeforeNextBatch}), so a long idle interval never delays noticing that a dependency
	 * recovered.
	 *
	 * @return the idle interval, never null and never negative
	 */
	default Duration idlePollInterval ( ) {
		return DEFAULT_POLL_INTERVAL;
	}

	/**
	 * How long to wait before reading the todo list again, after a batch that got nowhere.
	 * <p>
	 * Consulted only when the processor has decided to wait at all — a batch that filled its window and
	 * moved its bookmark goes straight round without asking, and a batch that made no progress but whose
	 * todo list has changed underneath it comes back immediately, because there is new work to see.
	 * Neither of those is a pacing decision.
	 * <p>
	 * The one that is, and the reason this is an automation's own business, is the third case: a batch
	 * that <em>failed</em> and handled nothing. A todo list that moved says nothing about whether the
	 * dependency the handler needs has come back, so a failing automation is held here rather than
	 * released by the change, and how long it is held is a property of what it talks to. The default
	 * doubles from {@link #DEFAULT_POLL_INTERVAL} up to {@link #DEFAULT_MAX_BACKOFF}, so a dependency that
	 * is down for an hour costs a handful of attempts rather than one per todo-list update — which
	 * matters most under {@link AutomationFailureAction#CONTINUE_AND_RETRY_ITEM_LATER}, where every
	 * attempt is a whole batch of failing calls rather than one.
	 * <p>
	 * The cost of backing off is that recovery is noticed late: after a long outage the automation may sit
	 * out most of the current delay before trying again. Override this to trade that against the load a
	 * retry puts on whatever is down — returning {@link Duration#ZERO} makes the processor come straight
	 * back, which is only sensible when a failure is cheap to repeat.
	 *
	 * A batch that did not fail is paced by {@link #idlePollInterval()}, which the default returns for it;
	 * override that rather than this to change how often an idle automation looks.
	 *
	 * @param consecutiveFailedBatches how many batches in a row have failed without handling anything,
	 *        1 for the first, and 0 when the last batch did not fail (it simply found nothing to do)
	 * @param lastFailure the throwable from the most recent failure, or {@code null} when nothing failed
	 * @return how long to wait, never null and never negative — the processor still wakes early on
	 *         shutdown, and on a todo-list change when the batch had not failed
	 */
	default Duration delayBeforeNextBatch ( int consecutiveFailedBatches, Throwable lastFailure ) {
		if ( consecutiveFailedBatches <= 0 ) {
			return idlePollInterval();
		}
		int doublings = Math.min(consecutiveFailedBatches - 1, 16); // 16 is far past the cap, and cannot overflow
		long backoffMs = DEFAULT_POLL_INTERVAL.toMillis() << doublings;
		return Duration.ofMillis(Math.min(backoffMs, DEFAULT_MAX_BACKOFF.toMillis()));
	}

}