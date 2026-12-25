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

import java.util.Optional;

/**
 * Who makes a call from outside the application's own screens. A call that says none is a person's, on a screen.
 */
public enum Caller {

	/** A program with a person's own key: what it does is their act, and nobody is there to ask. */
	PERSON,

	/** A person's own AI agent, which can ask that person. */
	PERSONS_AGENT,

	/** A program linked to an organisation, belonging to nobody. */
	INTEGRATION,

	/** An AI agent working for an organisation, with nobody beside it. */
	AGENT;

	/** Whether there is a person to ask during the call. */
	public boolean canAskAPerson ( ) {
		return this == PERSONS_AGENT;
	}

	static Optional<Caller> named ( String name ) {
		for ( Caller caller : values() ) {
			if ( caller.name().equals(name) ) {
				return Optional.of(caller);
			}
		}
		return Optional.empty();
	}

}
