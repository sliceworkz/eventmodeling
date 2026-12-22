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
package org.sliceworkz.eventmodeling.observability;

import java.util.List;
import java.util.Optional;

import org.sliceworkz.eventmodeling.rules.RuleJudgement;
import org.sliceworkz.eventstore.events.EventReference;
import org.sliceworkz.eventstore.events.EventType;
import org.sliceworkz.eventstore.events.Tags;
import org.sliceworkz.eventstore.query.EventFilter;

/**
 * What a command decided on, and what it decided: handed to {@link Observation.Scope#decided} for an execution and
 * an evaluation alike, whatever the outcome, right before it completes or fails.
 * <p>
 * It carries no payload of any event, and the judgements are without personal data. Tags are data: an observer turning them into
 * a metrics tag must bound what it admits.
 *
 * @param decisionModels the decision models projected, in the order they were read
 * @param boundary what the append was checked against: a new event matching it after {@code head} is a conflict.
 *        Matches nothing for a command that decided on nothing
 * @param head the head of the domain stream the decision was pinned at, empty for an empty stream and for a command
 *        without decision models
 * @param idempotencyKey the key the execution was made under, empty when there was none
 * @param raised the events raised, in order; for an execution that was rejected or conflicted the events it would
 *        have stored
 * @param violatedRules the judgements of the business rules it violated, whether or not they stopped it
 */
public record Decision (
		List<DecisionModelRead> decisionModels,
		EventFilter boundary,
		Optional<EventReference> head,
		Optional<String> idempotencyKey,
		List<RaisedEvent> raised,
		List<RuleJudgement> violatedRules ) {

	public Decision {
		decisionModels = List.copyOf(decisionModels);
		raised = List.copyOf(raised);
		violatedRules = List.copyOf(violatedRules);
	}

	/**
	 * One decision model of the command.
	 *
	 * @param decisionModel the decision model's class
	 * @param durationMicros how long the reads it was projected from took. Models read together share one read, and
	 *        each reports the whole of it
	 * @param queries the reads made, shared likewise
	 * @param eventsStreamed the events those reads returned, shared likewise
	 * @param eventsHandled the events this model was handed
	 * @param until the newest event those reads returned, empty when there was none
	 */
	public record DecisionModelRead ( Class<?> decisionModel, long durationMicros, long queries, long eventsStreamed, long eventsHandled, Optional<EventReference> until ) { }

	/**
	 * One event the command raised.
	 *
	 * @param type the event's type
	 * @param tags the tags it was raised with, the framework's own ({@code x-*}) included
	 * @param reference where it is stored, empty when it was not: nothing was appended, or it was a repeat
	 */
	public record RaisedEvent ( EventType type, Tags tags, Optional<EventReference> reference ) { }

}
