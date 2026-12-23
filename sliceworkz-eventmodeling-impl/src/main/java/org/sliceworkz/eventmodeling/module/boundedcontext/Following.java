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

import org.sliceworkz.eventmodeling.events.Tracing;
import org.sliceworkz.eventmodeling.observability.BoundedContextObserver;

/**
 * Asks the observer whether to follow work a component starts on its own: an automation handling a todo item, a
 * translator translating an inbound event, a policy reacting, a publisher publishing, a dispatcher dispatching.
 * <p>
 * Such work continues the flow of what set it off, and is followed whenever that flow is. What nothing followed set off
 * — a todo item of a time-driven automation, an event from outside — is followed only when the observer asks for it
 * here, which is the counterpart for background work of what {@link BoundedContextObserver#follows} answers for a
 * command or a read at the edge. Marked, the tracing is bound around the component's own code, so every command, read
 * and port call it makes, and everything those raise, is part of the followed flow.
 */
public final class Following {

	private Following ( ) { }

	/**
	 * The tracing to do a component's work under: {@code tracing} itself when its flow is followed already or the
	 * observer does not want it followed, marked as followed when it does.
	 *
	 * @param observer the bounded context's observer
	 * @param boundedContext the bounded context's name
	 * @param component the class of the automation, translator, policy, publisher or dispatcher
	 * @param tracing the tracing the work would be done under
	 * @return the tracing to do it under
	 */
	public static Tracing ask ( BoundedContextObserver observer, String boundedContext, Class<?> component, Tracing tracing ) {
		if ( tracing == null || tracing.sampled() || observer == null ) {
			return tracing;
		}
		return observer.follows(tracing, boundedContext, component) ? tracing.sampled(true) : tracing;
	}

}
