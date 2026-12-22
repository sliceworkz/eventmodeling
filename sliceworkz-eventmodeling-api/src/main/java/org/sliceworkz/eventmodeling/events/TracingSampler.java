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

/**
 * Decides, when an operation of a bounded context begins, whether the flow it belongs to is to be followed
 * ({@link Tracing#sampled()}). Registered on the builder ({@code .sampler(...)}).
 * <p>
 * An edge that knows from the request alone that it wants to follow a flow binds a tracing that says so, and the
 * sampler is not asked. This is for what an edge cannot know: which bounded context, and which command or read
 * model, a request ends up in. An operation answered {@code true} runs with its tracing marked, so everything it
 * raises carries the mark and what reacts to it later is followed as well. What the same request did before is not
 * marked in hindsight.
 * <p>
 * Asked on the caller's thread before every command, evaluation and read of a flow that is not followed already, so
 * an implementation answers from memory. One that throws is answered {@code false}: deciding what to watch never
 * fails the work.
 */
@FunctionalInterface
public interface TracingSampler {

	/** Follows nothing of its own accord. The default. */
	TracingSampler NONE = ( tracing, boundedContext, component ) -> false;

	/**
	 * @param tracing the caller's tracing: actor, channel, agent and correlation id
	 * @param boundedContext the bounded context's name
	 * @param component the command's or the read model's class
	 * @return whether to follow this operation and what it leads to
	 */
	boolean sample ( Tracing tracing, String boundedContext, Class<?> component );

}
