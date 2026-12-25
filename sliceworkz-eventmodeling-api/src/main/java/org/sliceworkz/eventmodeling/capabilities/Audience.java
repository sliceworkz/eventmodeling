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
package org.sliceworkz.eventmodeling.capabilities;

/**
 * Who a slice is offered to outside the application's own screens.
 */
public enum Audience {

	/** A person, with a key or an AI agent of their own: what they do is their act, within what they may do. */
	PERSONS,

	/** A program linked to an organisation, belonging to nobody. */
	INTEGRATIONS,

	/** An AI agent working for an organisation, with nobody beside it. */
	AGENTS

}
