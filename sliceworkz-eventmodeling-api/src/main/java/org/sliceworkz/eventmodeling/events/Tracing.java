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
package org.sliceworkz.eventmodeling.events;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.sliceworkz.eventstore.events.EphemeralEvent;
import org.sliceworkz.eventstore.events.Event;
import org.sliceworkz.eventstore.events.Tag;
import org.sliceworkz.eventstore.events.Tags;

/**
 * Who did something, through which channel, in which flow: written as {@code x-*} tags on every event the framework
 * appends, where they stay in the clear and survive every erasure of personal data.
 * <p>
 * So the {@code actor} is an opaque id: the application's anonymous id of the user (a random UUID it minted for the
 * account), or the name of a component (an automation, a policy). Never the name a person signs in with, an e-mail
 * address or an identity provider's id: those identify the person, and a tag cannot be erased. The same holds for
 * {@code agentName}, the name a person gave their agent: it should name no person.
 * <p>
 * {@code enteredThrough} names the application the flow came in through, and every later step of it says the same, while
 * {@code channel} says how this step came about: {@code UI}, {@code API} or {@code MCP} for the call itself,
 * {@code automation}, {@code policy} and the like for what follows.
 * <p>
 * {@code keyId} names the key a call was made with, over an API or by an agent, and {@code caller} who made it; both
 * {@code null} for a person on a screen. A call made with a key overrides no business rule, unless a person can be asked.
 */
public record Tracing ( Instance instance, String actor, String channel, String command, String agentId, String agentName, String correlationId, String causationId, boolean sampled, String keyId, Entry enteredThrough, Caller caller ) {

	/**
	 * A tracing that names no cause: the one every step that is not a reaction to an event takes.
	 */
	public Tracing ( Instance instance, String actor, String channel, String command, String agentId, String agentName, String correlationId ) {
		this(instance, actor, channel, command, agentId, agentName, correlationId, null, false, null, null, null);
	}

	/**
	 * A tracing of a flow nobody asked to follow, which is what a flow is unless {@link #sampled(boolean)} says otherwise.
	 */
	public Tracing ( Instance instance, String actor, String channel, String command, String agentId, String agentName, String correlationId, String causationId ) {
		this(instance, actor, channel, command, agentId, agentName, correlationId, causationId, false, null, null, null);
	}

	/**
	 * A tracing of a call made without a key.
	 */
	public Tracing ( Instance instance, String actor, String channel, String command, String agentId, String agentName, String correlationId, String causationId, boolean sampled ) {
		this(instance, actor, channel, command, agentId, agentName, correlationId, causationId, sampled, null, null, null);
	}

	public static final String UNKNOWN_ACTOR = null;
	public static final String UNKNOWN_CHANNEL = null;
	public static final String UNKNOWN_CHANNEL_LABEL = "unknown";

	public static final String AUTOMATION_ACTOR = "automation";
	public static final String AUTOMATION_CHANNEL = "automation";

	public static final String SYSTEM_ACTOR = "system";
	public static final String SYSTEM_CHANNEL = null;

	public static final String NO_COMMAND = null;


	private static final String TAG_INSTANCE_LOGICAL = "x-instance-logical";
	private static final String TAG_INSTANCE_PHYSICAL = "x-instance-physical";
	private static final String TAG_INSTANCE_PROCESS = "x-instance-process";
	private static final String TAG_CHANNEL = "x-channel";
	private static final String TAG_ACTOR = "x-actor";
	private static final String TAG_COMMAND = "x-command";
	private static final String TAG_AGENT_ID = "x-agent-id";
	private static final String TAG_AGENT_NAME = "x-agent-name";

	/**
	 * The tag carrying the correlation id. Public, unlike the other tag names: a consumer that wants
	 * every event of one flow queries for this tag by name (e.g.
	 * {@code EventQuery.of(EventFilter.forTags(Tracing.TAG_CORRELATION_ID, id))}),
	 * where the other tracing tags only ever round-trip through {@link #storeOn} / {@link #readFrom}.
	 */
	public static final String TAG_CORRELATION_ID = "x-correlation-id";

	/**
	 * The tag naming the id of the event an event was raised in reaction to ({@code x-caused-by}): the
	 * causation link a policy leaves on everything the command it issued raised, so "why did this happen"
	 * and "what happened because of that" are tag queries. Public, like {@link #TAG_CORRELATION_ID}, for the
	 * same reason. Absent on an event that was not raised in reaction to another.
	 */
	public static final String TAG_CAUSED_BY = "x-caused-by";

	/**
	 * The tag, without a value, on every event raised in a flow that is being followed ({@code x-sampled}): what
	 * carries {@link #sampled()} across the steps that react to an event later, on another thread or another
	 * instance. Absent on every other event, so a flow nobody follows stores nothing more.
	 */
	public static final String TAG_SAMPLED = "x-sampled";

	/**
	 * The tag naming the key a call was made with ({@code x-key-id}), so "what did this key do" is a tag query. The id
	 * alone: the name a person gave a key may name a person, and a tag cannot be erased.
	 */
	public static final String TAG_KEY_ID = "x-key-id";

	/**
	 * The tag naming the application a flow came in through ({@code x-entered-through}), as {@link Entry} is written, so
	 * "what came in through this API, and what came of it" is a tag query. Absent on what nobody outside set off.
	 */
	public static final String TAG_ENTERED_THROUGH = "x-entered-through";

	/** The tag naming the kind of {@link Caller} ({@code x-caller}). Absent for a person on a screen. */
	public static final String TAG_CALLER = "x-caller";

	/**
	 * The tag the actor is stored under on every event the framework appends ({@code x-actor}), for a query
	 * selecting the events one actor caused — for instance the overrides one actor made, through
	 * {@link org.sliceworkz.eventmodeling.rules.RuleTags#overriddenBy}. The value is stripped, exactly as
	 * {@link #storeOn} strips it when it writes the tag.
	 *
	 * @param actor the actor
	 * @return the actor's tag
	 */
	public static Tag actorTag ( String actor ) {
		if ( actor == null || actor.isBlank() ) {
			throw new IllegalArgumentException("an actor tag needs an actor");
		}
		return Tag.of(TAG_ACTOR, actor.strip());
	}

	public Tracing actor ( String actor ) {
		return new Tracing ( instance, actor, channel, command, agentId, agentName, correlationId, causationId, sampled, keyId, enteredThrough, caller );
	}

	public Tracing channel ( String channel ) {
		return new Tracing ( instance, actor, channel, command, agentId, agentName, correlationId, causationId, sampled, keyId, enteredThrough, caller );
	}

	public Tracing command ( String command ) {
		return new Tracing ( instance, actor, channel, command, agentId, agentName, correlationId, causationId, sampled, keyId, enteredThrough, caller );
	}

	/**
	 * Returns a copy stamped with the acting agent's identity, for calls made through an agent key
	 * (MCP). Both values are optional; a {@code null} pair leaves no agent tags on the event.
	 */
	public Tracing agent ( String agentId, String agentName ) {
		return new Tracing ( instance, actor, channel, command, agentId, agentName, correlationId, causationId, sampled, keyId, enteredThrough, caller );
	}

	/**
	 * Returns a copy carrying the given correlation id, replacing the one this tracing was minted
	 * with. The correlation id names the <em>flow</em> an event belongs to and is meant to be reused,
	 * never re-minted, across every step of that flow: command → domain event → todo list → automation
	 * → outbound event, and across bounded contexts. A step that reacts to an event continues the flow
	 * by carrying that event's correlation id ({@link #readFrom}) onto everything it raises.
	 */
	public Tracing correlationId ( String correlationId ) {
		return new Tracing ( instance, actor, channel, command, agentId, agentName, correlationId, causationId, sampled, keyId, enteredThrough, caller );
	}

	/**
	 * Returns a copy naming the event the events raised under it are raised in reaction to — its id, as
	 * {@code event.reference().id().value()}. Never minted, and never carried along by a step that does not
	 * set it: the cause of an event is the one event that made something react, not the start of the flow,
	 * which is what the correlation id names.
	 */
	public Tracing causedBy ( String causationId ) {
		return new Tracing ( instance, actor, channel, command, agentId, agentName, correlationId, causationId, sampled, keyId, enteredThrough, caller );
	}

	/**
	 * Returns a copy saying whether this flow is being followed: whether whoever watches the bounded context
	 * ({@link org.sliceworkz.eventmodeling.observability.BoundedContextObserver}) should keep the detail of what it
	 * does. The framework decides nothing on it and behaves the same either way; it only carries it along, as it
	 * carries the correlation id, onto everything the flow raises and every step that reacts to it.
	 */
	public Tracing sampled ( boolean sampled ) {
		return new Tracing ( instance, actor, channel, command, agentId, agentName, correlationId, causationId, sampled, keyId, enteredThrough, caller );
	}

	/**
	 * Returns a copy of a call made with the given key: its id, never the key itself. Both belong to the call and what
	 * that call raises; a step reacting to it later is made by a component and not with the key, so
	 * {@link #inFlowOf} does not carry them.
	 * <p>
	 * <strong>A call made with a key overrides no business rule</strong>: that is a person's deliberate decision. Only a
	 * person's own agent may, which can ask that person.
	 *
	 * @param keyId the key's id
	 * @param caller who calls with it
	 */
	public Tracing key ( String keyId, Caller caller ) {
		return new Tracing ( instance, actor, channel, command, agentId, agentName, correlationId, causationId, sampled, keyId, enteredThrough, caller );
	}

	/** Whether this is a call no person can be asked about, which therefore overrides no business rule. */
	public boolean nobodyToAsk ( ) {
		return keyId != null && !keyId.isBlank() && ( caller == null || !caller.canAskAPerson() );
	}

	/**
	 * Returns a copy of a call that comes in here: its channel is the entry's, and so is that of the whole flow.
	 *
	 * @param entry the application it comes in through
	 */
	public Tracing through ( Entry entry ) {
		return channel(entry.channel().name()).enteredThrough(entry);
	}

	/**
	 * Returns a copy that is a step of a flow which came in there, keeping its own channel; {@code null} for a flow nobody
	 * outside set off. For the call itself, see {@link #through}.
	 */
	public Tracing enteredThrough ( Entry enteredThrough ) {
		return new Tracing ( instance, actor, channel, command, agentId, agentName, correlationId, causationId, sampled, keyId, enteredThrough, caller );
	}

	/**
	 * Returns a copy that is a step of the flow the given event belongs to: its correlation id, when it carries one,
	 * where that flow came in, and whether it is being followed. Actor and channel stay this tracing's, since who takes the step is not
	 * who started the flow.
	 *
	 * @param event the event this step reacts to
	 * @return this tracing, in the event's flow
	 */
	public Tracing inFlowOf ( Event<?> event ) {
		Tracing flow = readFrom(event);
		Tracing step = flow.correlationId() == null ? this : correlationId(flow.correlationId());
		if ( flow.enteredThrough() != null ) {
			step = step.enteredThrough(flow.enteredThrough());
		}
		return step.sampled(flow.sampled());
	}

	public static final Tracing init ( Instance instance ) {
		return new Tracing(instance, UNKNOWN_ACTOR, UNKNOWN_CHANNEL, NO_COMMAND, null, null, mintCorrelationId());
	}

	public Tracing instance ( Instance instance ) {
		return new Tracing(instance, actor, channel, command, agentId, agentName, correlationId, causationId, sampled, keyId, enteredThrough, caller);
	}

	public static final Tracing actorAndChannel ( String actor, String channel ) {
		return new Tracing ( null, actor, channel, NO_COMMAND, null, null, mintCorrelationId());
	}

	public static final Tracing automation ( Instance instance ) {
		return new Tracing(instance, AUTOMATION_ACTOR, AUTOMATION_CHANNEL, NO_COMMAND, null, null, mintCorrelationId());
	}

	public static final Tracing kernel ( Instance instance ) {
		return new Tracing(instance, SYSTEM_ACTOR, SYSTEM_CHANNEL, NO_COMMAND, null, null, mintCorrelationId());
	}

	/**
	 * Every factory mints a correlation id, so a flow carries one from its very first event and no
	 * append path has to check for its absence. Minting happens <em>only</em> in the factories — never
	 * in the canonical constructor or in {@link #storeOn} — so copying a tracing field by field, or
	 * reading one back from a stored event, reproduces it exactly rather than silently starting a new
	 * flow, and all events of one append carry the same id.
	 */
	private static final String mintCorrelationId ( ) {
		return UUID.randomUUID().toString();
	}

	public static final <T> Event<T> removeFrom ( Event<T> event ) {
		Set<Tag> cleaned = new HashSet<>(event.tags().tags());
		cleaned.removeIf(t->t.key().startsWith("x-"));
		return event.withTags(new Tags(cleaned));
	}

	public static final Tracing readFrom ( Event<?> event ) {
		Instance instance = new Instance(
				tagValue(event, TAG_INSTANCE_LOGICAL).orElse(null),
				tagValue(event, TAG_INSTANCE_PHYSICAL).orElse(null),
				tagValue(event, TAG_INSTANCE_PROCESS).orElse(null)
				);
		String actor = tagValue(event, TAG_ACTOR).orElse(null);
		String channel = tagValue(event, TAG_CHANNEL).orElse(null);
		String command = tagValue(event, TAG_COMMAND).orElse(null);
		String agentId = tagValue(event, TAG_AGENT_ID).orElse(null);
		String agentName = tagValue(event, TAG_AGENT_NAME).orElse(null);
		String correlationId = tagValue(event, TAG_CORRELATION_ID).orElse(null);
		String causationId = tagValue(event, TAG_CAUSED_BY).orElse(null);
		boolean sampled = event.tags().tag(TAG_SAMPLED).isPresent();
		String keyId = tagValue(event, TAG_KEY_ID).orElse(null);
		Entry enteredThrough = tagValue(event, TAG_ENTERED_THROUGH).flatMap(Entry::parse).orElse(null);
		Caller caller = tagValue(event, TAG_CALLER).flatMap(Caller::named).orElse(null);

		return new Tracing(instance, actor, channel, command, agentId, agentName, correlationId, causationId, sampled, keyId, enteredThrough, caller);
	}

	private static final Optional<String> tagValue ( Event<?> event, String tagName ) {
		return event.tags().tag(tagName).map(Tag::value);
	}

	/**
	 * Adds a tracing tag, unless the value carries nothing to trace.
	 * <p>
	 * A tag value that is blank, or that has leading or trailing whitespace, is rejected by
	 * {@link Tag} because it does not survive the round trip through the stored form. Tracing is
	 * decoration the framework attaches on the caller's behalf, so rather than let a stray space in a
	 * channel name abort the command that raised the event, a blank value is dropped and the rest is
	 * stripped.
	 */
	private static final void addTag ( Set<Tag> tags, String name, String value) {
		if ( value != null && !value.isBlank() ) {
			tags.add(Tag.of(name, value.strip()));
		}
	}

	@SuppressWarnings("unchecked")
	public final <T> EphemeralEvent<T> storeOn ( EphemeralEvent<? extends T> event ) {
		Set<Tag> tags = new HashSet<>();
		if ( instance != null) {
			addTag(tags, TAG_INSTANCE_LOGICAL, instance.logical());
			addTag(tags, TAG_INSTANCE_PHYSICAL, instance.physical());
			addTag(tags, TAG_INSTANCE_PROCESS, instance.process());
		}
		addTag(tags, TAG_CHANNEL, channel);
		addTag(tags, TAG_ACTOR, actor);
		addTag(tags, TAG_COMMAND, command);
		addTag(tags, TAG_AGENT_ID, agentId);
		addTag(tags, TAG_AGENT_NAME, agentName);
		addTag(tags, TAG_CORRELATION_ID, correlationId);
		addTag(tags, TAG_CAUSED_BY, causationId);
		addTag(tags, TAG_KEY_ID, keyId);
		addTag(tags, TAG_ENTERED_THROUGH, enteredThrough == null ? null : enteredThrough.toString());
		addTag(tags, TAG_CALLER, caller == null ? null : caller.name());
		if ( sampled ) {
			tags.add(Tag.of(TAG_SAMPLED));
		}

		Tags extraTags = new Tags(tags);
		Tags mergedTags = event.tags().merge(extraTags);

		return (EphemeralEvent<T>) event.withTags(mergedTags);
	}

}
